package com.mdkdw1.splayer.audio

import com.mdkdw1.splayer.LogBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sin

class ExoPcmAudioTapTest {

    /** 48kHz 스테레오 16-bit PCM 버퍼를 만든다. */
    private fun stereo16(frames: Int, rate: Int = 48000, freq: Double = 440.0): ByteBuffer {
        val b = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val v = (sin(2.0 * Math.PI * freq * i / rate) * 0.5 * 32767).toInt().toShort()
            b.putShort(v)
            b.putShort(v)
        }
        b.flip()
        return b
    }

    @Test
    fun tap_resamples48kStereoTo16kMono_andPreservesBufferPosition() {
        var forwarded = 0L
        val tap = ExoPcmAudioTap(onSamples16k = { _, n -> forwarded += n })
        tap.flush(48000, 2, PcmAudioConverter.ENCODING_PCM_16BIT)
        tap.setCapturing(true)

        val buf = stereo16(4800) // 48kHz 100ms
        val posBefore = buf.position()
        val limitBefore = buf.limit()
        tap.handleBuffer(buf)

        // 100ms → 16kHz 1600 샘플 (±2)
        assertTrue("forwarded=$forwarded", abs(forwarded - 1600) <= 2)
        // TeeAudioProcessor 가 원본 버퍼를 그대로 뒤에 복사하므로 position/limit 을 건드리면 안 된다.
        assertEquals(posBefore, buf.position())
        assertEquals(limitBefore, buf.limit())
        assertEquals(1L, tap.buffersHandled)
    }

    @Test
    fun tap_accumulatesOneSecondTo16kSamples() {
        var forwarded = 0L
        val tap = ExoPcmAudioTap(onSamples16k = { _, n -> forwarded += n })
        tap.flush(48000, 2, PcmAudioConverter.ENCODING_PCM_16BIT)
        tap.setCapturing(true)
        repeat(20) { tap.handleBuffer(stereo16(2400)) } // 20 × 50ms = 1초
        assertTrue("forwarded=$forwarded", abs(forwarded - 16000) <= 10)
    }

    @Test
    fun tap_doesNothingWhenNotCapturing() {
        var forwarded = 0L
        val tap = ExoPcmAudioTap(onSamples16k = { _, n -> forwarded += n })
        tap.flush(48000, 2, PcmAudioConverter.ENCODING_PCM_16BIT)
        // capturing = false
        tap.handleBuffer(stereo16(4800))
        assertEquals(0L, forwarded)
        assertEquals(0L, tap.buffersHandled)
    }

    @Test
    fun tap_16kMono_passesThroughWithoutResampling() {
        var last: FloatArray? = null
        var lastLen = 0
        val tap = ExoPcmAudioTap(onSamples16k = { buf, n ->
            last = buf.copyOf(n)
            lastLen = n
        })
        tap.flush(16000, 1, PcmAudioConverter.ENCODING_PCM_16BIT)
        tap.setCapturing(true)

        val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(16384)
        b.putShort(-16384)
        b.putShort(0)
        b.putShort(32767)
        b.flip()
        tap.handleBuffer(b)
        assertEquals(4, lastLen)
        assertEquals(0.5f, last!![0], 1e-4f)
        assertEquals(-0.5f, last!![1], 1e-4f)
    }

    @Test
    fun tap_floatPcm_stereoDownmix() {
        var last: FloatArray? = null
        var lastLen = 0
        val tap = ExoPcmAudioTap(onSamples16k = { buf, n ->
            last = buf.copyOf(n)
            lastLen = n
        })
        tap.flush(16000, 2, PcmAudioConverter.ENCODING_PCM_FLOAT)
        tap.setCapturing(true)
        val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        b.putFloat(0.5f); b.putFloat(-0.25f)   // 평균 0.125
        b.putFloat(1.0f); b.putFloat(1.0f)     // 1.0
        b.flip()
        tap.handleBuffer(b)
        assertEquals(2, lastLen)
        assertEquals(0.125f, last!![0], 1e-5f)
        assertEquals(1.0f, last!![1], 1e-5f)
    }

    @Test
    fun tap_unsupportedEncoding_ignored() {
        var forwarded = 0L
        val tap = ExoPcmAudioTap(onSamples16k = { _, n -> forwarded += n })
        tap.flush(48000, 2, 999)
        tap.setCapturing(true)
        tap.handleBuffer(ByteBuffer.allocate(16))
        assertEquals(0L, forwarded)
    }

    @Test
    fun tap_resetPhase_restartsOvershootGuard() {
        var forwarded = 0L
        val tap = ExoPcmAudioTap(onSamples16k = { _, n -> forwarded += n })
        tap.flush(48000, 2, PcmAudioConverter.ENCODING_PCM_16BIT)
        tap.setCapturing(true)
        tap.handleBuffer(stereo16(4800))
        val first = forwarded
        tap.resetPhase()
        tap.handleBuffer(stereo16(4800))
        // 매번 1600 샘플 내외
        assertTrue("first=$first second=${forwarded - first}", abs((forwarded - first) - 1600) <= 2)
    }

    // v0.9.0: 🐞 로그에서 즉시 확인 가능하게 첫 포맷(flush)·첫 버퍼 처리만 1회 기록
    @Test
    fun tap_logsFirstPcmFormatAndFirstBufferOnce() {
        LogBus.clear()
        try {
            var forwarded = 0L
            val tap = ExoPcmAudioTap(onSamples16k = { _, n -> forwarded += n })
            tap.flush(48000, 2, PcmAudioConverter.ENCODING_PCM_16BIT)
            tap.flush(48000, 2, PcmAudioConverter.ENCODING_PCM_16BIT) // 두 번째 flush 는 로그 없음
            assertEquals(0L, forwarded)
            tap.setCapturing(true)
            tap.handleBuffer(stereo16(480))
            tap.handleBuffer(stereo16(480)) // 두 번째 버퍼는 로그 없음

            val lines = LogBus.lines.value
            val formatLogs = lines.filter { it.contains("[ExoPcm] PCM 포맷 수신") }
            val bufferLogs = lines.filter { it.contains("[ExoPcm] 첫 PCM 버퍼 처리") }
            assertEquals(1, formatLogs.size)
            assertEquals(1, bufferLogs.size)
            assertTrue(formatLogs[0].contains("48000Hz 2ch"))
            assertTrue(forwarded > 0L)
        } finally {
            LogBus.clear()
        }
    }
}
