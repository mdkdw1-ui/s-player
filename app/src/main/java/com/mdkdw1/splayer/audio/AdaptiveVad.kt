package com.mdkdw1.splayer.audio

/**
 * v0.9.5: Silero VAD(sherpa-onnx) 같은 외부 VAD 프레임 힌트.
 *
 * [PcmSubtitleChunker] 가 20ms 프레임을 넣을 때마다 호출한다.
 * - true/false 를 돌려주면 그 프레임의 발화 여부를 에너지/ZCR 기본 판정보다 우선한다.
 * - null 을 돌려주면(모델 없음·초기화 중·오류) 기본 [AdaptiveVadClassifier] 판정을 쓴다.
 *
 * 순수 인터페이스(Android 의존성 없음) → 단위 테스트에서 가짜 힌트를 주입할 수 있다.
 */
interface SpeechHint {
    /** 20ms 프레임([frame] 의 앞 [length] 샘플)을 넣고 발화 여부 힌트를 반환한다. */
    fun onFrame(frame: FloatArray, length: Int, sampleRate: Int): Boolean?

    /** 스트림이 새로 시작될 때 내부 상태 초기화. */
    fun reset()

    /** 네이티브 리소스 정리. */
    fun close() {}
}

/**
 * v0.9.5: 에너지(RMS) + 제로크로싱(ZCR) + 적응형 노이즈 플로어 + 히스테리시스 기반 발화 끝점 판정.
 *
 * 기존 고정 임계값(0.012) 판정의 문제를 보완한다.
 * - 배경 소음이 있으면 노이즈 플로어(EMA)를 추정해 시작 임계값을 최대 [maxAdaptiveThreshold] 까지 올린다.
 * - 발화가 시작되면 유지(hold) 임계값을 시작 임계값의 [holdRatio] 배로 낮춰, 말끝의 잦아드는 음절이
 *   짧게 임계값 아래로 떨어져도 [hangoverFrames] 프레임까지 발화로 유지한다(말끝 잘림 방지).
 * - RMS 가 유지 임계값 아래로 확실히 떨어지면(예: 완전한 묵음 0) 히스테리시스 없이 즉시 비발화로 본다
 *   → 묵음 플러시 시점(180ms)이 지연되지 않는다.
 * - ZCR 이 비정상적으로 높은 디지털 잡음(교번 ±샘플 등)은 임계값을 살짝 넘어도 발화로 보지 않는다.
 *
 * 순수 Kotlin (JVM 단위 테스트 가능).
 */
class AdaptiveVadClassifier(
    private val baseThreshold: Float = PcmSubtitlePolicy.SPEECH_RMS_THRESHOLD,
    private val noiseRatio: Float = PcmSubtitlePolicy.NOISE_FLOOR_RATIO,
    private val holdRatio: Float = PcmSubtitlePolicy.HOLD_THRESHOLD_RATIO,
    private val hangoverFrames: Int = PcmSubtitlePolicy.HANGOVER_FRAMES,
    private val zcrMax: Float = PcmSubtitlePolicy.ZCR_MAX_SPEECH,
    private val maxAdaptiveThreshold: Float = PcmSubtitlePolicy.MAX_ADAPTIVE_RMS_THRESHOLD
) {
    private var noiseFloor: Float = 0f
    private var active: Boolean = false
    private var holdLeft: Int = 0

    /** 현재 추정한 배경 노이즈 RMS (테스트/로그용). */
    val noiseFloorEstimate: Float
        get() = noiseFloor

    val isActive: Boolean
        get() = active

    fun reset() {
        noiseFloor = 0f
        active = false
        holdLeft = 0
    }

    fun isSpeech(frame: FloatArray, length: Int, rms: Float): Boolean {
        val n = length.coerceIn(0, frame.size)
        val zcr = if (n <= 1) 0f else zeroCrossingRate(frame, n)
        val startThreshold = maxOf(baseThreshold, noiseFloor * noiseRatio).coerceAtMost(maxAdaptiveThreshold)
        val holdThreshold = startThreshold * holdRatio

        // 확실히 조용한 프레임(완전 묵음 포함)은 히스테리시스 없이 즉시 비발화 → 묵음 플러시 지연 없음.
        if (rms < holdThreshold) {
            active = false
            holdLeft = 0
            adaptNoise(rms, rms <= baseThreshold * 1.5f)
            return false
        }

        // 아주 큰 소리는 ZCR 과 무관하게 발화로 본다(고음성 자음 등 포함).
        val speechLikeZcr = zcr <= zcrMax || rms >= startThreshold * 3f
        if (rms >= startThreshold && speechLikeZcr) {
            active = true
            holdLeft = hangoverFrames.coerceAtLeast(0)
            return true
        }
        if (active && speechLikeZcr) {
            // 유지 임계값과 시작 임계값 사이의 잦아드는 말끝 — hangoverFrames 동안 발화 유지.
            if (holdLeft > 0) {
                holdLeft--
                return true
            }
            active = false
            adaptNoise(rms, false)
            return false
        }
        active = false
        holdLeft = 0
        adaptNoise(rms, rms <= baseThreshold * 1.5f)
        return false
    }

    private fun adaptNoise(rms: Float, canAdapt: Boolean) {
        if (!canAdapt) return
        noiseFloor = noiseFloor * (1f - NOISE_ALPHA) + rms.coerceAtLeast(0f) * NOISE_ALPHA
        val cap = maxAdaptiveThreshold / noiseRatio.coerceAtLeast(1f)
        if (noiseFloor > cap) noiseFloor = cap
    }

    companion object {
        private const val NOISE_ALPHA = 0.02f

        /** 프레임의 제로크로싱 비율(부호 변화 횟수 / 샘플 수). */
        fun zeroCrossingRate(frame: FloatArray, length: Int): Float {
            val n = length.coerceIn(0, frame.size)
            if (n <= 1) return 0f
            var crossings = 0
            var prev = frame[0]
            for (i in 1 until n) {
                val cur = frame[i]
                if ((prev > 0f && cur < 0f) || (prev < 0f && cur > 0f)) crossings++
                if (cur != 0f) prev = cur
            }
            return crossings.toFloat() / n.toFloat()
        }
    }
}
