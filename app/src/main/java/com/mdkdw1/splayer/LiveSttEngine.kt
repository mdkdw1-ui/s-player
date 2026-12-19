package com.mdkdw1.splayer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * 실시간 시스템 오디오(AudioPlaybackCapture) 전용 VAD + 슬라이딩 청크 STT/번역 엔진.
 *
 * 기존 AudioCaptureService 의 AGC 증폭된 FloatArray(48kHz)를 받아:
 * 1) 실시간 RMS 기반 VAD 로 말 시작/끝(무음 450ms) 감지
 * 2) 문장 단위(최소 0.9초 ~ 최대 5.5초)로 16kHz PCM WAV 인코딩
 * 3) Groq whisper-large-v3 로 초저지연 STT
 * 4) TexTraTranslator -> GoogleTranslator 자동 폴백 번역
 * 5) 인앱 SubtitleCue + FloatingSubtitleService 동시 전송
 */
class LiveSttEngine(
    private val sourceLangCode: () -> String,
    private val targetLangCode: () -> String,
    private val onResult: (original: String, translated: String, isFinal: Boolean) -> Unit
) {
    companion object {
        private const val TAG = "LiveSttEngine"
        private const val GROQ_ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
        private const val MODEL = "whisper-large-v3"

        // VAD 파라미터
        private const val SPEECH_RMS_THRESHOLD = 0.015f
        private const val SILENCE_FLUSH_MS = 450L
        private const val MIN_CHUNK_MS = 900L
        private const val MAX_CHUNK_MS = 5500L
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val httpClient: OkHttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private data class Utterance(val samples: FloatArray, val sampleRate: Int)

    private val queue = Channel<Utterance>(capacity = 8)
    private val droppedCount = AtomicLong(0)

    private val bufferLock = Any()
    private val sampleBuffer = ArrayList<Float>(48000 * 6)
    private var currentSampleRate = 48000
    private var speechDetectedInChunk = false
    private var silenceAccumMs = 0L
    private var chunkAccumMs = 0L

    init {
        scope.launch {
            for (item in queue) {
                processUtterance(item)
            }
        }
    }

    fun pushSamples(samples: FloatArray, sampleRate: Int) {
        if (samples.isEmpty()) return

        val rms = computeRms(samples)
        val durationMs = (samples.size * 1000L) / sampleRate.coerceAtLeast(1)

        var toFlush: Utterance? = null
        synchronized(bufferLock) {
            currentSampleRate = sampleRate

            if (rms >= SPEECH_RMS_THRESHOLD) {
                speechDetectedInChunk = true
                silenceAccumMs = 0L
            } else {
                silenceAccumMs += durationMs
            }

            if (speechDetectedInChunk) {
                for (s in samples) sampleBuffer.add(s)
                chunkAccumMs += durationMs
            }

            val hitSilenceEnd = speechDetectedInChunk &&
                chunkAccumMs >= MIN_CHUNK_MS &&
                silenceAccumMs >= SILENCE_FLUSH_MS

            val hitMaxLength = speechDetectedInChunk && chunkAccumMs >= MAX_CHUNK_MS

            if (hitSilenceEnd || hitMaxLength) {
                toFlush = Utterance(sampleBuffer.toFloatArray(), currentSampleRate)
                sampleBuffer.clear()
                speechDetectedInChunk = false
                silenceAccumMs = 0L
                chunkAccumMs = 0L
            }
        }

        toFlush?.let {
            val res = queue.trySend(it)
            if (res.isFailure) {
                val n = droppedCount.incrementAndGet()
                if (n == 1L || n % 10L == 0L) LogBus.log(TAG, "큐 포화로 발화 ${n}개 건너뜀")
            }
        }
    }

    fun reset() {
        synchronized(bufferLock) {
            sampleBuffer.clear()
            speechDetectedInChunk = false
            silenceAccumMs = 0L
            chunkAccumMs = 0L
        }
    }

    fun close() {
        reset()
        queue.close()
        scope.cancel()
    }

    private suspend fun processUtterance(utterance: Utterance) {
        val apiKey = BuildConfig.GROQ_API_KEY
        if (apiKey.isBlank()) {
            LogBus.log(TAG, "GROQ_API_KEY 미설정")
            return
        }

        val wavBytes = try {
            WavEncoder.encode(utterance.samples, utterance.sampleRate, 16000)
        } catch (e: Exception) {
            LogBus.log(TAG, "WAV 인코딩 실패: ${e.message}")
            return
        }

        val srcLang = sourceLangCode()
        val tgtLang = targetLangCode()

        // 1) Groq STT 호출
        val transcript = callGroqWhisper(wavBytes, srcLang, apiKey) ?: return
        val cleaned = transcript.trim()
        if (isHallucination(cleaned)) return

        // 원문 즉시 표시 (isFinal = false)
        onResult(cleaned, "", false)
        if (FloatingSubtitleService.isRunning) {
            FloatingSubtitleService.updateCue(cleaned, "", isFinal = false)
        }

        // 2) 번역 (TexTra 우선 -> Google 폴백)
        val translated = if (srcLang != "auto" && srcLang == tgtLang) {
            cleaned
        } else {
            Translator.translate(cleaned, tgtLang, srcLang).ifBlank { cleaned }
        }

        // 3) 인앱 & 플로팅 자막 최종 갱신
        onResult(cleaned, translated, true)
        if (FloatingSubtitleService.isRunning) {
            FloatingSubtitleService.updateCue(cleaned, translated, isFinal = true)
        }
    }

    private fun callGroqWhisper(wavBytes: ByteArray, language: String, apiKey: String): String? {
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "live.wav",
                wavBytes.toRequestBody("audio/wav".toMediaType())
            )
            .addFormDataPart("model", MODEL)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("temperature", "0")

        if (language != "auto") {
            bodyBuilder.addFormDataPart("language", language)
        }

        val req = Request.Builder()
            .url(GROQ_ENDPOINT)
            .header("Authorization", "Bearer $apiKey")
            .post(bodyBuilder.build())
            .build()

        // 일시적 네트워크 오류는 한 번 재시도
        for (attempt in 0..1) {
            try {
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string() ?: ""
                    if (!resp.isSuccessful) {
                        LogBus.log(TAG, "Groq HTTP ${resp.code}: ${body.take(120)}")
                        if (resp.code in 500..599 && attempt == 0) return@use
                        return null
                    }
                    return JSONObject(body).optString("text", "")
                }
            } catch (e: Exception) {
                LogBus.log(TAG, "Groq 예외: ${e.message}")
                if (attempt == 1) return null
            }
        }
        return null
    }

    private fun isHallucination(text: String): Boolean {
        if (text.length < 2) return true
        val patterns = listOf(
            "ご視聴ありがとうございました",
            "視聴ありがとうございました",
            "Thank you for watching",
            "Thanks for watching",
            "구독과 좋아요",
            "시청해주셔서 감사합니다",
            "MBC 뉴스",
            "Subtitles by"
        )
        if (patterns.any { text.contains(it, ignoreCase = true) }) return true
        return text.matches(Regex("^[.。,、♪\\s]+$"))
    }

    private fun computeRms(arr: FloatArray): Float {
        if (arr.isEmpty()) return 0f
        var sum = 0.0
        for (v in arr) sum += v * v
        return sqrt(sum / arr.size).toFloat()
    }
}
