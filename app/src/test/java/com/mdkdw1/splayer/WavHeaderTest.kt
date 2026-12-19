package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavHeaderTest {

    private fun buildWav(
        sampleRate: Int = 16000,
        channels: Int = 1,
        bits: Int = 16,
        dataBytes: Int = 32000,
        withExtraChunk: Boolean = false
    ): ByteArray {
        val extra = if (withExtraChunk) 16 else 0  // "LIST"(4) + size(4) + body 8
        val buf = ByteBuffer.allocate(44 + extra + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()); buf.putInt(36 + extra + dataBytes)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray()); buf.putInt(16)
        buf.putShort(1); buf.putShort(channels.toShort())
        buf.putInt(sampleRate); buf.putInt(sampleRate * channels * bits / 8)
        buf.putShort((channels * bits / 8).toShort()); buf.putShort(bits.toShort())
        if (withExtraChunk) {
            buf.put("LIST".toByteArray()); buf.putInt(8)
            buf.put("INFO".toByteArray()); buf.putInt(0)
        }
        buf.put("data".toByteArray()); buf.putInt(dataBytes)
        repeat(dataBytes) { buf.put(0) }
        return buf.array()
    }

    private fun parse(bytes: ByteArray): WavHeader.Info? =
        WavHeader.parse(bytes.size.toLong()) { pos, buf, off, len ->
            if (pos >= bytes.size) return@parse 0
            val n = minOf(len.toLong(), bytes.size - pos).toInt()
            System.arraycopy(bytes, pos.toInt(), buf, off, n)
            n
        }

    @Test
    fun parse_canonical44Header() {
        val info = parse(buildWav())
        assertNotNull(info)
        assertEquals(16000, info!!.sampleRate)
        assertEquals(1, info.channels)
        assertEquals(16, info.bitsPerSample)
        assertEquals(44L, info.dataOffset)
        assertEquals(32000L, info.dataSize)
        assertEquals(32000, info.bytesPerSecond)
    }

    @Test
    fun parse_skipsExtraChunksBeforeData() {
        val info = parse(buildWav(withExtraChunk = true))
        assertNotNull(info)
        assertEquals(60L, info!!.dataOffset)
        assertEquals(32000L, info.dataSize)
    }

    @Test
    fun parse_rejectsNonRiff() {
        val bytes = buildWav()
        bytes[0] = 'X'.code.toByte()
        assertNull(parse(bytes))
    }

    @Test
    fun parse_rejectsTruncated() {
        val bytes = buildWav().copyOf(40)
        assertNull(parse(bytes))
    }

    @Test
    fun parse_rejectsNonPcm() {
        val bytes = buildWav()
        bytes[20] = 3 // IEEE float format
        assertNull(parse(bytes))
    }
}
