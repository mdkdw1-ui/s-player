package com.mdkdw1.splayer.audio

import org.junit.Assert.assertArrayEquals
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
 * 스트리밍 WSOLA 역배속 보정기(TimeStretcher) 단위 테스트.
 */
class TimeStretcherTest {

    private fun sine(freqHz: Double, rate: Int, samples: Int, amp: Double = 0.6): FloatArray =
        FloatArray(samples) { i -> (amp * sin(2.0 * PI * freqHz * i / rate)).toFloat() }

    private fun stretchInChunks(
        ts: TimeStretcher,
        input: FloatArray,
        rate: Int,
        chunk: Int
    ): FloatArray {
        val out = ArrayList<Float>(input.size * 2)
        var pos = 0
        while (pos < input.size) {
            val end = minOf(input.size, pos + chunk)
            val piece = ts.process(input.copyOfRange(pos, end), rate)
            for (v in piece) out.add(v)
            pos = end
        }
        for (v in ts.flush()) out.add(v)
        return out.toFloatArray()
    }

    @Test
    fun speed1_0_isBypass_zeroCopy() {
        val ts = TimeStretcher()
        ts.setSpeed(1.0f)
        assertTrue(ts.isBypass)
        val input = sine(440.0, 16000, 1600)
        val out = ts.process(input, 16000)
        assertSame(input, out)          // 변환 없이 같은 배열 그대로 반환
        assertTrue(ts.flush().isEmpty()) // 버퍼링 없음
    }

    @Test
    fun speedUpTo1_02_isBypass() {
        val ts = TimeStretcher()
        ts.setSpeed(1.02f)
        assertTrue(ts.isBypass)
        val input = sine(440.0, 16000, 800)
        assertSame(input, ts.process(input, 16000))
    }

    private fun estimateFrequency(out: FloatArray, rate: Int): Double {
        val start = out.size / 4
        val end = out.size * 3 / 4
        var crossings = 0
        for (i in start + 1 until end) {
            val a = out[i - 1]
            val b = out[i]
            if ((a <= 0f && b > 0f) || (a >= 0f && b < 0f)) crossings++
        }
        val seconds = (end - start) / rate.toDouble()
        return crossings / 2.0 / seconds
    }

    @Test
    fun outputLengthRatio_matchesSpeed_1_25_1_5_2_0() {
        val rate = 16000
        val input = sine(440.0, rate, rate) // 1초
        for (speed in listOf(1.25f, 1.5f, 2.0f)) {
            val ts = TimeStretcher()
            ts.setSpeed(speed)
            val out = stretchInChunks(ts, input, rate, 320)
            val expected = input.size * speed
            val ratio = out.size / expected
            assertTrue(
                "speed=$speed 출력=${out.size} 기대≈$expected 비율=$ratio",
                ratio in 0.9f..1.05f
            )
        }
    }

    @Test
    fun steadyState_100msInput_at2x_producesAbout200msOutput() {
        val rate = 16000
        val ts = TimeStretcher()
        ts.setSpeed(2.0f)

        // 워밍업: 500ms 를 흘려 스트리처 내부 lookahead 버퍼를 채운다.
        val warm = sine(300.0, rate, rate / 2)
        var pos = 0
        while (pos < warm.size) {
            val end = minOf(warm.size, pos + 320)
            ts.process(warm.copyOfRange(pos, end), rate)
            pos = end
        }

        // 이제 정확히 100ms(1600 샘플) 입력 → 2.0x 보정 출력은 약 200ms(3200 샘플)
        val chunk = sine(300.0, rate, 1600)
        val out = ts.process(chunk, rate)
        assertTrue(
            "100ms 입력(2.0x) 출력=${out.size} 샘플 (약 3200 기대)",
            out.size in 2800..3500
        )
    }

