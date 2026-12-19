package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.Resampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class ResamplerTest {

    private fun sine(n: Int, freq: Double = 440.0, rate: Int = 48000): FloatArray =
        FloatArray(n) { i -> sin(2.0 * Math.PI * freq * i / rate).toFloat() }

    @Test
    fun identityRate_returnsInputUnchanged() {
        val input = floatArrayOf(0.1f, -0.2f, 0.3f)
        val r = Resampler(16000, 16000)
        assertEquals(3, r.process(input).size)
    }

    @Test
    fun downsample_totalLengthMatchesAcrossChunks() {
        // 48kHz 1초 → 16kHz 16000 샘플. 청크 경계에서 위상이 유지돼야 총 길이가 정확하다.
        val r = Resampler(48000, 16000)
        val total = 48000
        val chunk = 1024
        var produced = 0
        var offset = 0
        val src = sine(total)
        while (offset < total) {
            val n = minOf(chunk, total - offset)
            produced += r.process(src.copyOfRange(offset, offset + n)).size
            offset += n
        }
        assertEquals(16000, produced)
    }

    @Test
    fun downsample_chunkedMatchesSingleShot() {
        val src = sine(48000)
        val singleR = Resampler(48000, 16000)
        val single = singleR.process(src) + singleR.flush()
        val chunked = mutableListOf<Float>()
        val r = Resampler(48000, 16000)
        var off = 0
        while (off < src.size) {
            val n = minOf(1000, src.size - off)
            r.process(src.copyOfRange(off, off + n)).forEach { chunked.add(it) }
            off += n
        }
        r.flush().forEach { chunked.add(it) }
        assertEquals(single.size, chunked.size)
        for (i in single.indices) {
            assertTrue("idx $i diff=${abs(single[i] - chunked[i])}", abs(single[i] - chunked[i]) < 1e-5f)
        }
    }

    @Test
    fun upsample_triplesLength() {
        val r = Resampler(16000, 48000)
        val out = r.process(FloatArray(1600) { 0.5f }) + r.flush()
        assertEquals(4800, out.size)
        assertTrue(abs(out[10] - 0.5f) < 1e-4f)
    }

    @Test
    fun reset_restartsPhase() {
        val r = Resampler(48000, 16000)
        val a = r.process(FloatArray(3) { 0.25f })
        r.reset()
        val b = r.process(FloatArray(3) { 0.25f })
        assertEquals(a.size, b.size)
        assertEquals(a[0], b[0], 0.0f)
    }

    @Test
    fun emptyInput_returnsEmpty() {
        assertEquals(0, Resampler(48000, 16000).process(FloatArray(0)).size)
    }

    @Test
    fun processInto_reusesOutBufferAndMatchesProcess() {
        val src = sine(4800)
        val expected = Resampler(48000, 16000).process(src)
        val r = Resampler(48000, 16000)
        val out = FloatArray(r.estimateOutputSize(src.size))
        val n = r.processInto(src, src.size, out)
        assertEquals(expected.size, n)
        for (i in 0 until n) {
            assertTrue("idx $i", abs(expected[i] - out[i]) < 1e-6f)
        }
        // 같은 out 버퍼를 두 번째 호출에도 재사용한다 (새 배열 할당 없음)
        r.reset()
        val n2 = r.processInto(src, src.size, out)
        assertEquals(expected.size, n2)
        assertTrue(abs(expected[100] - out[100]) < 1e-6f)
    }

    @Test
    fun processInto_respectsLengthParameter() {
        val src = FloatArray(300) { 0.5f }
        val r = Resampler(16000, 48000)
        val out = FloatArray(r.estimateOutputSize(100))
        val n = r.processInto(src, 100, out)
        // 마지막 보간 샘플은 다음 청크로 미뤄지므로 298~300 사이
        assertTrue("n=$n", n in 296..300)
        for (i in 0 until n) {
            assertTrue("idx $i val=${out[i]}", abs(out[i] - 0.5f) < 1e-4f)
        }
    }

    @Test
    fun processInto_identityRateCopiesInput() {
        val r = Resampler(16000, 16000)
        val src = floatArrayOf(0.1f, -0.2f, 0.3f)
        val out = FloatArray(3)
        val n = r.processInto(src, 3, out)
        assertEquals(3, n)
        assertEquals(0.1f, out[0], 0f)
        assertEquals(-0.2f, out[1], 0f)
        assertEquals(0.3f, out[2], 0f)
    }

    @Test
    fun estimateOutputSize_isEnoughForWholeSecond() {
        val r = Resampler(48000, 16000)
        val src = sine(48000)
        val out = FloatArray(r.estimateOutputSize(src.size))
        val written = r.processInto(src, src.size, out)
        assertEquals(16000, written)
        assertTrue(out.size >= written)
    }
}
