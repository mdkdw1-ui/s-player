package com.mdkdw1.splayer.audio

import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.mdkdw1.splayer.LogBus
import java.nio.ByteBuffer

/**
 * v0.8.9: ExoPlayer `TeeAudioProcessor.AudioBufferSink` 구현.
 *
 * ExoPlayer 가 영상을 재생하며 디코딩한 PCM(플레이어 볼륨과 무관)을 받아
 * - 모노로 다운믹스하고
 * - 16kHz 로 리샘플한 뒤
 * - [onSamples16k] 로 (재사용 버퍼, 샘플 수) 를 넘긴다.
 *
 * 버퍼/배열은 재사용하고 ByteBuffer 도 복사하지 않고 절대 인덱스로 읽어
 * 1.0x~4.0x 배속에서도 오디오 스레드에 할당 부담을 주지 않는다.
 * [onSamples16k] 는 호출이 끝나기 전에 버퍼 내용을 소비해야 한다(엔진이 청커 버퍼로 복사).
 */
class ExoPcmAudioTap(
    private val onSamples16k: (FloatArray, Int) -> Unit,
    private val targetRate: Int = PcmSubtitlePolicy.SAMPLE_RATE
) : TeeAudioProcessor.AudioBufferSink {

    private val lock = Any()

    @Volatile
    private var capturing = false

    private var formatValid = false
    private var sourceRate = 0
    private var channels = 0
    private var encoding = 0
    private var resampler: Resampler? = null

    // v0.9.0: 🐞 로그에서 PCM 도달 여부를 즉시 확인할 수 있게 첫 포맷/첫 버퍼만 1회 기록한다.
    private var formatLogged = false
    private var firstBufferLogged = false

    private var monoBuf = FloatArray(4096)
    private var outBuf = FloatArray(4096)

    @Volatile
    var buffersHandled: Long = 0L
        private set

    @Volatile
    var samplesForwarded: Long = 0L
        private set

    val isCapturing: Boolean
        get() = capturing

    val sampleRateHz: Int
        get() = synchronized(lock) { sourceRate }

    val channelCount: Int
        get() = synchronized(lock) { channels }

    val encodingValue: Int
        get() = synchronized(lock) { encoding }

    /** PCM 수집 on/off. 일시정지·해제·자막 OFF 시 false 로 두면 버퍼를 건드리지 않는다. */
    fun setCapturing(on: Boolean) {
        if (capturing == on) return
        capturing = on
        synchronized(lock) {
            if (!on) resampler?.reset()
        }
    }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        var logMsg: String? = null
        synchronized(lock) {
            sourceRate = sampleRateHz
            channels = channelCount
            this.encoding = encoding
            val supported = sampleRateHz > 0 && channelCount > 0 &&
                PcmAudioConverter.bytesPerSample(encoding) > 0
            formatValid = supported
            resampler = if (supported && sampleRateHz != targetRate) {
                Resampler(sampleRateHz, targetRate)
            } else null
            if (!formatLogged) {
                formatLogged = true
                logMsg = "PCM 포맷 수신: ${sampleRateHz}Hz ${channelCount}ch encoding=$encoding" +
                    if (supported) "" else " (미지원)"
            }
        }
        logMsg?.let { LogBus.log("ExoPcm", it) }
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (!capturing) return
        var logMsg: String? = null
        synchronized(lock) {
            if (!formatValid) return
            val bps = PcmAudioConverter.bytesPerSample(encoding)
            if (bps <= 0) return
            val frames = (buffer.limit() - buffer.position()) / (bps * channels)
            if (frames <= 0) return
            if (monoBuf.size < frames) monoBuf = FloatArray(frames)
            val n = PcmAudioConverter.decodeToMono(buffer, channels, encoding, monoBuf)
            if (n <= 0) return
            val res = resampler
            var forwarded = 0
            if (res == null) {
                onSamples16k(monoBuf, n)
                samplesForwarded += n
                forwarded = n
            } else {
                val needed = res.estimateOutputSize(n)
                if (outBuf.size < needed) outBuf = FloatArray(needed)
                val outN = res.processInto(monoBuf, n, outBuf)
                if (outN > 0) {
                    onSamples16k(outBuf, outN)
                    samplesForwarded += outN
                    forwarded = outN
                }
            }
            buffersHandled++
            if (forwarded > 0 && !firstBufferLogged) {
                firstBufferLogged = true
                logMsg = "첫 PCM 버퍼 처리: ${forwarded}샘플 (${sourceRate}Hz ${channels}ch → ${targetRate}Hz 모노)"
            }
        }
        logMsg?.let { LogBus.log("ExoPcm", it) }
    }

    /** 리샘플러 위상만 초기화(다음 버퍼부터 새로 시작). */
    fun resetPhase() {
        synchronized(lock) {
            resampler?.reset()
        }
    }
}