    @Test
    fun maxSpeed_allows4x_notClampedTo2x() {
        val ts = TimeStretcher()
        ts.setSpeed(3.0f)
        assertEquals(3.0f, ts.currentSpeed, 0f)
        ts.setSpeed(4.0f)
        assertEquals(4.0f, ts.currentSpeed, 0f)
        assertFalse(ts.isBypass)
        // 범위 밖 값은 1.0x~4.0x 로 클램프
        ts.setSpeed(8.0f)
        assertEquals(4.0f, ts.currentSpeed, 0f)
        ts.setSpeed(0.5f)
        assertEquals(1.0f, ts.currentSpeed, 0f)
        assertTrue(ts.isBypass)
    }

    @Test
    fun outputLengthRatio_matchesSpeed_2_5_3_0_4_0() {
        val rate = 16000
        val input = sine(440.0, rate, rate) // 1초
        for (speed in listOf(2.5f, 3.0f, 4.0f)) {
            val ts = TimeStretcher()
            ts.setSpeed(speed)
            val out = stretchInChunks(ts, input, rate, 320)
            val expected = input.size * speed
            val ratio = out.size / expected
            assertTrue(
                "speed=$speed 출력=${out.size} 기대≈$expected 비율=$ratio",
                ratio in 0.9f..1.05f
            )
        }
    }

    @Test
    fun outputLengthRatio_at48k_highSpeed() {
        // AudioCaptureService 는 48kHz 스테레오를 모노로 섞어 넘긴다.
        val rate = 48000
        val input = sine(440.0, rate, rate / 2) // 0.5초
        for (speed in listOf(2.5f, 3.0f, 4.0f)) {
            val ts = TimeStretcher()
            ts.setSpeed(speed)
            val out = stretchInChunks(ts, input, rate, 960)
            val expected = input.size * speed
            val ratio = out.size / expected
            assertTrue(
                "48k speed=$speed 출력=${out.size} 기대≈$expected 비율=$ratio",
                ratio in 0.9f..1.05f
            )
            val est = estimateFrequency(out, rate)
            assertTrue(
                "48k speed=$speed 피치 추정=${ "%.1f".format(est) }Hz",
                abs(est - 440.0) < 440.0 * 0.05
            )
        }
    }

    @Test
    fun pitchPreserved_at2_5_3_0_4_0() {
        val rate = 16000
        val freq = 440.0
        val input = sine(freq, rate, rate)
        for (speed in listOf(2.5f, 3.0f, 4.0f)) {
            val ts = TimeStretcher()
            ts.setSpeed(speed)
            val out = stretchInChunks(ts, input, rate, 320)
            assertTrue("speed=$speed 출력 비어 있음", out.isNotEmpty())
            val estimated = estimateFrequency(out, rate)
            assertTrue(
                "speed=$speed 피치 유지 실패: 추정=${ "%.1f".format(estimated) }Hz (기대≈${freq}Hz)",
                abs(estimated - freq) < freq * 0.05
            )
        }
    }

    @Test
    fun outputHasNoNaN_orClipping_atHighSpeed() {
        val rate = 16000
        val input = sine(220.0, rate, rate, amp = 0.8)
        for (speed in listOf(2.5f, 3.0f, 4.0f)) {
            val ts = TimeStretcher()
            ts.setSpeed(speed)
            val out = stretchInChunks(ts, input, rate, 480)
            assertTrue("speed=$speed 출력 비어 있음", out.isNotEmpty())
            for (v in out) {
                assertFalse("speed=$speed NaN/Inf 포함", v.isNaN() || v.isInfinite())
                assertTrue("speed=$speed 클리핑: $v", abs(v) <= 1.0f + 1e-3f)
            }
        }
    }

    @Test
    fun streamingChunkConsistency_at4x_allAtOnceVsSmallChunks() {
        val rate = 16000
        val input = sine(330.0, rate, rate / 2)

        val tsAll = TimeStretcher().apply { setSpeed(4.0f) }
        val all = stretchInChunks(tsAll, input, rate, input.size)

        val ts100 = TimeStretcher().apply { setSpeed(4.0f) }
        val chunks100 = stretchInChunks(ts100, input, rate, 100)

        val ts777 = TimeStretcher().apply { setSpeed(4.0f) }
        val chunks777 = stretchInChunks(ts777, input, rate, 777)

        assertEquals(all.size, chunks100.size)
        assertEquals(all.size, chunks777.size)
        assertArrayEquals(all, chunks100, 1e-6f)
        assertArrayEquals(all, chunks777, 1e-6f)
    }

