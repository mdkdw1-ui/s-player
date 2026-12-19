package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.PcmSubtitleChunker
import com.mdkdw1.splayer.audio.PcmSubtitlePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Groq(또는 주입된 가짜) STT 호출 결과 — 재시도 여부를 구분한다. */
sealed class PcmSttResult {
    data class Success(val text: String, val language: String? = null) : PcmSttResult()
    data class Retryable(val code: Int, val retryAfterSec: Long? = null, val message: String = "") : PcmSttResult()
    data class Fatal(val code: Int, val message: String = "") : PcmSttResult()
    data class NetworkError(val message: String = "") : PcmSttResult()
}

/**
 * v0.8.9: ExoPlayer `TeeAudioProcessor` 가 실시간으로 넘겨준 16kHz 모노 PCM 을
 * [PcmSubtitleChunker] 로 문장 단위 청킹 → Groq STT → 번역 → 자막 콜백으로 흘린다.
 *
 * 안정성:
 * - Groq 가 429/5xx/네트워크 오류로 실패하면 [LiveSttPolicy] 백오프로 재시도하고,
 *   그래도 실패하면 로컬 Whisper 폴백([localFallback])을 시도한 뒤 다음 청크로 계속 이어진다.
 * - 워커 루프는 예외가 나도 절대 죽지 않는다.
 * - 대기 큐는 상한(3)을 두고 오래된 청크부터 버려 1.0x~4.0x 배속에서도 지연이 쌓이지 않는다.
 * - 오버랩으로 겹친 텍스트는 [OverlapTextDedup] 로 제거한다.
 *
 * [groqTranscribe], [delayFn], [localFallback] 을 주입하면 JVM 단위 테스트가 가능하다.
 */
