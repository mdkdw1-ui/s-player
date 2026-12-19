package com.mdkdw1.splayer.audio

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 소프트웨어 자동 게인(저볼륨 증폭) — AudioPlaybackCapture 로 들어오는 아주 작은 소리
 * (폰 미디어 볼륨 1~2칸)를 VAD / Groq STT 가 다룰 수 있는 정상 레벨로 끌어올린다.
 *
 * - 목표 RMS: [DEFAULT_TARGET_RMS] (약 -21 dBFS)
 * - 최대 게인: [DEFAULT_MAX_GAIN] (32배, +30 dB)
 * - 최소 노이즈 플로어: RMS < [DEFAULT_NOISE_FLOOR_RMS] 이거나 peak < [DEFAULT_PEAK_FLOOR] 이면
 *   "무음/바닥 잡음"으로 보고 증폭하지 않는다(게인을 1.0 으로 서서히 복귀).
 *   실제 무음이나 미세한 디지털 잡음을 32배로 키워 VAD 오인식/Whisper 환각을 만들지 않기 위한 안전장치.
 *   (플로어 경계의 잡음을 최대로 증폭해도 RMS ≈ 0.0004 × 32 = 0.0128 로 VAD 문턱 0.015 미만이다.)
 * - 게인 스무딩: 공격(빠르게 키움) / 해제(느리게 되돌림) 비대칭 EMA 로 펌핑 방지.
 * - 출력은 [-1, 1] 로 클램프해 클리핑/왜곡을 막는다.
 *
 * Android 의존성이 없는 순수 Kotlin → JVM 단위 테스트 가능.
 */
class LowVolumeAgc(
    private val targetRms: Float = DEFAULT_TARGET_RMS,
    private val maxGain: Float = DEFAULT_MAX_GAIN,
    private val noiseFloorRms: Float = DEFAULT_NOISE_FLOOR_RMS,
    private val peakFloor: Float = DEFAULT_PEAK_FLOOR,
    private val attack: Float = DEFAULT_ATTACK,
    private val release: Float = DEFAULT_RELEASE
) {
    companion object {
        const val DEFAULT_TARGET_RMS = 0.09f
        const val DEFAULT_MAX_GAIN = 32f
        const val DEFAULT_NOISE_FLOOR_RMS = 0.0004f   // 약 -68 dBFS
        const val DEFAULT_PEAK_FLOOR = 0.0012f        // 약 -58 dBFS
        const val DEFAULT_ATTACK = 0.35f
        const val DEFAULT_RELEASE = 0.08f
        const val GAIN_MIN = 1.0f

        /** LowVolumeAgc 가 정규화 후 겨냥하는 대략적인 출력 RMS. */
        const val NORMALIZED_RMS_HINT = DEFAULT_TARGET_RMS
    }

    /** 현재 적용 중인 게인 (1.0 = 원본 그대로). */
    @Volatile
    var currentGain: Float = GAIN_MIN
        private set

    @Volatile
    var lastInputRms: Float = 0f
        private set

    @Volatile
    var lastPeak: Float = 0f
        private set

    /** 이번 청크가 노이즈 플로어 이하라 증폭을 건너뛰었는지. */
    @Volatile
    var lastGated: Boolean = false
        private set

    @Synchronized
    fun reset() {
        currentGain = GAIN_MIN
        lastInputRms = 0f
        lastPeak = 0f
        lastGated = false
    }

    /**
     * 입력 청크를 정규화한다.
     * - 증폭이 필요 없으면(게인 ≈ 1) 복사 없이 입력 배열을 그대로 돌려준다.
     * - 노이즈 플로어 이하이면 입력 배열을 그대로 돌려준다(증폭 없음).
     */
    @Synchronized
    fun process(input: FloatArray): FloatArray {
        if (input.isEmpty()) return input
        val rms = computeRms(input)
        val peak = computePeak(input)
        lastInputRms = rms
        lastPeak = peak

        if (rms < noiseFloorRms || peak < peakFloor) {
            // 바닥 잡음/완전 무음: 증폭하지 않고 게인을 1.0 으로 되돌린다.
            lastGated = true
            currentGain += (GAIN_MIN - currentGain) * release
            if (currentGain < GAIN_MIN + 0.01f) currentGain = GAIN_MIN
            return input
        }

        lastGated = false
        val desired = (targetRms / rms).coerceIn(GAIN_MIN, maxGain)
        val alpha = if (desired > currentGain) attack else release
        currentGain = (currentGain + (desired - currentGain) * alpha).coerceIn(GAIN_MIN, maxGain)

        if (abs(currentGain - 1f) < 0.01f) {
            currentGain = GAIN_MIN
            return input
        }

        val g = currentGain
        val out = FloatArray(input.size)
        for (i in input.indices) {
            out[i] = (input[i] * g).coerceIn(-1f, 1f)
        }
        return out
    }

    private fun computeRms(arr: FloatArray): Float {
        var sum = 0.0
        for (v in arr) sum += v.toDouble() * v
        return sqrt(sum / arr.size).toFloat()
    }

    private fun computePeak(arr: FloatArray): Float {
        var p = 0f
        for (v in arr) {
            val a = abs(v)
            if (a > p) p = a
        }
        return p
    }
}