    @Test
    fun streamingContinuousChunks_at4x_noDriftOrBufferGrowth() {
        val rate = 16000
        val ts = TimeStretcher()
        ts.setSpeed(4.0f)
        val chunk = sine(440.0, rate, 480) // 30ms 입력 청크
        var produced = 0
        var maxPiece = 0
        repeat(100) { // 3초 입력 → 4.0x 기대 출력 12초
            val piece = ts.process(chunk, rate)
            produced += piece.size
            if (piece.size > maxPiece) maxPiece = piece.size
        }
        val expected = rate * 3 * 4.0
        val ratio = produced / expected
        assertTrue("4.0x 스트리밍 비율=$ratio produced=$produced expected≈$expected", ratio in 0.9f..1.01f)
        // 30ms 입력(480 샘플)의 출력 조각이 비정상적으로 커지지 않아야 한다(약 4×480 = 1920 샘플 수준).
        assertTrue("출력 조각 최대=$maxPiece 샘플 (버퍼 누적 의심)", maxPiece in 1..(4 * 480 + 4096))
    }

    @Test
    fun rmsEnergy_isPreservedAt4x() {
        val rate = 16000
        val input = sine(440.0, rate, rate, amp = 0.5)
        val ts = TimeStretcher()
        ts.setSpeed(4.0f)
        val out = stretchInChunks(ts, input, rate, 320)

        fun rms(a: FloatArray, from: Int, to: Int): Double {
            var s = 0.0
            for (i in from until to) s += a[i] * a[i]
            return sqrt(s / (to - from))
        }

        val inRms = rms(input, input.size / 4, input.size * 3 / 4)
        val outRms = rms(out, out.size / 4, out.size * 3 / 4)
        assertTrue("4.0x RMS 보존 실패: in=$inRms out=$outRms", abs(inRms - outRms) < inRms * 0.05)
    }

    @Test
    fun pitchPreserved_at2x_notDoubleFrequency() {
        val rate = 16000
        val freq = 440.0
        val input = sine(freq, rate, rate) // 1초
        val ts = TimeStretcher()
        ts.setSpeed(2.0f)
        val out = stretchInChunks(ts, input, rate, 320)

        // 양끝(페이드 인/아웃) 구간을 제외한 중앙부에서 영교차 빈도로 주파수 추정
        val start = out.size / 4
        val end = out.size * 3 / 4
        var crossings = 0
        for (i in start + 1 until end) {
            val a = out[i - 1]
            val b = out[i]
            if ((a <= 0f && b > 0f) || (a >= 0f && b < 0f)) crossings++
        }
        val seconds = (end - start) / rate.toDouble()
        val estimated = crossings / 2.0 / seconds
        assertTrue(
            "피치 유지 실패: 추정=${"%.1f".format(estimated)}Hz (기대≈${freq}Hz, 단순 리샘플이면 880Hz)",
            abs(estimated - freq) < freq * 0.05
        )
    }

    @Test
    fun outputHasNoNaN_orClipping() {
        val rate = 16000
        val input = sine(220.0, rate, rate, amp = 0.8)
        for (speed in listOf(1.25f, 1.5f, 2.0f)) {
            val ts = TimeStretcher()
            ts.setSpeed(speed)
            val out = stretchInChunks(ts, input, rate, 480)
            assertTrue("speed=$speed 출력 비어 있음", out.isNotEmpty())
            for (v in out) {
                assertFalse("NaN/Inf 포함", v.isNaN() || v.isInfinite())
                assertTrue("클리핑: $v", abs(v) <= 1.0f + 1e-3f)
            }
        }
    }