class ExoPcmSubtitleEngine(
    private val sourceLangCode: () -> String,
    private val targetLangCode: () -> String = { "ko" },
    private val onStatus: (stage: String, message: String) -> Unit = { _, _ -> },
    private val onResult: (original: String, translated: String, isFinal: Boolean) -> Unit = { _, _, _ -> },
    private val onSegment: (SubtitlePipeline.Segment) -> Unit = {},
    private val onLanguageDetected: (String) -> Unit = {},
    private val localFallback: (suspend (wavBytes: ByteArray, language: String) -> String?)? = null,
    private val positionProvider: () -> Long = { 0L },
    private val apiKeyProvider: () -> String = { BuildConfig.GROQ_API_KEY },
    private val groqTranscribe: (suspend (wavBytes: ByteArray, language: String, apiKey: String) -> PcmSttResult)? = null,
    private val translateFn: suspend (text: String, target: String, source: String) -> String = { text, target, source ->
        Translator.translate(text, target, source)
    },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val clock: () -> Long = System::currentTimeMillis
) {

    companion object {
        private const val TAG = "ExoPcmStt"
        private const val ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
        private const val MODEL = "whisper-large-v3"
    }

    private class WorkChunk(
        val samples: FloatArray,
        val durationMs: Long,
        val generation: Int
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val queue = BoundedUtteranceQueue<WorkChunk>(PcmSubtitlePolicy.QUEUE_CAPACITY, clock)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val chunkLock = Any()
    private val chunker = PcmSubtitleChunker()

    @Volatile
    private var active = false

    @Volatile
    private var closed = false

    @Volatile
    private var generation = 0

    @Volatile
    private var lastOriginalText = ""

    @Volatile
    private var cueVisible = false

    @Volatile
    private var lastCueAtMs = 0L

    @Volatile
    var lastError: String = ""
        private set

    val isActive: Boolean
        get() = active

    val pendingChunks: Int
        get() = queue.size

    private val httpClient: OkHttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    init {
        scope.launch { runLoop() }
    }

    /**
     * PCM 수집/STT on/off. 꺼지면(일시정지·해제·자막 OFF) 청커와 대기 큐를 비우고
     * 진행 중이던 청크의 결과도 적용하지 않는다(세대 번호 증가).
     */
    fun setActive(on: Boolean) {
        synchronized(chunkLock) {
            if (active == on) return
            active = on
            generation++
            chunker.reset()
            queue.clear()
            lastOriginalText = ""
            if (on) {
                lastError = ""
            }
        }
        if (on) {
            safeStatus("listening", "듣는 중...")
        } else {
            safeStatus("idle", "")
        }
        try {
            wake.trySend(Unit)
        } catch (_: Throwable) {
        }
    }

    /** 16kHz 모노 PCM 샘플을 넣는다(ExoPlayer 오디오 스레드에서 호출, 가볍게 유지). */
    fun pushSamples(samples: FloatArray, length: Int = samples.size) {
        if (!active || closed) return
        try {
            val gen = generation
            val chunks = synchronized(chunkLock) {
                if (!active || gen != generation) return
                chunker.feed(samples, length)
            }
            if (chunks.isEmpty()) return
            for (c in chunks) {
                queue.offer(WorkChunk(c.samples, c.durationMs, gen))
            }
            try {
                wake.trySend(Unit)
            } catch (_: Throwable) {
            }
        } catch (e: Throwable) {
            LogBus.log(TAG, "pushSamples 예외(무시하고 계속): ${e.message}")
        }
    }

    fun close() {
        closed = true
        synchronized(chunkLock) {
            active = false
            generation++
            chunker.reset()
            queue.clear()
        }
        try {
            wake.close()
        } catch (_: Throwable) {
        }
        scope.cancel()
    }

    private fun isStillActive(gen: Int): Boolean = active && !closed && gen == generation

    private suspend fun runLoop() {
        while (!closed) {
            val item = queue.takeNext(PcmSubtitlePolicy.MAX_QUEUE_AGE_MS)
            if (item == null) {
                maybeHideStaleCue()
                withTimeoutOrNull(PcmSubtitlePolicy.IDLE_POLL_MS) {
                    try {
                        wake.receive()
                    } catch (_: Exception) {
                    }
                }
                continue
            }
            try {
                processChunk(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogBus.log(TAG, "청크 처리 예외(루프 계속): ${e.message}")
                status(item.generation, "error", "처리 오류 · 계속")
            }
        }
    }

    private fun maybeHideStaleCue() {
        if (!active || !cueVisible) return
        if (queue.size > 0) return
        if (clock() - lastCueAtMs < PcmSubtitlePolicy.HIDE_AFTER_IDLE_MS) return
        cueVisible = false
        lastOriginalText = ""
        try {
            onResult("", "", true)
        } catch (_: Throwable) {
        }
    }

    private suspend fun processChunk(item: WorkChunk) {
        val gen = item.generation
        if (!isStillActive(gen)) return

        val srcLang = sourceLangCode()
        val tgtLang = targetLangCode().ifBlank { "ko" }
        val wavBytes = try {
            WavEncoder.encode(item.samples, PcmSubtitlePolicy.SAMPLE_RATE, PcmSubtitlePolicy.SAMPLE_RATE)
        } catch (e: Exception) {
            LogBus.log(TAG, "WAV 인코딩 실패: ${e.message}")
            return
        }

        status(gen, "transcribing", "인식 중...")
        val stt = transcribeWithRetry(wavBytes, srcLang, gen)
        if (!isStillActive(gen)) return

        var original = (stt as? PcmSttResult.Success)?.text?.trim().orEmpty()
        var detectedLang = (stt as? PcmSttResult.Success)?.language
        var usedLocalFallback = false

        if (original.length < 2 || isHallucination(original)) {
            // Groq 실패(또는 무의미한 결과) → 로컬 Whisper 모델이 설치돼 있으면 오프라인 폴백
            if (original.isEmpty() && localFallback != null) {
                status(gen, "transcribing", "로컬 Whisper 인식 중...")
                val local = try {
                    localFallback.invoke(wavBytes, srcLang)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    LogBus.log(TAG, "로컬 폴백 예외: ${e.message}")
                    null
                }?.trim().orEmpty()
                if (local.isNotEmpty()) {
                    original = local
                    detectedLang = null
                    usedLocalFallback = true
                }
            }
        }
        if (!isStillActive(gen)) return

        if (original.length < 2 || isHallucination(original)) {
            if (stt == null && original.isEmpty()) {
                // Groq 실패 & 로컬 폴백 없음 → 오류 상태를 남기고 다음 청크로 계속
                status(gen, "error", "음성 인식 실패 · 계속")
            } else {
                status(gen, "listening", "듣는 중...")
            }
            return
        }

        if (!usedLocalFallback) {
            detectedLang?.takeIf { it.isNotBlank() }?.let {
                try {
                    onLanguageDetected(it)
                } catch (_: Throwable) {
                }
            }
        }

        // 0.3초 오버랩으로 앞 청크 끝과 겹친 말머리 제거
        val deduped = OverlapTextDedup.removeOverlap(lastOriginalText, original)
        lastOriginalText = original
        if (deduped.isBlank()) {
            status(gen, "listening", "듣는 중...")
            return
        }

        // 원문 먼저 표시
        deliver(gen, deduped, "", isFinal = false)

        // 번역 (TexTra 우선 → Google 폴백, 실패 시 원문 유지)
        status(gen, "translating", "번역 중...")
        val actualSource = SubtitleTextUtils.resolveSourceLang(srcLang, detectedLang)
        val translated = if (actualSource != "auto" && actualSource == tgtLang) {
            deduped
        } else {
            try {
                translateFn(deduped, tgtLang, actualSource).ifBlank { deduped }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogBus.log(TAG, "번역 실패(원문 유지): ${e.message}")
                deduped
            }
        }
        if (!isStillActive(gen)) return

        deliver(gen, deduped, translated, isFinal = true)

        val pos = positionProvider().coerceAtLeast(0L)
        val endMs = pos + item.durationMs.coerceAtLeast(1000L)
        try {
            onSegment(SubtitlePipeline.Segment(pos, endMs, deduped, translated))
        } catch (_: Throwable) {
        }

        status(gen, "listening", "듣는 중...")
    }

    private fun deliver(gen: Int, original: String, translated: String, isFinal: Boolean) {
        if (!isStillActive(gen)) return
        cueVisible = original.isNotBlank() || translated.isNotBlank()
        lastCueAtMs = clock()
        try {
            onResult(original, translated, isFinal)
        } catch (_: Throwable) {
        }
    }

    /**
     * Groq STT 호출 + 재시도. 429/408/5xx/네트워크 오류는 [LiveSttPolicy] 백오프로 재시도하고,
     * 400/401/403 등 재시도 무의미한 오류는 즉시 포기한다. 성공 시 결과, 최종 실패 시 null.
     */
    private suspend fun transcribeWithRetry(wavBytes: ByteArray, language: String, gen: Int): PcmSttResult? {
        val apiKey = apiKeyProvider()
        if (apiKey.isBlank()) {
            lastError = "GROQ_API_KEY 미설정"
            LogBus.log(TAG, "GROQ_API_KEY 미설정")
            return null
        }
        for (attempt in 0 until LiveSttPolicy.MAX_GROQ_ATTEMPTS) {
            if (!isStillActive(gen)) return null
            val result = try {
                if (groqTranscribe != null) {
                    groqTranscribe.invoke(wavBytes, language, apiKey)
                } else {
                    transcribeOverHttp(wavBytes, language, apiKey)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PcmSttResult.NetworkError(e.message ?: e.javaClass.simpleName)
            }

            when (result) {
                is PcmSttResult.Success -> return result
                is PcmSttResult.Fatal -> {
                    lastError = "HTTP ${result.code}"
                    LogBus.log(TAG, "Groq 재시도 불가(HTTP ${result.code}): ${result.message.take(120)}")
                    return null
                }
                is PcmSttResult.Retryable -> {
                    lastError = "HTTP ${result.code}"
                    LogBus.log(
                        TAG,
                        "Groq 일시 오류 HTTP ${result.code} (시도 ${attempt + 1}/${LiveSttPolicy.MAX_GROQ_ATTEMPTS})"
                    )
                    if (attempt < LiveSttPolicy.MAX_GROQ_ATTEMPTS - 1) {
                        val waitMs = LiveSttPolicy.retryDelayMs(attempt, result.retryAfterSec)
                        status(gen, "transcribing", "재시도 ${attempt + 1}...")
                        delayFn(waitMs)
                    }
                }
                is PcmSttResult.NetworkError -> {
                    lastError = result.message.ifBlank { "네트워크 오류" }
                    LogBus.log(
                        TAG,
                        "Groq 네트워크 오류 (시도 ${attempt + 1}/${LiveSttPolicy.MAX_GROQ_ATTEMPTS}): ${result.message.take(120)}"
                    )
                    if (attempt < LiveSttPolicy.MAX_GROQ_ATTEMPTS - 1) {
                        val waitMs = LiveSttPolicy.retryDelayMs(attempt, null)
                        status(gen, "transcribing", "재시도 ${attempt + 1}...")
                        delayFn(waitMs)
                    }
                }
            }
        }
        return null
    }

    private fun transcribeOverHttp(wavBytes: ByteArray, language: String, apiKey: String): PcmSttResult {
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "live_pcm.wav",
                wavBytes.toRequestBody("audio/wav".toMediaType())
            )
            .addFormDataPart("model", MODEL)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")
        if (language != "auto") bodyBuilder.addFormDataPart("language", language)

        val req = Request.Builder()
            .url(ENDPOINT)
            .header("Authorization", "Bearer $apiKey")
            .post(bodyBuilder.build())
            .build()

        return try {
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    val retryAfter = LiveSttPolicy.parseRetryAfterSeconds(resp.header("Retry-After"))
                    if (LiveSttPolicy.isRetryableHttp(resp.code)) {
                        PcmSttResult.Retryable(resp.code, retryAfter, body.take(160))
                    } else {
                        PcmSttResult.Fatal(resp.code, body.take(160))
                    }
                } else {
                    val json = JSONObject(body)
                    val text = json.optString("text", "")
                    val lang = if (json.has("language") && !json.isNull("language")) {
                        json.optString("language", "").takeIf { it.isNotBlank() }
                    } else null
                    PcmSttResult.Success(text, lang)
                }
            }
        } catch (e: Exception) {
            PcmSttResult.NetworkError(e.message ?: e.javaClass.simpleName)
        }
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

    private fun status(gen: Int, stage: String, message: String) {
        if (!isStillActive(gen)) return
        safeStatus(stage, message)
    }

    private fun safeStatus(stage: String, message: String) {
        try {
            onStatus(stage, message)
        } catch (_: Throwable) {
        }
    }
}
