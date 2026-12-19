package com.mdkdw1.splayer.audio

import java.nio.ByteBuffer

/**
 * v0.8.9: ExoPlayer `TeeAudioProcessor` 로 들어오는 디코딩 PCM 버퍼(ByteBuffer)를
 * 모노 FloatArray 로 변환한다.
 *
 * - 버퍼를 복사/duplicate 하지 않고 절대 인덱스(`get(index)`)로 읽어 **할당 없는** 디코딩을 한다.
 * - 리틀엔디언 8/16/24/32-bit 및 float PCM, 그리고 Media3 의 big-endian 변형 상수를 지원한다.
 * - 다채널은 평균으로 다운믹스한다.
 *
 * 순수 Kotlin 이라 JVM 단위 테스트에서 그대로 검증한다.
 */
object PcmAudioConverter {

    // androidx.media3.common.C 의 인코딩 상수 (JVM 테스트에서도 쓸 수 있게 값으로 둔다)
    const val ENCODING_PCM_8BIT = 3
    const val ENCODING_PCM_16BIT = 2
    const val ENCODING_PCM_24BIT = 21
    const val ENCODING_PCM_32BIT = 22
    const val ENCODING_PCM_FLOAT = 4

    const val ENCODING_PCM_16BIT_BIG_ENDIAN = 268435456
    const val ENCODING_PCM_24BIT_BIG_ENDIAN = 1342177280
    const val ENCODING_PCM_32BIT_BIG_ENDIAN = 1610612736

    data class Format(val baseEncoding: Int, val bytesPerSample: Int, val bigEndian: Boolean)

    fun resolveFormat(encoding: Int): Format? = when (encoding) {
        ENCODING_PCM_8BIT -> Format(ENCODING_PCM_8BIT, 1, false)
        ENCODING_PCM_16BIT -> Format(ENCODING_PCM_16BIT, 2, false)
        ENCODING_PCM_16BIT_BIG_ENDIAN -> Format(ENCODING_PCM_16BIT, 2, true)
        ENCODING_PCM_24BIT -> Format(ENCODING_PCM_24BIT, 3, false)
        ENCODING_PCM_24BIT_BIG_ENDIAN -> Format(ENCODING_PCM_24BIT, 3, true)
        ENCODING_PCM_32BIT -> Format(ENCODING_PCM_32BIT, 4, false)
        ENCODING_PCM_32BIT_BIG_ENDIAN -> Format(ENCODING_PCM_32BIT, 4, true)
        ENCODING_PCM_FLOAT -> Format(ENCODING_PCM_FLOAT, 4, false)
        else -> null
    }

    /** 샘플 하나의 바이트 수. 지원하지 않는 인코딩이면 0. */
    fun bytesPerSample(encoding: Int): Int = resolveFormat(encoding)?.bytesPerSample ?: 0

    /** [buffer] 의 position..limit 구간에 있는 프레임(샘플×채널) 수. */
    fun frameCount(buffer: ByteBuffer, channels: Int, encoding: Int): Int {
        if (channels <= 0) return 0
        val bps = bytesPerSample(encoding)
        if (bps <= 0) return 0
        val remaining = buffer.limit() - buffer.position()
        if (remaining <= 0) return 0
        return remaining / (bps * channels)
    }

    /**
     * [buffer] 를 모노 FloatArray([out]) 로 디코딩한다.
     * 반환값은 기록한 샘플 수. [out] 이 부족하면 들어가는 만큼만 기록한다.
     */
    fun decodeToMono(buffer: ByteBuffer, channels: Int, encoding: Int, out: FloatArray): Int {
        val fmt = resolveFormat(encoding) ?: return 0
        if (channels <= 0) return 0
        val frames = frameCount(buffer, channels, encoding)
        if (frames <= 0) return 0
        val count = minOf(frames, out.size)
        val frameBytes = fmt.bytesPerSample * channels
        val start = buffer.position()
        var idx = start
        for (f in 0 until count) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += readSample(buffer, idx + c * fmt.bytesPerSample, fmt)
            }
            out[f] = if (channels == 1) sum else sum / channels
            idx += frameBytes
        }
        return count
    }

    /** 편의용: 필요한 크기의 새 FloatArray 를 만들어 디코딩한다. */
    fun decodeToMono(buffer: ByteBuffer, channels: Int, encoding: Int): FloatArray {
        val frames = frameCount(buffer, channels, encoding)
        if (frames <= 0) return FloatArray(0)
        val out = FloatArray(frames)
        val n = decodeToMono(buffer, channels, encoding, out)
        return if (n == out.size) out else out.copyOf(n)
    }

    private fun readSample(b: ByteBuffer, i: Int, fmt: Format): Float = when (fmt.baseEncoding) {
        ENCODING_PCM_8BIT -> ((b.get(i).toInt() and 0xFF) - 128) / 128f

        ENCODING_PCM_16BIT -> {
            val b0 = b.get(i).toInt() and 0xFF
            val b1 = b.get(i + 1).toInt() and 0xFF
            val v = if (fmt.bigEndian) (b0 shl 8) or b1 else (b1 shl 8) or b0
            v.toShort().toFloat() / 32768f
        }

        ENCODING_PCM_24BIT -> {
            val b0 = b.get(i).toInt() and 0xFF
            val b1 = b.get(i + 1).toInt() and 0xFF
            val b2 = b.get(i + 2).toInt() and 0xFF
            var v = if (fmt.bigEndian) (b0 shl 16) or (b1 shl 8) or b2
            else (b2 shl 16) or (b1 shl 8) or b0
            if (v and 0x800000 != 0) v = v or -0x1000000
            v.toFloat() / 8388608f
        }

        ENCODING_PCM_32BIT -> {
            val b0 = b.get(i).toInt() and 0xFF
            val b1 = b.get(i + 1).toInt() and 0xFF
            val b2 = b.get(i + 2).toInt() and 0xFF
            val b3 = b.get(i + 3).toInt() and 0xFF
            val v = if (fmt.bigEndian) (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
            else (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
            v.toFloat() / 2147483648f
        }

        ENCODING_PCM_FLOAT -> {
            val b0 = b.get(i).toInt() and 0xFF
            val b1 = b.get(i + 1).toInt() and 0xFF
            val b2 = b.get(i + 2).toInt() and 0xFF
            val b3 = b.get(i + 3).toInt() and 0xFF
            val bits = if (fmt.bigEndian) (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
            else (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
            Float.fromBits(bits)
        }

        else -> 0f
    }
}
