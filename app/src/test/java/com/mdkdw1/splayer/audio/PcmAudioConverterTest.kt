package com.mdkdw1.splayer.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmAudioConverterTest {

    private fun bb(vararg bytes: Int): ByteBuffer {
        val b = ByteBuffer.allocate(bytes.size)
        for (v in bytes) b.put(v.toByte())
        b.flip()
        return b
    }

    private fun bufferLE16(values: ShortArray): ByteBuffer {
        val b = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (v in values) b.putShort(v)
        b.flip()
        return b
    }

    @Test
    fun pcm16Mono_decodesNormalizedFloats() {
        val buf = bufferLE16(shortArrayOf(0, 16384, -16384, 32767))
        val out = PcmAudioConverter.decodeToMono(buf, 1, PcmAudioConverter.ENCODING_PCM_16BIT)
        assertEquals(4, out.size)
        assertEquals(0f, out[0], 1e-4f)
        assertEquals(0.5f, out[1], 1e-4f)
        assertEquals(-0.5f, out[2], 1e-4f)
        assertEquals(32767f / 32768f, out[3], 1e-4f)
    }

    @Test
    fun pcm16Stereo_downmixesByAverage() {
        // 프레임: (L=0.5, R=-0.5), (L=1.0, R=0.0)
        val buf = bufferLE16(shortArrayOf(16384, -16384, 32767, 0))
        val out = PcmAudioConverter.decodeToMono(buf, 2, PcmAudioConverter.ENCODING_PCM_16BIT)
        assertEquals(2, out.size)
        assertEquals(0f, out[0], 1e-4f)
        assertEquals(0.5f, out[1], 2e-4f)
    }

    @Test
    fun pcm16BigEndian_decodes() {
        val buf = bb(0x40, 0x00, 0xC0, 0x00)
        val out = PcmAudioConverter.decodeToMono(buf, 1, PcmAudioConverter.ENCODING_PCM_16BIT_BIG_ENDIAN)
        assertEquals(2, out.size)
        assertEquals(0.5f, out[0], 1e-4f)
        assertEquals(-0.5f, out[1], 1e-4f)
    }

    @Test
    fun pcm8Bit_decodesUnsignedCentered() {
        val buf = bb(128, 192, 64, 0)
        val out = PcmAudioConverter.decodeToMono(buf, 1, PcmAudioConverter.ENCODING_PCM_8BIT)
        assertEquals(4, out.size)
        assertEquals(0f, out[0], 1e-4f)
        assertEquals(0.5f, out[1], 1e-4f)
        assertEquals(-0.5f, out[2], 1e-4f)
        assertEquals(-1f, out[3], 1e-4f)
    }

    @Test
    fun pcm24Bit_decodesSigned() {
        // 0x400000 = 0.5, 0xC00000 = -0.5 (LE: 00 00 40 / 00 00 C0)
        val buf = bb(0x00, 0x00, 0x40, 0x00, 0x00, 0xC0)
        val out = PcmAudioConverter.decodeToMono(buf, 1, PcmAudioConverter.ENCODING_PCM_24BIT)
        assertEquals(2, out.size)
        assertEquals(0.5f, out[0], 1e-4f)
        assertEquals(-0.5f, out[1], 1e-4f)
    }

    @Test
    fun pcm32Bit_decodes() {
        val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(Int.MIN_VALUE / 2)   // -0.5
        b.putInt(Int.MAX_VALUE / 2)   // ~0.5
        b.flip()
        val out = PcmAudioConverter.decodeToMono(b, 1, PcmAudioConverter.ENCODING_PCM_32BIT)
        assertEquals(2, out.size)
        assertEquals(-0.5f, out[0], 1e-3f)
        assertEquals(0.5f, out[1], 1e-3f)
    }

    @Test
    fun floatPcm_decodes() {
        val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        b.putFloat(0.25f)
        b.putFloat(-0.75f)
        b.flip()
        val out = PcmAudioConverter.decodeToMono(b, 1, PcmAudioConverter.ENCODING_PCM_FLOAT)
        assertEquals(2, out.size)
        assertEquals(0.25f, out[0], 1e-6f)
        assertEquals(-0.75f, out[1], 1e-6f)
    }

    @Test
    fun positionOffset_isRespected() {
        // 앞 2바이트는 건너뛰고(이미 읽은 버퍼) 나머지만 디코딩해야 한다.
        val b = bufferLE16(shortArrayOf(0, 16384, -16384))
        b.position(2)
        val out = PcmAudioConverter.decodeToMono(b, 1, PcmAudioConverter.ENCODING_PCM_16BIT)
        assertEquals(2, out.size)
        assertEquals(0.5f, out[0], 1e-4f)
        assertEquals(-0.5f, out[1], 1e-4f)
    }

    @Test
    fun decodeInto_reusesCallerBufferAndReturnsCount() {
        val buf = bufferLE16(shortArrayOf(0, 16384, -16384, 32767))
        val out = FloatArray(4)
        val n = PcmAudioConverter.decodeToMono(buf, 1, PcmAudioConverter.ENCODING_PCM_16BIT, out)
        assertEquals(4, n)
        assertEquals(0.5f, out[1], 1e-4f)
        // 같은 버퍼를 다시 써도 정상 동작 (내부 상태 없음)
        buf.rewind()
        val n2 = PcmAudioConverter.decodeToMono(buf, 1, PcmAudioConverter.ENCODING_PCM_16BIT, out)
        assertEquals(4, n2)
        assertEquals(-0.5f, out[2], 1e-4f)
    }

    @Test
    fun decodeInto_smallerOutBufferTruncatesSafely() {
        val buf = bufferLE16(shortArrayOf(0, 16384, -16384, 32767))
        val out = FloatArray(2)
        val n = PcmAudioConverter.decodeToMono(buf, 1, PcmAudioConverter.ENCODING_PCM_16BIT, out)
        assertEquals(2, n)
        assertEquals(0.5f, out[1], 1e-4f)
    }

    @Test
    fun frameCount_handlesUnalignedTail() {
        val buf = ByteBuffer.allocate(7) // 16bit stereo: 4바이트/프레임 → 1프레임 + 3바이트 꼬리
        assertEquals(1, PcmAudioConverter.frameCount(buf, 2, PcmAudioConverter.ENCODING_PCM_16BIT))
        assertEquals(3, PcmAudioConverter.frameCount(buf, 1, PcmAudioConverter.ENCODING_PCM_16BIT))
    }

    @Test
    fun unsupportedEncoding_returnsEmpty() {
        val buf = ByteBuffer.allocate(8)
        assertEquals(0, PcmAudioConverter.bytesPerSample(12345))
        assertEquals(0, PcmAudioConverter.decodeToMono(buf, 1, 12345).size)
        val out = FloatArray(4)
        assertEquals(0, PcmAudioConverter.decodeToMono(buf, 1, 12345, out))
    }

    @Test
    fun emptyOrInvalidChannels_returnsEmpty() {
        val buf = bufferLE16(shortArrayOf(1, 2, 3, 4))
        assertEquals(0, PcmAudioConverter.decodeToMono(buf, 0, PcmAudioConverter.ENCODING_PCM_16BIT).size)
        val empty = ByteBuffer.allocate(0)
        assertEquals(0, PcmAudioConverter.decodeToMono(empty, 1, PcmAudioConverter.ENCODING_PCM_16BIT).size)
        assertTrue(PcmAudioConverter.resolveFormat(PcmAudioConverter.ENCODING_PCM_FLOAT)!!.bytesPerSample == 4)
    }
}
