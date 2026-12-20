package com.mdkdw1.splayer.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * v0.9.5: 에너지/ZCR + 적응형 노이즈 플로어 + 히스테리시스 발화 판정 테스트.
 */
class AdaptiveVadTest {

    private val rate = PcmSubtitlePolicy.SAMPLE_RATE
    private val frame = PcmSubtitlePolicy.frameSamples()

    private fun tone(amp: Double, freq: Double = 1000.0, n: Int = frame): FloatArray =
        FloatArray(n) { i -> (sin(2.0 * PI * freq * i / rate) * amp).toFloat() }

    private fun rms(a: FloatArray): Float = PcmSubtitlePolicy.rms(a, 0, a.size)

    @Test
    fun pureToneAboveThreshold_isSpeech() {
        val c = AdaptiveVadClassifier()
        val f = tone(0.2)
        assertTrue(c.isSpeech(f, f.size, rms(f)))
        assertTrue(c.isActive)
    }

    @Test
    fun silenceZeros_immediatelyNonSpeechWithNoHangover() {
        val c = AdaptiveVadClassifier()
        val speech = tone(0.2)
        assertTrue(c.isSpeech(speech, speech.size, rms(speech)))
        val silent = FloatArray(frame)
        assertFalse(c.isSpeech(silent, silent.size, 0f))
        assertFalse(c.isActive)
        // 적응형 노이즈 플로어는 묵음에서 0 으로 수렴한다
        assertEquals(0f, c.noiseFloorEstimate, 0.0001f)
    }

    @Test
    fun lowLevelNoise_staysBelowAdaptiveThreshold() {
        val c = AdaptiveVadClassifier()
        val low = tone(0.005) // RMS ≈ 0.0035 < 0.012
        repeat(40) {
            assertFalse(c.isSpeech(low, low.size, rms(low)))
        }
        // 노이즈 플로어가 올라가도 시작 임계값은 기본 0.012 이상을 유지해 저레벨 소음은 계속 비발화
        assertTrue(c.noiseFloorEstimate > 0f)
        assertFalse(c.isSpeech(low, low.size, rms(low)))
        // 확실한 발화는 여전히 감지
        val speech = tone(0.2)
        assertTrue(c.isSpeech(speech, speech.size, rms(speech)))
    }

    @Test
    fun softTrailingSyllable_isHeldByHysteresisForHangoverFrames() {
        val c = AdaptiveVadClassifier()
        val speech = tone(0.2)
        assertTrue(c.isSpeech(speech, speech.size, rms(speech)))
        // 잦아드는 말끝: RMS ≈ 0.0085 (유지 임계값 0.0066 이상, 시작 임계값 0.012 미만)
        val soft = tone(0.012)
        val softRms = rms(soft)
        assertTrue(softRms > PcmSubtitlePolicy.SPEECH_RMS_THRESHOLD * PcmSubtitlePolicy.HOLD_THRESHOLD_RATIO)
        assertTrue(softRms < PcmSubtitlePolicy.SPEECH_RMS_THRESHOLD)
        var held = 0
        repeat(6) {
            if (c.isSpeech(soft, soft.size, softRms)) held++
        }
        assertEquals(PcmSubtitlePolicy.HANGOVER_FRAMES, held)
        // 이후에는 비발화
        assertFalse(c.isSpeech(soft, soft.size, softRms))
    }

    @Test
    fun highZcrDigitalNoise_isRejectedUnlessVeryLoud() {
        val c = AdaptiveVadClassifier()
        // 교번 ±샘플: ZCR = 1.0 > ZCR_MAX_SPEECH, RMS = 0.02 (시작 임계값 0.012 초과, 3배 0.036 미만)
        val buzz = FloatArray(frame) { i -> if (i % 2 == 0) 0.02f else -0.02f }
        assertTrue(AdaptiveVadClassifier.zeroCrossingRate(buzz, buzz.size) > 0.9f)
        assertFalse(c.isSpeech(buzz, buzz.size, rms(buzz)))
        // 아주 큰 소리는 ZCR 과 무관하게 발화로 본다
        val loudBuzz = FloatArray(frame) { i -> if (i % 2 == 0) 0.1f else -0.1f }
        assertTrue(c.isSpeech(loudBuzz, loudBuzz.size, rms(loudBuzz)))
    }

    @Test
    fun zeroCrossingRate_countsSignChangesOnly() {
        val alternating = FloatArray(100) { i -> if (i % 2 == 0) 1f else -1f }
        assertEquals(0.99f, AdaptiveVadClassifier.zeroCrossingRate(alternating, 100), 0.02f)
        val zeros = FloatArray(100)
        assertEquals(0f, AdaptiveVadClassifier.zeroCrossingRate(zeros, 100), 0.0001f)
        // 1kHz 사인(16kHz): 2*1000/16000 = 0.125
        val sine = FloatArray(1600) { i -> sin(2.0 * PI * 1000.0 * i / 16000.0).toFloat() }
        assertEquals(0.125f, AdaptiveVadClassifier.zeroCrossingRate(sine, sine.size), 0.01f)
    }

    @Test
    fun reset_clearsFloorAndHysteresis() {
        val c = AdaptiveVadClassifier()
        val speech = tone(0.2)
        c.isSpeech(speech, speech.size, rms(speech))
        c.reset()
        assertFalse(c.isActive)
        assertEquals(0f, c.noiseFloorEstimate, 0.0001f)
    }
}
