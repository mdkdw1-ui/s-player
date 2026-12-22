package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.PcmSubtitleChunker
import com.mdkdw1.splayer.audio.PcmSubtitlePolicy
import com.mdkdw1.splayer.audio.SpeechHint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
import java.util.concurrent.atomic.AtomicLong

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
 * v0.9.4 실시간 지연 개선:
 * - 기본 STT 모델을 `whisper-large-v3-turbo` 로 바꿔 왕복 지연을 줄인다.
 * - STT(워커 루프)와 번역을 분리했다. 원문은 즉시 화면에 띄우고, 번역은 별도 번역 루프(큐)로
 *   넘겨 워커가 번역 완료를 기다리지 않고 곧바로 다음 청크 STT 를 처리한다.
 * - 각 자막에 단조 증가 sequence 를 붙이고, 번역 결과가 돌아왔을 때 generation 과
 *   최신 sequence 를 확인해 이전 청크의 늦은 번역이 최신 자막을 덮어쓰지 않게 한다.
 *
 * 안정성:
 * - Groq 가 429/5xx/네트워크 오류로 실패하면 [LiveSttPolicy] 백오프로 재시도하고,
 *   그래도 실패하면 로컬 Whisper 폴백([localFallback])을 시도한 뒤 다음 청크로 계속 이어진다.
 * - 워커 루프는 예외가 나도 절대 죽지 않는다.
 * - 대기 큐는 상한(2)을 두고 오래된 청크부터 버려 1.0x~4.0x 배속에서도 지연이 쌓이지 않는다.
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
    private val clock: () -> Long = System::currentTimeMillis,
    // ===== v0.9.5: SenseVoice 오프라인 STT + Silero VAD =====
    /** SenseVoice 모델(+VAD)이 설치돼 사용 가능한지. */
    private val senseVoiceInstalled: () -> Boolean = { false },
    /** 오프라인 인식기 호출(16kHz 모노 샘플 → 결과). null 이면 오프라인 비활성. */
    private val senseVoiceTranscribe: (suspend (samples16k: FloatArray, language: String) -> PcmSttResult)? = null,
    /** AUTO(Groq 우선·자동 폴백) / OFFLINE(SenseVoice 우선). */
    private val sttModeProvider: () -> SttEngineMode = { SttEngineMode.AUTO },
    /** Silero VAD 등 외부 프레임 힌트 공급자(없으면 기본 적응형 VAD). */
    private val vadHintFactory: (() -> SpeechHint?)? = null,
    /** v0.9.6: 문맥 이어 번역(미완결 문장 + 다음 발화를 합쳐 재번역) ON/OFF 공급자. */
    private val sentenceContextEnabled: () -> Boolean = { true },
    /** v0.9.7: 번역 한 건의 최대 대기(ms). 넘으면 원문을 유지하고 다음 자막으로 넘어간다. */
    private val translationTimeoutMs: Long = PcmSubtitlePolicy.TRANSLATION_TIMEOUT_MS,
    /** v0.9.9: 하이브리드 2단계 번역 러너(null 이면 기존 translateFn 경로 — 기존 테스트/하위 호환). */
    private val hybridRunner: HybridTranslationRunner? = null,
    /** v0.9.9: 번역 방식(하이브리드/온라인/로컬). */
    private val translationModeProvider: () -> TranslationMode = { TranslationMode.HYBRID }
) {

    companion object {
        private const val TAG = "ExoPcmStt"
        private const val ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"

        /** v0.9.4: 실시간 스트리밍용 경량 모델 — large-v3 대비 왕복 지연이 크게 짧다. */
        internal const val MODEL = "whisper-large-v3-turbo"

        /** 번역 대기 큐 용량(넘치면 가장 오래된 번역 작업을 버린다). */
        private const val TRANSLATION_QUEUE_CAPACITY = 2

        // v0.9.7: 실시간 STT 호출 상한 — 기본 OkHttp 타임아웃(읽기 30초)은 실시간 자막에서
        // 너무 길어, 응답이 없으면 빨리 포기하고 다음 청크로 넘어간다.
        private const val STT_CONNECT_TIMEOUT_SEC = 5L
        private const val STT_WRITE_TIMEOUT_SEC = 5L
        private const val STT_READ_TIMEOUT_SEC = 6L
        private const val STT_CALL_TIMEOUT_SEC = 7L
    }

    private class WorkChunk(
        val samples: FloatArray,
        val durationMs: Long,
        val generation: Int,
        /** 청크가 완성된 순간의 재생 위치(ms) — 자막 타임라인 시작점 보정에 쓴다. */
        val capturePositionMs: Long = 0L
    )

    /** 비동기 번역 루프로 넘기는 작업 단위. */
    private class TranslationJob(
        val generation: Int,
        val seq: Long,
        val original: String,
        val actualSource: String,
        val targetLang: String,
        val positionMs: Long,
        val durationMs: Long,
        /** v0.9.6: 발화가 도착(인식 완료)한 시각 — 문맥 이어 번역 시간 창 판단용. */
        val arrivedAtMs: Long = 0L
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val queue = BoundedUtteranceQueue<WorkChunk>(PcmSubtitlePolicy.QUEUE_CAPACITY, clock)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val translationQueue =
        BoundedUtteranceQueue<TranslationJob>(TRANSLATION_QUEUE_CAPACITY, clock)
    private val translationWake = Channel<Unit>(Channel.CONFLATED)
    private val chunkLock = Any()
    private val speechHint: SpeechHint? = try {
        vadHintFactory?.invoke()
    } catch (_: Throwable) {
        null
    }
    private val chunker = PcmSubtitleChunker(speechHint = speechHint)

    /** v0.9.6: 직전 미완결 문장을 기억해 다음 발화와 합쳐 번역 보정한다. */
    private val sentenceTracker = SentenceContextTracker()

    /** 자막 원문마다 부여하는 단조 증가 순서 번호 — 늦은 번역 결과를 가려내는 데 쓴다. */
    private val sequence = AtomicLong(0L)

    /** 화면에 표시된(또는 표시할 예정인) 최신 원문의 sequence. 0 이면 유효한 최신 자막 없음. */
    private val latestSeq = AtomicLong(0L)

    @Volatile
    private var sttBusy = false

    /** 마지막으로 최종(번역 포함) 자막이 화면에 반영된 sequence. */
    @Volatile
    private var finalDeliveredSeq = 0L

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
            .connectTimeout(STT_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(STT_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(STT_WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(STT_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }

    init {
        scope.launch { runLoop() }
        scope.launch { translationLoop() }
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
            translationQueue.clear()
            latestSeq.set(0L)
            finalDeliveredSeq = 0L
            lastOriginalText = ""
            sentenceTracker.clear()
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
            translationWake.trySend(Unit)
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
            if (!isStillActive(gen)) return
            val pos = try {
                positionProvider().coerceAtLeast(0L)
            } catch (_: Throwable) {
                0L
            }
            for (c in chunks) {
                queue.offer(WorkChunk(c.samples, c.durationMs, gen, pos))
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
            translationQueue.clear()
            latestSeq.set(0L)
            finalDeliveredSeq = 0L
            sentenceTracker.clear()
        }
        try {
            wake.close()
            translationWake.close()
        } catch (_: Throwable) {
        }
        try {
            synchronized(chunkLock) {
                speechHint?.close()
            }
        } catch (_: Throwable) {
        }
        scope.cancel()
    }

    private fun isStillActive(gen: Int): Boolean = active && !closed && gen == generation

    /**
     * v0.9.6: 시크(seek)/재시작 시 직전 대기 문맥과 버퍼를 비운다.
     * 세대(generation)를 올려 시크 전 오디오의 늦은 인식/번역 결과가 새 위치 자막을 덮지 않게 한다.
     */
    fun onSeek() {
        synchronized(chunkLock) {
            generation++
            chunker.reset()
            queue.clear()
            translationQueue.clear()
            latestSeq.set(0L)
            finalDeliveredSeq = 0L
            lastOriginalText = ""
            sentenceTracker.clear()
        }
        try {
            wake.trySend(Unit)
            translationWake.trySend(Unit)
        } catch (_: Throwable) {
        }
    }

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
        // 대기 중인 번역이 지워진 자막을 다시 띄우지 않도록 최신 sequence 를 무효화한다.
        latestSeq.set(0L)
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

        val offlineAvailable = try {
            senseVoiceInstalled() && senseVoiceTranscribe != null
        } catch (_: Throwable) {
            false
        }
        val offlineFn = if (offlineAvailable) senseVoiceTranscribe else null
        val mode = try {
            sttModeProvider()
        } catch (_: Throwable) {
            SttEngineMode.AUTO
        }
        val wavBytes: ByteArray by lazy {
            WavEncoder.encode(item.samples, PcmSubtitlePolicy.SAMPLE_RATE, PcmSubtitlePolicy.SAMPLE_RATE)
        }

        var seq = 0L
        sttBusy = true
        val chunkStartedAt = clock()
        try {
            var original = ""
            var detectedLang: String? = null
            var usedLocalFallback = false
            var usedOffline = false
            var sttFailed = false
            var engineLabel = "Groq"

            if (SttRoutingPolicy.shouldUseOfflineFirst(mode, offlineFn != null)) {
                // ① 사용자가 SenseVoice 오프라인 모드를 직접 고른 경우 — Groq 를 호출하지 않는다.
                engineLabel = "SenseVoice"
                status(gen, "transcribing", "SenseVoice 오프라인 인식 중...")
                val r = callOffline(offlineFn!!, item.samples, srcLang)
                if (!isStillActive(gen)) return
                val sttElapsed = clock() - chunkStartedAt
                when (r) {
                    is PcmSttResult.Success -> {
                        original = r.text.trim()
                        detectedLang = r.language
                        usedOffline = true
                        lastError = ""
                        LogBus.log(
                            TAG,
                            "청크 ${item.durationMs}ms | $engineLabel ${sttElapsed}ms | pos=${item.capturePositionMs}ms (오프라인 모드)"
                        )
                    }
                    else -> {
                        sttFailed = true
                        lastError = SttRoutingPolicy.describeFailure(r)
                        LogBus.log(TAG, "SenseVoice 실패(${lastError}) — 오프라인 모드라 Groq 로 넘기지 않음")
                    }
                }
            } else {
                if (SttRoutingPolicy.offlineModeWithoutModel(mode, offlineFn != null)) {
                    LogBus.log(TAG, "오프라인 모드이지만 SenseVoice 모델 미설치 → Groq 사용")
                }
                val wav = try {
                    wavBytes
                } catch (e: Exception) {
                    LogBus.log(TAG, "WAV 인코딩 실패: ${e.message}")
                    return
                }
                status(gen, "transcribing", "인식 중...")
                val groq = transcribeWithRetry(wav, srcLang, gen, abortForOffline = offlineFn != null)
                if (!isStillActive(gen)) return
                when (groq) {
                    is PcmSttResult.Success -> {
                        original = groq.text.trim()
                        detectedLang = groq.language
                        val sttElapsed = clock() - chunkStartedAt
                        LogBus.log(
                            TAG,
                            "청크 ${item.durationMs}ms | Groq ${sttElapsed}ms | pos=${item.capturePositionMs}ms"
                        )
                    }
                    else -> {
                        sttFailed = true
                        // ② Groq 한도 초과(429)·네트워크 오프라인 실패 등 → SenseVoice 모델이 있으면 자동 폴백
                        if (SttRoutingPolicy.shouldFallbackToOffline(mode, offlineFn != null, groq)) {
                            engineLabel = "SenseVoice"
                            LogBus.log(
                                TAG,
                                "Groq ${SttRoutingPolicy.describeFailure(groq)} → SenseVoice 오프라인 자동 전환"
                            )
                            status(gen, "transcribing", "SenseVoice 자동 전환...")
                            val r = callOffline(offlineFn!!, item.samples, srcLang)
                            if (!isStillActive(gen)) return
                            val sttElapsed = clock() - chunkStartedAt
                            when (r) {
                                is PcmSttResult.Success -> {
                                    original = r.text.trim()
                                    detectedLang = r.language
                                    usedOffline = true
                                    sttFailed = false
                                    lastError = ""
                                    LogBus.log(
                                        TAG,
                                        "청크 ${item.durationMs}ms | $engineLabel(자동 전환) ${sttElapsed}ms | pos=${item.capturePositionMs}ms"
                                    )
                                }
                                else -> {
                                    LogBus.log(TAG, "SenseVoice 자동 전환 실패: ${SttRoutingPolicy.describeFailure(r)}")
                                }
                            }
                        }
                    }
                }
            }
            if (!isStillActive(gen)) return

            if (original.length < 2 || isHallucination(original)) {
                // Groq 실패(또는 무의미한 결과) → 로컬 Whisper 모델이 설치돼 있으면 오프라인 폴백
                if (original.isEmpty() && !usedOffline && localFallback != null) {
                    status(gen, "transcribing", "로컬 Whisper 인식 중...")
                    val wav = try {
                        wavBytes
                    } catch (e: Exception) {
                        LogBus.log(TAG, "WAV 인코딩 실패: ${e.message}")
                        null
                    }
                    val localRaw: String? = if (wav == null) {
                        null
                    } else {
                        try {
                            localFallback.invoke(wav, srcLang)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            LogBus.log(TAG, "로컬 폴백 예외: ${e.message}")
                            null
                        }
                    }
                    val local = localRaw?.trim().orEmpty()
                    if (local.isNotEmpty()) {
                        original = local
                        detectedLang = null
                        usedLocalFallback = true
                        engineLabel = "로컬 Whisper"
                    }
                }
            }
            if (!isStillActive(gen)) return

            if (original.length < 2 || isHallucination(original)) {
                if (sttFailed && original.isEmpty()) {
                    // STT 실패 & 폴백 없음 → 오류 상태를 남기고 다음 청크로 계속
                    status(gen, "error", "음성 인식 실패 · 계속")
                } else {
                    val reason = when {
                        original.isEmpty() -> "빈 인식 결과"
                        original.length < 2 -> "1글자('${original}')"
                        else -> "환각 필터('${original.take(20)}')"
                    }
                    LogBus.log(TAG, "청크 건너뜀($reason) pos=${item.capturePositionMs}ms")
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

            // 0.25초 오버랩으로 앞 청크 끝과 겹친 말머리 제거
            val deduped = OverlapTextDedup.removeOverlap(lastOriginalText, original)
            lastOriginalText = original
            if (deduped.isBlank()) {
                LogBus.log(TAG, "청크 건너뜀(오버랩 중복) pos=${item.capturePositionMs}ms")
                status(gen, "listening", "듣는 중...")
                return
            }

            // 새 원문에 단조 증가 sequence 를 부여하고 최신으로 기록한다.
            seq = sequence.incrementAndGet()
            latestSeq.set(seq)

            // 원문 먼저 표시 (번역을 기다리지 않는다)
            if (hybridRunner == null) {
                deliver(gen, deduped, "", isFinal = false)
            }

            // 번역(TexTra 우선 → Google 폴백)은 별도 번역 루프로 넘기고
            // 워커는 곧바로 다음 청크 STT 를 처리한다.
            status(gen, "translating", "번역 중...")
            val actualSource = SubtitleTextUtils.resolveSourceLang(srcLang, detectedLang)
            // v0.9.5: 자막 타임라인은 청크가 끝난 시점의 재생 위치에서 청크 길이를 빼 시작점을 추정한다.
            val chunkStartMs = (item.capturePositionMs - item.durationMs).coerceAtLeast(0L)
            val arrivedAtMs = clock()
            val dropped = translationQueue.offer(
                TranslationJob(gen, seq, deduped, actualSource, tgtLang, chunkStartMs, item.durationMs, arrivedAtMs)
            )
            if (dropped > 0) {
                LogBus.log(TAG, "번역 큐 포화 — 오래된 번역 ${dropped}건 생략")
            }
            try {
                translationWake.trySend(Unit)
            } catch (_: Throwable) {
            }
        } finally {
            sttBusy = false
            // 번역이 STT 처리 도중에 이미 끝났다면 여기서 상태를 되돌린다.
            if (seq != 0L && isStillActive(gen) && latestSeq.get() == seq && finalDeliveredSeq == seq) {
                status(gen, "listening", "듣는 중...")
            }
        }
    }

    /** v0.9.5: 주입된 SenseVoice 오프라인 인식기 호출(예외는 실패 결과로 변환). */
    private suspend fun callOffline(
        fn: suspend (samples16k: FloatArray, language: String) -> PcmSttResult,
        samples: FloatArray,
        srcLang: String
    ): PcmSttResult {
        return try {
            fn(samples, srcLang)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            LogBus.log(TAG, "SenseVoice 예외: ${e.message ?: e.javaClass.simpleName}")
            PcmSttResult.Fatal(500, e.message ?: "SenseVoice 오류")
        }
    }

    /** 별도 번역 루프 — STT 워커와 독립적으로 번역만 순서대로 처리한다. */
    private suspend fun translationLoop() {
        while (!closed) {
            val job = translationQueue.takeNext(PcmSubtitlePolicy.MAX_QUEUE_AGE_MS)
            if (job == null) {
                withTimeoutOrNull(PcmSubtitlePolicy.IDLE_POLL_MS) {
                    try {
                        translationWake.receive()
                    } catch (_: Exception) {
                    }
                }
                continue
            }
            try {
                processTranslation(job)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogBus.log(TAG, "번역 처리 예외(루프 계속): ${e.message}")
            }
        }
    }

    private suspend fun processTranslation(job: TranslationJob) {
        val gen = job.generation
        if (!isStillActive(gen)) return

        // v0.9.6: 직전 미완결 문장이 시간 창·언어·길이·sequence 조건을 만족하면 이어 붙여 전체 문장으로 번역한다.
        val ctxEnabled = try {
            sentenceContextEnabled()
        } catch (_: Throwable) {
            true
        }
        val endMs = job.positionMs + job.durationMs.coerceAtLeast(200L)
        val merge = if (ctxEnabled) {
            sentenceTracker.tryMerge(
                nextText = job.original,
                nextLanguage = job.actualSource,
                nextSeq = job.seq,
                nextGeneration = gen,
                nextArrivedAtMs = job.arrivedAtMs,
                nextStartMs = job.positionMs,
                nextEndMs = endMs
            )
        } else {
            sentenceTracker.clear()
            null
        }
        val sourceText = merge?.combinedText ?: job.original

        // v0.9.7: 번역은 별도 코루틴으로 돌리고 [translationTimeoutMs] 안에 끝나지 않으면
        // 기다리지 않는다 — 한 건의 지연이 뒤따르는 자막들의 줄을 세우지 않게 한다.
        val translateStartedAt = clock()
        var hybridFirst: HybridFirstStage? = null
        val translated = if (job.actualSource != "auto" && job.actualSource == job.targetLang) {
            sourceText
        } else if (hybridRunner != null) {
            // v0.9.9: 하이브리드 2단계 — 로컬(ML Kit) 즉시 1차(onFirstPass) → 온라인 2차 교체는 번역 루프 밖에서 비동기.
            val mode = try {
                translationModeProvider()
            } catch (_: Throwable) {
                TranslationMode.HYBRID
            }
            val firstBudget = if (translationTimeoutMs > 0L) {
                translationTimeoutMs + LocalTranslatePolicy.TRANSLATE_TIMEOUT_MS
            } else {
                0L
            }
            val deferred = scope.async {
                try {
                    hybridRunner.translateFirst(sourceText, job.targetLang, job.actualSource, mode) { firstText ->
                        // 1차 결과를 즉시 UI 에 표시(같은 세대·최신 seq 일 때만)
                        if (isStillActive(gen) && latestSeq.get() == job.seq && firstText.isNotBlank()) {
                            deliver(gen, sourceText, firstText, isFinal = false)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    LogBus.log(TAG, "하이브리드 1차 실패(원문 유지): ${e.message}")
                    null
                }
            }
            val result = if (firstBudget > 0L) {
                try {
                    withTimeoutOrNull(firstBudget) { deferred.await() }
                } catch (e: CancellationException) {
                    if (!isStillActive(gen)) throw e
                    null
                }
            } else {
                deferred.await()
            }
            if (result == null) {
                deferred.cancel()
                LogBus.log(TAG, "번역 시간 초과(${firstBudget}ms) — 원문 유지하고 다음 자막으로 (seq=${job.seq})")
                sourceText
            } else {
                hybridFirst = result
                result.text.ifBlank { sourceText }
            }
        } else {
            val deferred = scope.async {
                try {
                    translateFn(sourceText, job.targetLang, job.actualSource).ifBlank { sourceText }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    LogBus.log(TAG, "번역 실패(원문 유지): ${e.message}")
                    sourceText
                }
            }
            val result = if (translationTimeoutMs > 0L) {
                try {
                    withTimeoutOrNull(translationTimeoutMs) { deferred.await() }
                } catch (e: CancellationException) {
                    // 엔진 종료가 아닌 번역 코루틴 자체의 취소는 그냥 실패(원문 유지)로 처리한다.
                    if (!isStillActive(gen)) throw e
                    null
                }
            } else {
                deferred.await()
            }
            if (result == null) {
                deferred.cancel()
                LogBus.log(
                    TAG,
                    "번역 시간 초과(${translationTimeoutMs}ms) — 원문 유지하고 다음 자막으로 (seq=${job.seq})"
                )
                sourceText
            } else {
                result
            }
        }
        val translateElapsed = clock() - translateStartedAt
        if (!isStillActive(gen)) return

        // 이전 청크의 늦은 번역 결과는 최신 원문 자막을 덮어쓰지 않는다.
        val isLatest = latestSeq.get() == job.seq
        if (isLatest) {
            val first = hybridFirst
            val diag = if (first != null) {
                val hasSecond = first.needsSecondPass
                val replaceLabel = when {
                    hasSecond -> "대기"
                    first.cached -> "캐시"
                    else -> "아니오"
                }
                val engineLabel = when {
                    hasSecond -> "대기"
                    first.cached -> "캐시"
                    else -> first.engineLabel
                }
                " | " + HybridTranslationPolicy.formatDiag(
                    firstPassMs = first.localFirstMs,
                    secondEngine = engineLabel,
                    secondMs = if (hasSecond) -1L else first.onlineMs,
                    replace = replaceLabel
                )
            } else ""
            LogBus.log(
                TAG,
                "자막 표시 seq=${job.seq} | 인식→표시 ${(clock() - job.arrivedAtMs).coerceAtLeast(0L)}ms | 번역 ${translateElapsed}ms$diag | 문맥결합=${merge != null}"
            )
            deliver(gen, sourceText, translated, isFinal = true)
            finalDeliveredSeq = job.seq
        }

        // 세그먼트(대본)에는 순서대로 남긴다. 합쳐진 결과는 직전 줄을 교체하도록 표시한다.
        val segStartMs = merge?.startMs ?: job.positionMs
        val segEndMs = merge?.endMs ?: endMs
        try {
            onSegment(
                SubtitlePipeline.Segment(
                    segStartMs,
                    segEndMs,
                    sourceText,
                    translated,
                    mergedFromPrevious = merge != null
                )
            )
        } catch (_: Throwable) {
        }

        // 다음 발화와 이어 붙일 수 있도록 현재 문장(합쳐진 문장 포함)을 기억한다.
        if (ctxEnabled) {
            sentenceTracker.rememberCompleted(
                text = sourceText,
                language = job.actualSource,
                seq = job.seq,
                generation = gen,
                arrivedAtMs = job.arrivedAtMs,
                startMs = segStartMs,
                endMs = segEndMs
            )
        } else {
            sentenceTracker.clear()
        }

        // v0.9.9: 로컬 1차 성공(HYBRID) → 온라인 2차(Edge → Google)를 비동기로 실행해
        // 유의미하게 다르고 아직 최신일 때만 같은 줄을 제자리 교체한다. 번역 루프(다음 발화)는 막지 않는다.
        val runner = hybridRunner
        val firstForRefine = hybridFirst
        if (runner != null && firstForRefine != null && firstForRefine.needsSecondPass) {
            val jobTarget = job.targetLang
            val jobSource = job.actualSource
            val localText = translated
            scope.launch {
                val ref = try {
                    runner.refine(sourceText, jobTarget, jobSource, localText)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    HybridRefinement(null, "", 0L, false, "예외: ${e.message}")
                }
                if (!isStillActive(gen) || latestSeq.get() != job.seq) {
                    LogBus.log(
                        TAG,
                        "seq=${job.seq} " + HybridTranslationPolicy.formatDiag(
                            firstForRefine.localFirstMs,
                            ref.engineLabel.ifBlank { "-" },
                            ref.elapsedMs,
                            "폐기(seq 변경)"
                        )
                    )
                    return@launch
                }
                val refinedText = ref.translated
                if (refinedText.isNullOrBlank()) {
                    LogBus.log(
                        TAG,
                        "seq=${job.seq} " + HybridTranslationPolicy.formatDiag(
                            firstForRefine.localFirstMs,
                            ref.engineLabel.ifBlank { "실패" },
                            ref.elapsedMs,
                            "실패·1차 유지"
                        )
                    )
                    return@launch
                }
                if (!ref.refined) {
                    LogBus.log(
                        TAG,
                        "seq=${job.seq} " + HybridTranslationPolicy.formatDiag(
                            firstForRefine.localFirstMs,
                            ref.engineLabel,
                            ref.elapsedMs,
                            "아니오(동일)"
                        )
                    )
                    return@launch
                }
                // 제자리 교체 — 같은 원문·같은 seq 를 최신 고품질 번역으로 갱신
                deliver(gen, sourceText, refinedText, isFinal = true)
                finalDeliveredSeq = job.seq
                LogBus.log(
                    TAG,
                    "seq=${job.seq} 제자리 교체 | " + HybridTranslationPolicy.formatDiag(
                        firstForRefine.localFirstMs,
                        ref.engineLabel,
                        ref.elapsedMs,
                        "예"
                    )
                )
                try {
                    onSegment(
                        SubtitlePipeline.Segment(
                            segStartMs,
                            segEndMs,
                            sourceText,
                            refinedText,
                            mergedFromPrevious = true
                        )
                    )
                } catch (_: Throwable) {
                }
            }
        }

        if (isLatest && !sttBusy) {
            status(gen, "listening", "듣는 중...")
        }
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
     * Groq STT 호출 + 재시도.
     * v0.9.7: 실시간 싱크 보호를 위해 재시도 대기는 [LiveSttPolicy.liveRetryDelayMs] 로 제한한다.
     * - 429/Retry-After: 기다리지 않고 즉시 이 청크를 건너뛴다.
     * - 408/5xx/네트워크 오류: 300ms 짧게 한 번만 재시도.
     * - 400/401/403 등 재시도 무의미한 오류: 즉시 포기.
     * 성공 시 결과, 실패 시 마지막 결과(또는 null).
     */
    private suspend fun transcribeWithRetry(
        wavBytes: ByteArray,
        language: String,
        gen: Int,
        abortForOffline: Boolean = false
    ): PcmSttResult? {
        val apiKey = apiKeyProvider()
        if (apiKey.isBlank()) {
            lastError = "GROQ_API_KEY 미설정"
            LogBus.log(TAG, "GROQ_API_KEY 미설정")
            return PcmSttResult.Fatal(401, "GROQ_API_KEY 미설정")
        }
        var lastResult: PcmSttResult? = null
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
            lastResult = result

            when (result) {
                is PcmSttResult.Success -> return result
                is PcmSttResult.Fatal -> {
                    lastError = "HTTP ${result.code}"
                    LogBus.log(TAG, "Groq 재시도 불가(HTTP ${result.code}): ${result.message.take(120)}")
                    return result
                }
                is PcmSttResult.Retryable -> {
                    lastError = "HTTP ${result.code}"
                    LogBus.log(
                        TAG,
                        "Groq 일시 오류 HTTP ${result.code} (시도 ${attempt + 1}/${LiveSttPolicy.MAX_GROQ_ATTEMPTS})"
                    )
                    if (abortForOffline && SttRoutingPolicy.isImmediateOfflineFallback(result)) {
                        LogBus.log(TAG, "Groq HTTP ${result.code} · SenseVoice 즉시 전환을 위해 재시도 생략")
                        return result
                    }
                    if (attempt >= LiveSttPolicy.MAX_GROQ_ATTEMPTS - 1) {
                        return result
                    }
                    // v0.9.7: 실시간 싱크 보호 — 429/Retry-After 는 기다리지 않고, 그 외는 짧게 1회만.
                    val waitMs = LiveSttPolicy.liveRetryDelayMs(attempt, result.code, result.retryAfterSec)
                    if (waitMs == null) {
                        LogBus.log(
                            TAG,
                            "Groq HTTP ${result.code} · 실시간 싱크 보호를 위해 재시도 대기 없이 이 청크 건너뜀"
                        )
                        return result
                    }
                    status(gen, "transcribing", "재시도 ${attempt + 1}...")
                    delayFn(waitMs)
                }
                is PcmSttResult.NetworkError -> {
                    lastError = result.message.ifBlank { "네트워크 오류" }
                    LogBus.log(
                        TAG,
                        "Groq 네트워크 오류 (시도 ${attempt + 1}/${LiveSttPolicy.MAX_GROQ_ATTEMPTS}): ${result.message.take(120)}"
                    )
                    if (abortForOffline && SttRoutingPolicy.isImmediateOfflineFallback(result)) {
                        LogBus.log(TAG, "Groq 네트워크 오류 · SenseVoice 즉시 전환을 위해 재시도 생략")
                        return result
                    }
                    if (attempt >= LiveSttPolicy.MAX_GROQ_ATTEMPTS - 1) {
                        return result
                    }
                    // v0.9.7: 실시간 싱크 보호 — 네트워크 오류는 300ms 짧게 1회만 재시도.
                    val waitMs = LiveSttPolicy.liveRetryDelayMs(attempt, null, null)
                    if (waitMs == null) {
                        LogBus.log(TAG, "Groq 네트워크 오류 · 실시간 싱크 보호를 위해 이 청크 건너뜀")
                        return result
                    }
                    status(gen, "transcribing", "재시도 ${attempt + 1}...")
                    delayFn(waitMs)
                }
            }
        }
        return lastResult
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
