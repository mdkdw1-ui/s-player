package com.mdkdw1.splayer.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 저볼륨 자동 게인(LowVolumeAgc) 단위 테스트.
 * 폰 미디어 볼륨 1~2칸의 작은 말소리는 정상 레벨로 키우고,
 * 바닥 잡음/완전 무음은 증폭하지 않는지 검증한다.
 */
class LowVolumeAgcTest {

    private fun sine(amp: Float, n: Int, rate: Int = 16000, freq: Double = 440.0): FloatArray =
        FloatArray(n) { i -> (amp * sin(2.0 * PI * freq * i / rate)).toFloat() }

    private fun rms(a: FloatArray): Double {
        var s = 0.0
        for (v in a) s += v.toDouble() * v
        return sqrt(s / a.size)
    }

    @Test
    fun quietSpeech_volume1to2_isAmplifiedToNormalLevel() {
        // 볼륨 1~2칸 수준의 아주 작은 말소리 (RMS ≈ 0.0035, 약 -49 dBFS)
        val agc = LowVolumeAgc()
        val input = sine(amp = 0.005f, n = 2048)
        val inputRms = rms(input)
        assertTrue("테스트 입력이 저볼륨이어야 함: $inputRms", inputRms in 0.002..0.006)

        var out: FloatArray = input
        repeat(20) { out = agc.process(input) }

        val outRms = rms(out)
        assertFalse(agc.lastGated)
        assertTrue("게인이 충분히 커져야 함: ${agc.currentGain}", agc.currentGain > 15f)
        assertTrue(
            "저볼륨 말소리가 정상 레벨로 증폭되지 않음: in=$inputRms out=$outRms gain=${agc.currentGain}",
            outRms in 0.06..0.11
        )
        // VAD 문턱(0.015)을 확실히 넘어야 한다.
        assertTrue("VAD 문턱 이상이어야 함: $outRms", outRms > 0.015)
        for (v in out) {
            assertFalse("NaN/Inf", v.isNaN() || v.isInfinite())
            assertTrue("클리핑: $v", abs(v) <= 1f)
        }
    }

    @Test
    fun noiseFloor_isNotAmplified() {
        // 완전 무음
        val agc = LowVolumeAgc()
        val silence = FloatArray(1024)
        val outSilence = agc.process(silence)
        assertSame("무음은 증폭 없이 그대로", silence, outSilence)
        assertTrue(agc.lastGated)
        assertEquals(1f, agc.currentGain, 0.0001f)

        // 바닥 잡음 (RMS 0.0003 < noiseFloor 0.0004)
        val tiny = FloatArray(1024) { i -> if (i % 2 == 0) 0.0003f else -0.0003f }
        val outTiny = agc.process(tiny)
        assertSame("노이즈 플로어 이하는 그대로", tiny, outTiny)
        assertTrue(agc.lastGated)
        assertEquals(1f, agc.currentGain, 0.0001f)
        assertTrue(rms(outTiny) < 0.015) // VAD 문턱 미만
    }

    @Test
    fun peakFloor_blocksAmplificationEvenIfRmsAboveNoiseFloor() {
        val agc = LowVolumeAgc()
        // RMS 0.0009 (> noiseFloor 0.0004) 이지만 peak 0.0009 (< peakFloor 0.0012) → 증폭 금지
        val input = FloatArray(1024) { i -> if (i % 2 == 0) 0.0009f else -0.0009f }
        val out = agc.process(input)
        assertSame("peak 플로어 이하는 그대로", input, out)
        assertTrue(agc.lastGated)
        assertEquals(1f, agc.currentGain, 0.0001f)
    }

    @Test
    fun loudSpeech_isLeftUnchanged_zeroCopy() {
        val agc = LowVolumeAgc()
        val loud = sine(amp = 0.15f, n = 1024) // RMS ≈ 0.106 → 이미 목표 이상
        val out = agc.process(loud)
        assertSame("이미 충분히 큰 소리는 복사 없이 그대로", loud, out)
        assertEquals(1f, agc.currentGain, 0.0001f)
    }

    @Test
    fun output_isClampedAndNeverNaN() {
        val agc = LowVolumeAgc()
        // 조용한 구간으로 게인을 최대치까지 올린 뒤, 갑자기 큰 스파이크가 들어오는 상황
        val quiet = sine(amp = 0.003f, n = 2048)
        repeat(20) { agc.process(quiet) }
        assertTrue(agc.currentGain > 15f)

        val spike = FloatArray(2048)
        spike[100] = 0.8f
        spike[1500] = -0.8f
        val out = agc.process(spike)
        var sawClamped = false
        for (v in out) {
            assertFalse("NaN/Inf", v.isNaN() || v.isInfinite())
            assertTrue("클리핑: $v", abs(v) <= 1f)
            if (abs(v) >= 0.999f) sawClamped = true
        }
        assertTrue("큰 스파이크는 ±1 로 클램프되어야 함", sawClamped)
    }

    @Test
    fun reset_restoresUnityGain() {
        val agc = LowVolumeAgc()
        val quiet = sine(amp = 0.003f, n = 1024)
        repeat(10) { agc.process(quiet) }
        assertTrue(agc.currentGain > 1f)
        agc.reset()
        assertEquals(1f, agc.currentGain, 0.0001f)
        assertFalse(agc.lastGated)
    }
}
