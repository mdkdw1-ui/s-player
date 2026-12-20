package com.mdkdw1.splayer

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.mdkdw1.splayer.audio.PcmSubtitlePolicy
import com.mdkdw1.splayer.audio.SpeechHint
import java.io.File

/**
 * v0.9.5: sherpa-onnx Silero VAD 를 [SpeechHint] 로 감싼 구현.
 *
 * 20ms(320샘플) 프레임을 512샘플 윈도우로 모아 `Vad.acceptWaveform` 에 넣고,
 * `isSpeechDetected()` 결과를 그 시점 프레임들의 발화 힌트로 돌려준다.
 * - 모델 파일이 없거나 sherpa-onnx 네이티브 로드/초기화가 실패하면 조용히 비활성화되고
 *   항상 null 을 반환한다 → 청커는 기본 적응형 에너지/ZCR 판정으로 계속 동작한다.
 * - 모든 네이티브 호출은 try/catch(Throwable) 로 감싸 앱을 절대 죽이지 않는다.
 */
class SileroVadHint(
    private val modelPath: String,
    private val threshold: Float = PcmSubtitlePolicy.SILERO_VAD_THRESHOLD,
    private val minSilenceSec: Float = PcmSubtitlePolicy.SILERO_MIN_SILENCE_SEC,
    private val minSpeechSec: Float = PcmSubtitlePolicy.SILERO_MIN_SPEECH_SEC,
    private val windowSize: Int = PcmSubtitlePolicy.SILERO_WINDOW_SIZE
) : SpeechHint {

    private val lock = Any()
    private var vad: Vad? = null
    private var disabled = false
    private var closed = false
    private var errorLogged = false
    private val window = FloatArray(windowSize.coerceAtLeast(1))
    private var windowPos = 0
    private var lastSpeech: Boolean? = null

    private fun ensureVad(): Vad? {
        vad?.let { return it }
        if (disabled) return null
        return try {
            val modelFile = File(modelPath)
            if (!modelFile.exists() || !modelFile.isFile) {
                disabled = true
                return null
            }
            val config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = modelPath,
                    threshold = threshold,
                    minSilenceDuration = minSilenceSec,
                    minSpeechDuration = minSpeechSec,
                    windowSize = windowSize,
                    maxSpeechDuration = PcmSubtitlePolicy.SILERO_MAX_SPEECH_SEC
                ),
                sampleRate = PcmSubtitlePolicy.SAMPLE_RATE,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
            val created = Vad(assetManager = null, config = config)
            vad = created
            LogBus.log(TAG, "Silero VAD 로드 완료 (threshold=$threshold, minSilence=${minSilenceSec}s)")
            created
        } catch (t: Throwable) {
            disabled = true
            logErrorOnce("Silero VAD 초기화 실패: ${t.message ?: t.javaClass.simpleName}")
            null
        }
    }

    override fun onFrame(frame: FloatArray, length: Int, sampleRate: Int): Boolean? {
        if (disabled || closed) return null
        if (sampleRate != PcmSubtitlePolicy.SAMPLE_RATE) return null
        val n = length.coerceIn(0, frame.size)
        if (n <= 0) return lastSpeech
        synchronized(lock) {
            if (disabled) return null
            val v = ensureVad() ?: return null
            return try {
                var off = 0
                while (off < n) {
                    val take = minOf(windowSize - windowPos, n - off)
                    if (take <= 0) break
                    System.arraycopy(frame, off, window, windowPos, take)
                    windowPos += take
                    off += take
                    if (windowPos >= windowSize) {
                        v.acceptWaveform(window)
                        lastSpeech = v.isSpeechDetected()
                        // 내부 발화 세그먼트 큐는 비워 메모리가 쌓이지 않게 한다(청킹은 청커가 담당).
                        try {
                            while (!v.empty()) v.pop()
                        } catch (_: Throwable) {
                        }
                        windowPos = 0
                    }
                }
                lastSpeech
            } catch (t: Throwable) {
                disabled = true
                logErrorOnce("Silero VAD 처리 실패 → 기본 VAD 로 폴백: ${t.message ?: t.javaClass.simpleName}")
                null
            }
        }
    }

    override fun reset() {
        synchronized(lock) {
            windowPos = 0
            lastSpeech = null
            try {
                vad?.reset()
            } catch (_: Throwable) {
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            try {
                vad?.release()
            } catch (_: Throwable) {
            }
            vad = null
            windowPos = 0
            lastSpeech = null
        }
    }

    private fun logErrorOnce(msg: String) {
        if (!errorLogged) {
            errorLogged = true
            LogBus.log(TAG, msg)
        }
    }

    companion object {
        private const val TAG = "SileroVad"

        /** VAD 모델이 설치돼 있고 초기화 가능하면 힌트를 만든다. 실패 시 null(기본 VAD 사용). */
        fun createIfAvailable(context: Context): SpeechHint? {
            return try {
                val f = SenseVoiceModelManager.vadFile(context)
                if (!f.exists() || !SenseVoiceModelSpec.isVadFileValid(f.length())) return null
                SileroVadHint(f.absolutePath)
            } catch (t: Throwable) {
                LogBus.log(TAG, "Silero VAD 생성 실패(무시): ${t.message ?: t.javaClass.simpleName}")
                null
            }
        }
    }
}
