package com.mdkdw1.splayer.audio

/**
 * v0.8.9: ExoPlayer 디코딩 PCM 실시간 자막 파이프라인 정책 상수.
 * v0.9.4: 실시간 자막 싱크 지연 최소화 — 청크 길이·묵음 플러시·큐 대기 상한을 줄였다.
 * v0.9.7: 체감 싱크 지연 추가 단축 — 짧은 발화는 더 빨리(최소 0.8초), 묵음 플러시 120ms,
 *   연속 발화 청크 상한 2.0초, 말끝 hangover 20ms, Silero VAD minSilence 100ms.
 *
 * - 에너지(RMS) 기반 VAD 로 말소리 구간을 잡고,
 *   최소 0.8초 ~ 최대 2.0초, 묵음 120ms 이상이면 즉시 청크를 전송한다.
 * - 직전 청크와 0.25초 오버랩(history ring)을 붙여 말머리/어절이 잘리지 않게 하고,
 *   겹친 텍스트는 [com.mdkdw1.splayer.OverlapTextDedup] 으로 중복 제거한다.
 * - Groq 호출은 [LiveSttPolicy] 와 같은 재시도 정책(429/5xx/네트워크)을 쓰되,
 *   실시간 싱크를 위해 재시도 대기는 [LiveSttPolicy.liveRetryDelayMs] 로 제한한다.
 *
 * 순수 Kotlin (JVM 단위 테스트 가능).
 */
object PcmSubtitlePolicy {

    /** STT 입력 샘플레이트(모노 16-bit 16kHz). */
    const val SAMPLE_RATE = 16000

    /** 청크 최소 길이(ms) — 이보다 짧으면 묵음이 와도 아직 보내지 않는다(v0.9.7: 1000→800). */
    const val MIN_CHUNK_MS = 800L

    /** 청크 최대 길이(ms) — 말이 계속 이어져도 이 길이에서 자른다(v0.9.7: 2200→2000). */
    const val MAX_CHUNK_MS = 2000L

    /** 이만큼 묵음이 이어지고 최소 길이를 넘겼으면 즉시 전송(v0.9.7: 180→120). */
    const val SILENCE_FLUSH_MS = 120L

    /** 직전 청크와 겹쳐 보내는 앞머리 길이(오버랩/프리롤 공용 history ring). */
    const val OVERLAP_MS = 250L

    /** VAD 프레임 길이(ms). */
    const val VAD_FRAME_MS = 20L

    /** 이 RMS 이상이면 말소리로 판단. */
    const val SPEECH_RMS_THRESHOLD = 0.012f

    // ===== v0.9.5: VAD 기반 말 끊김·자막 싱크 개선 =====

    /** 적응형 VAD: 배경 노이즈 플로어의 이 배수 이상이면 발화 시작 후보. */
    const val NOISE_FLOOR_RATIO = 2.5f

    /** 적응형 VAD: 발화 유지(히스테리시스) 임계값 = 시작 임계값 × 이 비율. */
    const val HOLD_THRESHOLD_RATIO = 0.55f

    /** 잦아드는 말끝을 발화로 유지하는 최대 프레임 수(20ms × 1 = 20ms, v0.9.7: 2→1). */
    const val HANGOVER_FRAMES = 1

    /** ZCR 이 이보다 높은 고주파 디지털 잡음은 (임계값을 살짝 넘어도) 발화로 보지 않는다. */
    const val ZCR_MAX_SPEECH = 0.85f

    /** 노이즈가 아무리 커도 시작 임계값을 이 이상으로 올리지 않는다. */
    const val MAX_ADAPTIVE_RMS_THRESHOLD = 0.03f

    /** Silero VAD(sherpa-onnx) 설정값. */
    const val SILERO_VAD_THRESHOLD = 0.5f
    /** v0.9.7: Silero VAD 종료 판정 묵음 길이(0.15→0.10초) — 청커 플러시 120ms 와 맞춘다. */
    const val SILERO_MIN_SILENCE_SEC = 0.10f
    const val SILERO_MIN_SPEECH_SEC = 0.10f
    const val SILERO_MAX_SPEECH_SEC = 10.0f
    const val SILERO_WINDOW_SIZE = 512

    /** 청크 안에 말소리가 이만큼도 없으면 전송하지 않는다(무음 환각 방지). */
    const val MIN_SPEECH_MS = 200L

    /** 대기 큐 용량. 넘치면 가장 오래된 청크를 버린다(고배속 대비). */
    const val QUEUE_CAPACITY = 2

    /** 큐에서 이보다 오래 기다린 청크는 영상과 너무 벌어지므로 건너뛴다. */
    const val MAX_QUEUE_AGE_MS = 4500L

    /** 자막 표시 후 이만큼 새 결과가 없으면 자막을 비운다(말이 멈춘 뒤 잔상 방지). */
    const val HIDE_AFTER_IDLE_MS = 6_000L

    /** 워커가 큐가 빈 상태에서 깨어 확인하는 주기(ms). */
    const val IDLE_POLL_MS = 200L

    /**
     * v0.9.7: 실시간 번역 한 건의 최대 대기(ms).
     * 번역 서비스가 응답하지 않아도 이 시간을 넘으면 원문을 유지하고 다음 자막으로 넘어간다.
     */
    const val TRANSLATION_TIMEOUT_MS = 3200L

    fun msToSamples(ms: Long, sampleRate: Int = SAMPLE_RATE): Int =
        ((ms.coerceAtLeast(0L) * sampleRate) / 1000L).toInt()

    fun samplesToMs(samples: Int, sampleRate: Int = SAMPLE_RATE): Long =
        if (sampleRate <= 0) 0L else (samples.toLong() * 1000L) / sampleRate

    /** VAD 프레임 하나의 샘플 수 (16kHz·20ms = 320). */
    fun frameSamples(sampleRate: Int = SAMPLE_RATE, frameMs: Long = VAD_FRAME_MS): Int =
        msToSamples(frameMs, sampleRate).coerceAtLeast(1)

    /** FloatArray 구간의 RMS. */
    fun rms(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset): Float {
        if (length <= 0) return 0f
        var sum = 0.0
        val end = (offset + length).coerceAtMost(samples.size)
        for (i in offset until end) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        val n = end - offset
        return if (n <= 0) 0f else kotlin.math.sqrt(sum / n).toFloat()
    }
}
