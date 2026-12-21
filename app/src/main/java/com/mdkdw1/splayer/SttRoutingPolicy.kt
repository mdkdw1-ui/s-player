package com.mdkdw1.splayer

/**
 * v0.9.5: 실시간 STT 엔진 선택 모드와 Groq ↔ SenseVoice(오프라인) 전환 정책.
 *
 * - [AUTO]   : 평소에는 무료 Groq(whisper-large-v3-turbo)을 쓴다. Groq 가 429(한도 초과) ·
 *              네트워크 오프라인 · 인증(401/403) 오류로 실패하고 SenseVoice 모델이 설치돼 있으면
 *              재시도 대기 없이 즉시 SenseVoice 오프라인 인식으로 자동 폴백한다.
 * - [OFFLINE]: 사용자가 직접 고른 오프라인 모드. SenseVoice 모델이 설치돼 있으면 Groq 를
 *              호출하지 않고 SenseVoice 만 사용한다. (모델 미설치면 Groq 로 동작하며 안내 문구를 남긴다.)
 *
 * 순수 Kotlin (JVM 단위 테스트 가능).
 */
enum class SttEngineMode(val prefValue: String, val displayName: String) {
    AUTO("auto", "Groq 우선 · SenseVoice 자동 폴백"),
    OFFLINE("offline", "SenseVoice 오프라인");

    companion object {
        fun fromPref(value: String?): SttEngineMode =
            values().firstOrNull { it.prefValue == value } ?: AUTO
    }
}

object SttRoutingPolicy {

    /**
     * Groq 실패 결과가 오프라인 모델로 즉시 전환해야 하는 종류인지 (재시도 대기 없이).
     * v0.9.7: 5xx 포함 모든 일시 오류(Retryable)를 즉시 폴백 대상으로 본다 — 한 번 기다렸다
     * 재시도해 봐야 실시간 자막 싱크만 잃고, 오프라인 모델이 있으면 바로 그 발화를 살리는 편이 낫다.
     */
    fun isImmediateOfflineFallback(result: PcmSttResult?): Boolean = when (result) {
        is PcmSttResult.NetworkError -> true
        is PcmSttResult.Retryable -> true
        is PcmSttResult.Fatal -> result.code == 401 || result.code == 403
        else -> false
    }

    /** 사용자가 오프라인 모드를 골랐고 모델이 설치돼 있으면 Groq 를 건너뛰고 SenseVoice 를 먼저 쓴다. */
    fun shouldUseOfflineFirst(mode: SttEngineMode, offlineModelAvailable: Boolean): Boolean =
        mode == SttEngineMode.OFFLINE && offlineModelAvailable

    /** AUTO 모드에서 Groq 실패(429·네트워크·인증) 시 SenseVoice 로 자동 폴백할지. */
    fun shouldFallbackToOffline(
        mode: SttEngineMode,
        offlineModelAvailable: Boolean,
        groqResult: PcmSttResult?
    ): Boolean = offlineModelAvailable && mode == SttEngineMode.AUTO && isImmediateOfflineFallback(groqResult)

    /** 오프라인 모드를 골랐지만 모델이 아직 없어 Groq 로 대체 동작하는 상태인지. */
    fun offlineModeWithoutModel(mode: SttEngineMode, offlineModelAvailable: Boolean): Boolean =
        mode == SttEngineMode.OFFLINE && !offlineModelAvailable

    /** 상태 표시용 짧은 실패 사유. */
    fun describeFailure(result: PcmSttResult?): String = when (result) {
        null -> "응답 없음"
        is PcmSttResult.Retryable -> "HTTP ${result.code}"
        is PcmSttResult.Fatal -> "HTTP ${result.code}"
        is PcmSttResult.NetworkError -> result.message.ifBlank { "네트워크 오류" }
        is PcmSttResult.Success -> "성공"
    }
}
