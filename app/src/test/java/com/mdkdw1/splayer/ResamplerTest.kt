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
}
