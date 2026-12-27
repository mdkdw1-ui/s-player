package com.mdkdw1.splayer

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.mdkdw1.splayer.audio.PcmSubtitlePolicy

/**
 * v0.9.5: sherpa-onnx SenseVoice 오프라인 인식기 싱글턴 래퍼.
 *
 * - 모델 파일(`filesDir/sensevoice/model.int8.onnx` + `tokens.txt`)이 있을 때만 로드한다.
 * - 로드는 첫 인식 때 지연 수행하고, 이후 같은 인식기 인스턴스를 재사용한다(모델 로딩 ~1초 회피).
 * - 네이티브 로드 실패(UnsatisfiedLinkError 포함)·모델 오류는 전부 [PcmSttResult.Fatal] 로 돌려주고 앱을 죽이지 않는다.
 * - 호출은 [lock] 으로 직렬화한다(ExoPlayer PCM 경로와 외부 캡처 경로가 동시에 호출해도 안전).
 */
object SenseVoiceRuntime {

    private const val TAG = "SenseVoice"

    private val lock = Any()
    private var recognizer: OfflineRecognizer? = null
    private var loadedModelPath: String? = null
    private var lastInitError: String = ""

    /** sherpa-onnx 클래스(네이티브 JNI 포함)를 쓸 수 있는 빌드인지(런타임 확인용). */
    fun libraryAvailable(): Boolean = try {
        Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer")
        true
    } catch (_: Throwable) {
        false
    }

    fun isRecognizerLoaded(): Boolean = synchronized(lock) { recognizer != null }

    /**
     * 16kHz 모노 FloatArray 를 SenseVoice 로 인식한다(블로킹 — IO 스레드에서 호출할 것).
     * [language] 는 "auto"/"ko"/"en"/"ja"/"zh" 이지만 SenseVoice 는 자동 감지("") 로 동작하고
     * 감지 언어를 결과의 [PcmSttResult.Success.language] 로 돌려준다.
     */
    @Suppress("UNUSED_PARAMETER")
    fun transcribe(context: Context, samples16k: FloatArray, language: String = "auto"): PcmSttResult {
        if (samples16k.isEmpty()) return PcmSttResult.Success("", null)
        if (!SenseVoiceModelManager.state(context).modelReady) {
            return PcmSttResult.Fatal(0, "SenseVoice 모델 미설치")
        }
        return try {
            synchronized(lock) {
                val r = ensureRecognizer(context)
                    ?: return PcmSttResult.Fatal(0, lastInitError.ifBlank { "SenseVoice 초기화 실패" })
                val stream = r.createStream()
                try {
                    stream.acceptWaveform(samples16k, PcmSubtitlePolicy.SAMPLE_RATE)
                    r.decode(stream)
                    val res = r.getResult(stream)
                    val text = SenseVoiceTextUtils.sanitize(res.text)
                    val lang = SenseVoiceTextUtils.languageCode(res.lang)
                    PcmSttResult.Success(text, lang)
                } finally {
                    try {
                        stream.release()
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (e: Throwable) {
            LogBus.log(TAG, "SenseVoice 인식 예외: ${e.message ?: e.javaClass.simpleName}")
            PcmSttResult.Fatal(500, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun ensureRecognizer(context: Context): OfflineRecognizer? {
        val modelFile = SenseVoiceModelManager.modelFile(context)
        val tokensFile = SenseVoiceModelManager.tokensFile(context)
        if (!modelFile.exists() || !tokensFile.exists()) {
            lastInitError = "모델 파일 없음"
            return null
        }
        val path = modelFile.absolutePath
        recognizer?.let {
            if (loadedModelPath == path) return it
            releaseLocked()
        }
        return try {
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = PcmSubtitlePolicy.SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = path,
                        language = "",
                        useInverseTextNormalization = true
                    ),
                    tokens = tokensFile.absolutePath,
                    numThreads = threads,
                    debug = false,
                    provider = "cpu",
                    modelType = "sense_voice"
                ),
                decodingMethod = "greedy_search"
            )
            val created = OfflineRecognizer(assetManager = null, config = config)
            recognizer = created
            loadedModelPath = path
            lastInitError = ""
            LogBus.log(
                TAG,
                "SenseVoice 인식기 로드 완료 (threads=$threads, model=${modelFile.length() / 1024 / 1024}MB)"
            )
            created
        } catch (e: Throwable) {
            lastInitError = e.message ?: e.javaClass.simpleName
            LogBus.log(TAG, "SenseVoice 로드 실패: $lastInitError")
            null
        }
    }

    /** 모델 파일 삭제 전·앱 종료 시 네이티브 인식기/메모리 해제. */
    fun release() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        try {
            recognizer?.release()
        } catch (_: Throwable) {
        }
        recognizer = null
        loadedModelPath = null
    }
}
