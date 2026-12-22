package com.mdkdw1.splayer

/**
 * LiveSttEngine 의 고배속 / 큐 지연 제한 / 오류 재시도 정책 (순수 Kotlin, JVM 단위 테스트 가능).
 */
object LiveSttPolicy {

    /** 발화 큐 용량. 가득 차면 가장 오래된 발화를 버린다(drop-oldest). */
    const val QUEUE_CAPACITY = 16

    /** 큐에서 이보다 오래 기다린 발화는 영상과 너무 벌어지므로 건너뛴다(다만 가장 최신 발화는 처리). */
    const val MAX_QUEUE_AGE_MS = 12_000L

    /** 문장 최소 길이(1.0x 타임라인 ms) — v0.9.7: 900→800. */
    const val MIN_CHUNK_MS = 550L

    /** 1.0x 기준 최대 청크 길이. */
    const val BASE_MAX_CHUNK_MS = 5500L

    /** 고배속에서도 1.0x 환산 청크가 이보다 길어지지 않게 하는 상한. */
    const val HARD_MAX_CHUNK_MS = 9000L

    /** Groq 일시 오류(429/5xx/네트워크) 시 최대 시도 횟수. */
    const val MAX_GROQ_ATTEMPTS = 3

    // ===== v0.9.5: 실시간 자막 싱크·VAD 청킹 정책 =====

    /** VAD 프레임 길이(ms) — PcmSubtitleChunker 와 동일. */
    const val VAD_FRAME_MS = 20L

    /** 발화 종료로 보는 묵음 길이(ms) — 450→220(v0.9.5) → 120ms(v0.9.7) 로 줄여 자막 지연을 줄였다. */
    const val SILENCE_FLUSH_MS = 100L

    /** 다음 청크 앞머리에 붙이는 오버랩/프리롤(ms). */
    const val OVERLAP_MS = 160L

    /** 저볼륨 AGC 후 발화 판정 기준 RMS(기본값). */
    const val SPEECH_RMS_THRESHOLD = 0.015f

    /** 실시간 큐 용량(고배속에서 밀린 발화는 오래된 것부터 버린다). */
    const val SYNC_QUEUE_CAPACITY = 4

    /** 큐에서 이보다 오래 기다린 발화는 영상과 너무 벌어지므로 건너뛴다. */
    const val SYNC_QUEUE_MAX_AGE_MS = 3000L

    /** 1.0x 타임라인 기준 실시간 최대 청크 길이(ms) — 5.5초 → 2.8초(v0.9.5) → 2.2초(v0.9.7)로 줄여 자막 표시를 앞당긴다. */
    const val SYNC_BASE_MAX_CHUNK_MS = 1400L

    /** 고배속에서도 1.0x 환산 실시간 청크가 이보다 길어지지 않게 하는 상한. */
    const val SYNC_HARD_MAX_CHUNK_MS = 6000L

    /**
     * v0.9.5 실시간(자막 싱크 우선) 최대 청크 길이(1.0x 타임라인 기준 ms).
     * - v0.9.7: 1.0x → 2.2초, 1.25x → 2.75초, 1.5x → 3.3초, 2.0x → 4.4초, 2.5x 이상 → 6.0초 상한
     */
    fun syncMaxChunkMs(speed: Float): Long {
        val s = if (speed.isNaN()) 1f else speed.coerceIn(1f, 4f)
        return (SYNC_BASE_MAX_CHUNK_MS * s).toLong().coerceIn(SYNC_BASE_MAX_CHUNK_MS, SYNC_HARD_MAX_CHUNK_MS)
    }

    const val MAX_RETRY_WAIT_MS = 8_000L
    const val MAX_RETRY_AFTER_MS = 15_000L

    /** v0.9.7: 실시간 자막 엔진이 일시 오류 뒤 실제로 기다려 주는 최대 시간(ms). */
    const val LIVE_RETRY_WAIT_MS = 300L

    /**
     * 배속에 따른 최대 청크 길이 (1.0x 타임라인 기준 ms).
     *
     * - 1.0x  → 5.5초
     * - 1.25x → 6.9초, 1.5x → 8.25초
     * - 2.0x 이상 → 9초 상한 (4.0x 에서는 실제 영상 시간 약 2.25초)
     *
     * 고배속일수록 1.0x 로 되돌린 오디오가 빠르게 쏟아지므로, 청크가 무한정 길어져
     * 첫 자막/다음 자막이 늦어지지 않도록 상한을 둔다.
     */
    fun maxChunkMs(speed: Float): Long {
        val s = if (speed.isNaN()) 1f else speed.coerceIn(1f, 4f)
        return (BASE_MAX_CHUNK_MS * s).toLong().coerceIn(BASE_MAX_CHUNK_MS, HARD_MAX_CHUNK_MS)
    }

    /** 429(rate limit), 408(타임아웃), 5xx 는 일시 오류로 보고 재시도한다. */
    fun isRetryableHttp(code: Int): Boolean = code == 408 || code == 429 || code in 500..599

    /**
     * v0.9.7: 실시간 자막(PCM·캡처 엔진)용 재시도 대기(ms). null 이면 재시도하지 말고
     * 그 발화를 건너뛰고 다음 발화로 넘어간다.
     *
     * - 429(한도 초과)·Retry-After 헤더가 있으면 기다리지 않는다. 한도 창이 열릴 때까지
     *   기다리는 동안 자막이 영상과 어긋나고, 그 사이 다음 발화의 STT 도 막힌다.
     * - 408/5xx·네트워크 오류는 첫 실패에서만 [LIVE_RETRY_WAIT_MS] 짧게 한 번 재시도한다.
     */
    fun liveRetryDelayMs(attempt: Int, code: Int? = null, retryAfterSec: Long? = null): Long? {
        if (retryAfterSec != null && retryAfterSec > 0L) return null
        if (code == 429) return null
        return if (attempt == 0) LIVE_RETRY_WAIT_MS else null
    }

    /**
     * 재시도 대기(ms). [attempt] 는 0부터(첫 실패 직후).
     * Retry-After(초) 헤더가 있으면 그 값을 우선하되 최대 [MAX_RETRY_AFTER_MS].
     */
    fun retryDelayMs(attempt: Int, retryAfterSec: Long? = null): Long {
        if (retryAfterSec != null && retryAfterSec > 0) {
            return (retryAfterSec * 1000L).coerceIn(500L, MAX_RETRY_AFTER_MS)
        }
        val exp = 1000L shl attempt.coerceIn(0, 4)   // 1s, 2s, 4s, 8s ...
        return exp.coerceIn(500L, MAX_RETRY_WAIT_MS)
    }

    fun parseRetryAfterSeconds(header: String?): Long? {
        val t = header?.trim() ?: return null
        if (t.isEmpty()) return null
        return t.toLongOrNull()?.takeIf { it > 0 }
    }

    fun shouldDropStale(enqueuedAtMs: Long, nowMs: Long, maxAgeMs: Long = MAX_QUEUE_AGE_MS): Boolean =
        nowMs - enqueuedAtMs > maxAgeMs
}