    @Test
    fun streamingChunkConsistency_allAtOnceVsSmallChunks() {
        val rate = 16000
        val input = sine(330.0, rate, rate / 2)

        val tsAll = TimeStretcher().apply { setSpeed(2.0f) }
        val all = stretchInChunks(tsAll, input, rate, input.size)

        val ts100 = TimeStretcher().apply { setSpeed(2.0f) }
        val chunks100 = stretchInChunks(ts100, input, rate, 100)

        val ts777 = TimeStretcher().apply { setSpeed(2.0f) }
        val chunks777 = stretchInChunks(ts777, input, rate, 777)

        assertEquals(all.size, chunks100.size)
        assertEquals(all.size, chunks777.size)
        assertArrayEquals(all, chunks100, 1e-6f)
        assertArrayEquals(all, chunks777, 1e-6f)
    }

    @Test
    fun streamingRate_isStableWithoutBufferGrowth_orDrift() {
        val rate = 16000
        val ts = TimeStretcher()
        ts.setSpeed(1.5f)
        val chunk = sine(440.0, rate, 480) // 30ms 청크
        var produced = 0
        repeat(100) { // 3초 입력
            produced += ts.process(chunk, rate).size
        }
        // 3초 * 1.5 = 4.5초 상당 (초기 lookahead 약 50ms*speed 만큼만 부족)
        val expected = rate * 3 * 1.5
        val ratio = produced / expected
        assertTrue("비율=$ratio produced=$produced expected≈$expected", ratio in 0.9f..1.01f)
    }

    @Test
    fun silence_isStretchedToCorrectDuration() {
        val rate = 16000
        val ts = TimeStretcher()
        ts.setSpeed(2.0f)
        val silence = FloatArray(rate) // 1초 무음
        val out = stretchInChunks(ts, silence, rate, 320)
        val ratio = out.size / (rate * 2.0f)
        assertTrue("무음 1초(2.0x) 출력=${out.size} 비율=$ratio", ratio in 0.9f..1.05f)
        for (v in out) assertTrue("무음인데 0이 아님: $v", abs(v) < 1e-6f)
    }

    @Test
    fun speedChange_switchesBetweenBypassAndStretch() {
        val rate = 16000
        val ts = TimeStretcher()
        val input = sine(440.0, rate, 800)

        ts.setSpeed(1.0f)
        assertSame(input, ts.process(input, rate))

        ts.setSpeed(2.0f)
        assertFalse(ts.isBypass)
        assertEquals(2.0f, ts.currentSpeed, 0f)
        val stretched = ts.process(input, rate)
        assertTrue("2.0x 전환 후 출력이 있어야 함", stretched.isNotEmpty())

        ts.setSpeed(1.0f)
        assertTrue(ts.isBypass)
        assertSame(input, ts.process(input, rate))
    }

    @Test
    fun reset_clearsStateAndRestartsCleanly() {
        val rate = 16000
        val ts = TimeStretcher()
        ts.setSpeed(2.0f)
        ts.process(sine(440.0, rate, 1000), rate)
        ts.reset()

        val fresh = TimeStretcher().apply { setSpeed(2.0f) }
        val input = sine(440.0, rate, rate / 2)
        val afterReset = stretchInChunks(ts, input, rate, 320)
        val expected = stretchInChunks(fresh, input, rate, 320)
        assertEquals(expected.size, afterReset.size)
        assertArrayEquals(expected, afterReset, 1e-6f)
    }

    @Test
    fun rmsEnergy_isPreserved() {
        val rate = 16000
        val input = sine(440.0, rate, rate, amp = 0.5)
        val ts = TimeStretcher()
        ts.setSpeed(2.0f)
        val out = stretchInChunks(ts, input, rate, 320)

        fun rms(a: FloatArray, from: Int, to: Int): Double {
            var s = 0.0
            for (i in from until to) s += a[i] * a[i]
            return sqrt(s / (to - from))
        }

        val inRms = rms(input, input.size / 4, input.size * 3 / 4)
        val outRms = rms(out, out.size / 4, out.size * 3 / 4)
        assertTrue("RMS 보존 실패: in=$inRms out=$outRms", abs(inRms - outRms) < inRms * 0.05)
    }
}
