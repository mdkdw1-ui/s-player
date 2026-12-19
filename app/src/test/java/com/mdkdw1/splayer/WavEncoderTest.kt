package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavEncoderTest {

    @Test
    fun encode_resamples48kTo16kMono16bit() {
        val samples = FloatArray(48000) { 0.5f }
        val wav = WavEncoder.encode(samples, 48000, 16000)
        val expectedDataBytes = 16000 * 2
        assertEquals(44 + expectedDataBytes, wav.size)

        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + expectedDataBytes, bb.getInt(4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals(1, bb.getShort(20).toInt())          // PCM
        assertEquals(1, bb.getShort(22).toInt())          // mono
        assertEquals(16000, bb.getInt(24))                // sample rate
        assertEquals(32000, bb.getInt(28))                // byte rate
        assertEquals(2, bb.getShort(32).toInt())          // block align
        assertEquals(16, bb.getShort(34).toInt())         // bits
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(expectedDataBytes, bb.getInt(40))
        // 첫 샘플 ≈ 0.5 * 32767
        assertEquals(16383, bb.getShort(44).toInt())
    }

    @Test
    fun encode_clampsOutOfRangeSamples() {
        val wav = WavEncoder.encode(floatArrayOf(2f, -2f), 16000, 16000)
        val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(32767, bb.getShort(44).toInt())
        assertEquals(-32767, bb.getShort(46).toInt())
    }

    @Test
    fun encode_emptyReturnsHeaderOnly() {
        val wav = WavEncoder.encode(FloatArray(0), 16000, 16000)
        assertEquals(44, wav.size)
    }
}
