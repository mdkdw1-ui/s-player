package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.LowVolumeAgc
import com.mdkdw1.splayer.audio.PcmSubtitleChunker
import com.mdkdw1.splayer.audio.PcmSubtitlePolicy
import com.mdkdw1.splayer.audio.Resampler
import com.mdkdw1.splayer.audio.SpeechHint
import com.mdkdw1.splayer.audio.TimeStretcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 실시간 시스템 오디오(AudioPlaybackCapture) 전용 VAD + 슬라이딩 청크 STT/번역 엔진.
 *
 * 기존 AudioCaptureService 의 FloatArray(48kHz)를 받아:
 * 1) 저볼륨 자동 게인([LowVolumeAgc]) → 실시간 [TimeStretcher] 로 1.0x 타임라인 복원
 * 2) 16kHz 로 리샘플 후 [PcmSubtitleChunker] 로 문장 단위 청킹
 *    (v0.9.7: 적응형 에너지/ZCR VAD · Silero VAD 힌트 · 120ms 묵음 플러시 · 250ms 오버랩/프리롤 ·
 *     최소 0.8초 ~ 실시간 최대 2.2~6초 · 묵음 경계 소프트 분할)
 * 3) Groq whisper-large-v3-turbo (기본) 또는 SenseVoice 오프라인(모델 설치 시)
 *    - AUTO: Groq 429/네트워크 오류 시 SenseVoice 모델이 있으면 즉시 자동 폴백
 *    - OFFLINE: SenseVoice 우선(사용자가 직접 선택)
 *    - 429/Retry-After 는 기다리지 않고 그 발화를 건너뛰며, 5xx/네트워크 오류는 300ms 짧게 1회만 재시도한다(v0.9.7)
 * 4) 원문은 STT 직후 즉시 표시하고, 번역(TexTra → Google 폴백)은 별도 루프로 비동기 처리해
 *    다음 발화 STT 가 번역을 기다리지 않게 했다(늦은 번역은 최신 자막을 덮어쓰지 않음).
 * 5) 인앱 SubtitleCue + FloatingSubtitleService 동시 전송
 *
 * 무중단 연속 동작(v0.8.3):
 * - 소리가 멈췄다가 다시 나와도(광고/무음/다음 영상) 루프는 종료되지 않고 계속 대기·자동 재개된다.
 * - 발화 큐는 [BoundedUtteranceQueue] 로 상한을 두어(가득 차면 오래된 것부터 스킵, 대기 4.5초 초과 스킵)
 *   고배속에서도 자막이 영상보다 수십 초 뒤처지지 않는다.
 * - Groq/번역/콜백 예외가 나도 엔진은 멈추지 않고 다음 발화로 이어진다.
 */
class LiveSttEngine(
    private val sourceLangCode: () -> String,
    private val targetLangCode: () -> String,
    private val onResult: (original: String, translated: String, isFinal: Boolean) -> Unit,
    // ===== v0.9.5: SenseVoice 오프라인 + Silero VAD =====
    private val senseVoiceInstalled: () -> Boolean = { false },
    private val senseVoiceTranscribe: (suspend (samples16k: FloatArray, language: String) -> PcmSttResult)? = null,
    private val sttModeProvider: () -> SttEngineMode = { SttEngineMode.AUTO },
    private val vadHintFactory: (() -> SpeechHint?)? = null,
    /** v0.9.6: 합쳐진 문맥 보정 결과면 mergedFromPrevious=true 로 알린다. */
    private val onSegment: (original: String, translated: String, mergedFromPrevious: Boolean) -> Unit = { _, _, _ -> },
    /** v0.9.6: 문맥 이어 번역(미완결 문장 + 다음 발화 합쳐 재번역) ON/OFF 공급자. */
    private val sentenceContextEnabled: () -> Boolean = { true },
    /** 번역 함수(테스트 주입용; 기본은 TexTra → Google 폴백). */
    private val translateFn: suspend (text: String, target: String, source: String) -> String = { text, target, source ->
        Translator.translate(text, target, source)
    },
    /** 시각 공급자(테스트 주입용). */
    private val clock: () -> Long = System::currentTimeMillis,
    /** 테스트 주입용 Groq 호출(없으면 실제 HTTP). */
    private val groqTranscribe: (suspend (wavBytes: ByteArray, language: String, apiKey: String) -> PcmSttResult)? = null,
    /** Groq API 키 공급자(테스트 주입용). */
    private val apiKeyProvider: () -> String = { BuildConfig.GROQ_API_KEY },
    /** v0.9.7: 번역 한 건의 최대 대기(ms). 넘으면 원문을 유지하고 다음 발화로 넘어간다. */
    private val translationTimeoutMs: Long = PcmSubtitlePolicy.TRANSLATION_TIMEOUT_MS,
    /** v0.9.9: 하이브리드 2단계 번역 러너(null 이면 기존 translateFn 경로 — 기존 테스트/하위 호환). */
    private val hybridRunner: HybridTranslationRunner? = null,
    /** v0.9.9: 번역 방식(하이브리드/온라인/로컬). */
    private val translationModeProvider: () -> TranslationMode = { TranslationMode.HYBRID }
) {
    companion object {
        private const val TAG = "LiveSttEngine"
        private const val GROQ_ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
        private const val MODEL = "whisper-large-v3-turbo"

        // v0.9.7: 실시간 STT 호출 상한 — 응답이 없으면 빨리 포기하고 다음 발화로 넘어간다.
        private const val STT_CONNECT_TIMEOUT_SEC = 5L
        private const val STT_WRITE_TIMEOUT_SEC = 5L
        private const val STT_READ_TIMEOUT_SEC = 6L
        private const val STT_CALL_TIMEOUT_SEC = 7L

        /** 이만큼(1.0x 타임라인) 소리가 없으면 플로팅 창에 "소리 대기 중..." 을 조용히 표시한다. */
        private const val IDLE_WAIT_MS = 2500L

        /** 대기 상태 폴링 간격(큐가 비었을 때 깨어 있는 주기). */
        private const val IDLE_POLL_MS = 200L

        /** 번역 대기 큐 용량(넘치면 가장 오래된 번역 작업을 버린다). */
        private const val TRANSLATION_QUEUE_CAPACITY = 2
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val httpClient: OkHttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(STT_CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(STT_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(STT_WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
            .callTimeout(STT_CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }

    private data class Utterance(val samples: FloatArray, val sampleRate: Int, val generation: Int)

    private data class TranslationJob(
        val generation: Int,
        val seq: Long,
        val original: String,
        val actualSource: String,
        val targetLang: String,
        /** v0.9.6: 발화가 도착(인식 완료)한 시각 — 문맥 이어 번역 시간 창 판단용. */
        val arrivedAtMs: Long = 0L
    )

    // 고배속에서 밀린 발화는 오래된 것부터 버리고, 최대 대기 시간을 넘긴 발화는 건너뛴다.
    private val utteranceQueue = BoundedUtteranceQueue<Utterance>(LiveSttPolicy.SYNC_QUEUE_CAPACITY)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val translationQueue = BoundedUtteranceQueue<TranslationJob>(TRANSLATION_QUEUE_CAPACITY)
    private val translationWake = Channel<Unit>(Channel.CONFLATED)
    private val closed = AtomicBoolean(false)

    /** 자막 원문마다 부여하는 단조 증가 순서 번호 — 늦은 번역 결과를 가려내는 데 쓴다. */
    private val sequence = AtomicLong(0L)
    private val latestSeq = AtomicLong(0L)

    /** v0.9.6: 직전 미완결 문장을 기억해 다음 발화와 합쳐 번역 보정한다. */
    private val sentenceTracker = SentenceContextTracker()

    // 오디오 캡처 직후(VAD 전) 저볼륨 증폭 + 1.0x 타임라인으로 되돌리는 스트리밍 타임 스트레처
    private val agc = LowVolumeAgc()
    private val stretcher = TimeStretcher()

    private val speechHint: SpeechHint? = try {
        vadHintFactory?.invoke()
    } catch (_: Throwable) {
        null
    }

    private val chunker = PcmSubtitleChunker(
        sampleRate = PcmSubtitlePolicy.SAMPLE_RATE,
        minChunkMs = LiveSttPolicy.MIN_CHUNK_MS,
        maxChunkMs = LiveSttPolicy.SYNC_BASE_MAX_CHUNK_MS,
        silenceFlushMs = LiveSttPolicy.SILENCE_FLUSH_MS,
        overlapMs = LiveSttPolicy.OVERLAP_MS,
        frameMs = LiveSttPolicy.VAD_FRAME_MS,
        speechRmsThreshold = LiveSttPolicy.SPEECH_RMS_THRESHOLD,
        speechHint = speechHint,
        maxChunkMsProvider = { LiveSttPolicy.syncMaxChunkMs(stretcher.currentSpeed) }
    )

    /** 배속 보정 값 즉시 적용 (TimeStretcher). 1.0x 이면 바이패스. */
    fun setSpeedCorrection(speed: Float) {
        val prev = stretcher.currentSpeed
        stretcher.setSpeed(speed)
        if (abs(stretcher.currentSpeed - prev) > 0.0001f) {
            LogBus.log(
                TAG,
                "역배속 보정 %.2fx (%s)".format(
                    stretcher.currentSpeed,
                    if (stretcher.isBypass) "바이패스" else "WSOLA 스트리밍"
                )
            )
        }
    }

    val speedCorrection: Float get() = stretcher.currentSpeed

    private fun syncSpeedCorrection() {
        val target = SpeedCorrection.current
        if (abs(target - stretcher.currentSpeed) > 0.0001f) {
            setSpeedCorrection(target)
        }
    }

    private val bufferLock = Any()
    private var resampler: Resampler? = null
    private var resamplerInputRate = 0
    private var pcm16Buf = FloatArray(4096)
    private var noSpeechMs = 0L

    @Volatile
    private var generation = 0

    @Volatile
    private var idleWaiting = false

    init {
        scope.launch { utteranceLoop() }
        scope.launch { translationLoop() }
    }

    private fun isCurrentGen(gen: Int): Boolean = !closed.get() && gen == generation

    fun pushSamples(samples: FloatArray, sampleRate: Int) {
        if (samples.isEmpty() || closed.get()) return
        try {
            // 외부 배속 재생 보정: VAD/문장 분할 전에 저볼륨 증폭 → 1.0x 타임라인으로 스트레치.
            // (1.0x 이면 바이패스 — 입력 배열을 그대로 돌려받아 오버헤드 없음)
            syncSpeedCorrection()
            val leveled = agc.process(samples)
            val processed = stretcher.process(leveled, sampleRate)
            if (processed.isEmpty()) return

            val rms = computeRms(processed)
            val durationMs = (processed.size * 1000L) / sampleRate.coerceAtLeast(1)
            val speechNow = rms >= LiveSttPolicy.SPEECH_RMS_THRESHOLD

            var chunks: List<PcmSubtitleChunker.Chunk> = emptyList()
            var gen = 0
            synchronized(bufferLock) {
                gen = generation
                noSpeechMs = if (speechNow) 0L else noSpeechMs + durationMs
                val res = ensureResampler(sampleRate)
                val needed = res.estimateOutputSize(processed.size)
                if (pcm16Buf.size < needed) pcm16Buf = FloatArray(needed)
                val outN = res.processInto(processed, processed.size, pcm16Buf)
                if (outN > 0) {
                    // chunker 는 공급된 샘플을 내부 버퍼로 복사한다(호출 후 재사용 버퍼 변경 무해).
                    chunks = chunker.feed(pcm16Buf, outN)
                }
            }

            updateIdleState(speechNow)
            if (chunks.isNotEmpty()) {
                val g = gen
                for (c in chunks) {
                    enqueueUtterance(Utterance(c.samples, PcmSubtitlePolicy.SAMPLE_RATE, g))
                }
            }
        } catch (e: Throwable) {
            // 캡처 스레드를 절대 죽이지 않는다.
            LogBus.log(TAG, "pushSamples 예외(무시하고 계속): ${e.message}")
        }
    }

    private fun ensureResampler(inputRate: Int): Resampler {
        val rate = inputRate.coerceAtLeast(1)
        val cur = resampler
        if (cur != null && resamplerInputRate == rate) return cur
        val fresh = Resampler(rate, PcmSubtitlePolicy.SAMPLE_RATE)
        resampler = fresh
        resamplerInputRate = rate
        chunker.reset()
        return fresh
    }

    private fun enqueueUtterance(u: Utterance) {
        val dropped = utteranceQueue.offer(u)
        if (dropped > 0) {
            val n = utteranceQueue.droppedCount
            if (n == 1L || n % 10L == 0L) {
                LogBus.log(TAG, "큐 포화 → 가장 오래된 발화 건너뜀 (누적 ${n}개)")
            }
        }
        try {
            wake.trySend(Unit)
        } catch (_: Throwable) {
        }
    }

    /** 소리가 잠시 없을 때 플로팅 창에만 "소리 대기 중..." 상태를 표시한다(자막 내용은 유지). */
    private fun updateIdleState(speechNow: Boolean) {
        if (!FloatingSubtitleService.isRunning) {
            idleWaiting = false
            return
        }
        val noSpeech = synchronized(bufferLock) { noSpeechMs }
        val waiting = !speechNow && noSpeech >= IDLE_WAIT_MS
        if (waiting != idleWaiting) {
            idleWaiting = waiting
            try {
                FloatingSubtitleService.setIdle(waiting)
            } catch (_: Throwable) {
            }
        }
    }

    fun reset() {
        stretcher.reset()
        agc.reset()
        synchronized(bufferLock) {
            generation++
            resampler?.reset()
            chunker.reset()
            noSpeechMs = 0L
        }
        utteranceQueue.clear()
        translationQueue.clear()
        sequence.set(0L)
        latestSeq.set(0L)
        sentenceTracker.clear()
        if (idleWaiting) {
            idleWaiting = false
            try {
                FloatingSubtitleService.setIdle(false)
            } catch (_: Throwable) {
            }
        }
    }

    fun close() {
        closed.set(true)
        reset()
        try {
            wake.close()
            translationWake.close()
        } catch (_: Throwable) {
        }
        try {
            speechHint?.close()
        } catch (_: Throwable) {
        }
        scope.cancel()
    }

    /** 발화 소비 루프 — STT 완료 즉시 원문을 표시하고 번역은 [translationQueue] 로 넘긴다. */
    private suspend fun utteranceLoop() {
        while (!closed.get()) {
            val item = utteranceQueue.takeNext(LiveSttPolicy.SYNC_QUEUE_MAX_AGE_MS)
            if (item == null) {
                // 큐가 비면 신호/타임아웃을 기다렸다가 다시 확인한다(사용자가 중지할 때까지 계속).
                withTimeoutOrNull(IDLE_POLL_MS) {
                    try {
                        wake.receive()
                    } catch (_: Exception) {
                    }
                }
                continue
            }
            try {
                processUtterance(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 어떤 예외가 나도 소비 루프는 죽지 않고 다음 발화로 계속 이어진다.
                LogBus.log(TAG, "발화 처리 예외(엔진 계속): ${e.message}")
            }
        }
    }

    private suspend fun processUtterance(item: Utterance) {
        val gen = item.generation
        if (!isCurrentGen(gen)) return

        val srcLang = sourceLangCode()
        val tgtLang = targetLangCode()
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

        var result: PcmSttResult? = null
        var usedOffline = false
        val startedAt = System.currentTimeMillis()

        if (SttRoutingPolicy.shouldUseOfflineFirst(mode, offlineFn != null)) {
            // ① 사용자가 SenseVoice 오프라인 모드를 직접 선택 — Groq 를 호출하지 않는다.
            result = callOfflineSenseVoice(offlineFn!!, item.samples, srcLang)
            usedOffline = result is PcmSttResult.Success
        } else {
            val apiKey = apiKeyProvider()
            if (apiKey.isBlank() && offlineFn == null) {
                LogBus.log(TAG, "GROQ_API_KEY 미설정")
                return
            }
            val groq: PcmSttResult? = if (apiKey.isBlank()) {
                LogBus.log(TAG, "GROQ_API_KEY 미설정 → SenseVoice 오프라인 전환")
                null
            } else {
                val wavBytes = try {
                    WavEncoder.encode(item.samples, item.sampleRate, 16000)
                } catch (e: Exception) {
                    LogBus.log(TAG, "WAV 인코딩 실패: ${e.message}")
                    return
                }
                callGroq(wavBytes, srcLang, apiKey, abortForOffline = offlineFn != null)
            }
            when {
                groq is PcmSttResult.Success -> result = groq
                groq == null && offlineFn != null -> {
                    // API 키 미설정 → 오프라인 모델 설치돼 있으면 자동 전환
                    LogBus.log(TAG, "Groq 사용 불가 → SenseVoice 오프라인 자동 전환")
                    result = callOfflineSenseVoice(offlineFn, item.samples, srcLang)
                    usedOffline = result is PcmSttResult.Success
                }
                groq != null && SttRoutingPolicy.shouldFallbackToOffline(mode, offlineFn != null, groq) -> {
                    // ② Groq 429(한도 초과)·네트워크 오프라인 등 → SenseVoice 자동 폴백
                    LogBus.log(TAG, "Groq ${SttRoutingPolicy.describeFailure(groq)} → SenseVoice 오프라인 자동 전환")
                    result = callOfflineSenseVoice(offlineFn!!, item.samples, srcLang)
                    usedOffline = result is PcmSttResult.Success
                }
                else -> {
                    LogBus.log(TAG, "Groq 실패(${SttRoutingPolicy.describeFailure(groq)}) → 이 발화는 건너뛰고 다음 발화 계속")
                    return
                }
            }
        }
        if (!isCurrentGen(gen)) return

        val stt = result
        if (stt !is PcmSttResult.Success) {
            LogBus.log(TAG, "STT 실패(${SttRoutingPolicy.describeFailure(stt)}) → 이 발화는 건너뛰고 다음 발화 계속")
            return
        }
        val cleaned = (if (usedOffline) SenseVoiceTextUtils.sanitize(stt.text) else stt.text).trim()
        if (cleaned.length < 2 || isHallucination(cleaned)) return

        val elapsed = System.currentTimeMillis() - startedAt
        val durMs = item.samples.size * 1000L / item.sampleRate.coerceAtLeast(1)
        LogBus.log(TAG, "발화 ${durMs}ms | ${if (usedOffline) "SenseVoice" else "Groq"} ${elapsed}ms")

        val seq = sequence.incrementAndGet()
        latestSeq.set(seq)

        // 원문 즉시 표시 (isFinal = false)
        safeOnResult(cleaned, "", false)
        if (FloatingSubtitleService.isRunning) {
            try {
                FloatingSubtitleService.updateCue(cleaned, "", isFinal = false)
            } catch (_: Throwable) {
            }
        }

        // 번역(TexTra 우선 → Google 폴백)은 별도 루프로 넘기고 워커는 곧바로 다음 발화 STT 로 간다.
        val actualSource = SubtitleTextUtils.resolveSourceLang(srcLang, stt.language)
        val dropped = translationQueue.offer(
            TranslationJob(gen, seq, cleaned, actualSource, tgtLang, arrivedAtMs = clock())
        )
        if (dropped > 0) {
            LogBus.log(TAG, "번역 큐 포화 — 오래된 번역 ${dropped}건 생략")
        }
        try {
            translationWake.trySend(Unit)
        } catch (_: Throwable) {
        }
    }

    private suspend fun callOfflineSenseVoice(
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

    /** 별도 번역 루프 — 발화 STT 워커와 독립적으로 번역만 순서대로 처리한다. */
    private suspend fun translationLoop() {
        while (!closed.get()) {
            val job = translationQueue.takeNext(LiveSttPolicy.SYNC_QUEUE_MAX_AGE_MS)
            if (job == null) {
                withTimeoutOrNull(IDLE_POLL_MS) {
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
                LogBus.log(TAG, "번역 처리 예외(엔진 계속): ${e.message}")
            }
        }
    }

    private suspend fun processTranslation(job: TranslationJob) {
        if (!isCurrentGen(job.generation)) return

        // v0.9.6: 직전 미완결 문장이 시간 창·언어·길이·sequence 조건을 만족하면 이어 붙여 전체 문장으로 번역한다.
        val ctxEnabled = try {
            sentenceContextEnabled()
        } catch (_: Throwable) {
            true
        }
        val merge = if (ctxEnabled) {
            sentenceTracker.tryMerge(
                nextText = job.original,
                nextLanguage = job.actualSource,
                nextSeq = job.seq,
                nextGeneration = job.generation,
                nextArrivedAtMs = job.arrivedAtMs,
                nextStartMs = 0L,
                nextEndMs = 0L
            )
        } else {
            sentenceTracker.clear()
            null
        }
        val sourceText = merge?.combinedText ?: job.original

        // v0.9.7: 번역은 별도 코루틴으로 돌리고 [translationTimeoutMs] 안에 끝나지 않으면 기다리지 않는다.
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
                        // 1차 결과를 즉시 표시(같은 세대·최신 seq 일 때만)
                        if (isCurrentGen(job.generation) && latestSeq.get() == job.seq && firstText.isNotBlank()) {
                            safeOnResult(sourceText, firstText, false)
                            if (FloatingSubtitleService.isRunning) {
                                try {
                                    FloatingSubtitleService.updateCue(
                                        sourceText,
                                        firstText,
                                        isFinal = false,
                                        replacesPrevious = merge != null
                                    )
                                } catch (_: Throwable) {
                                }
                            }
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
                    if (!isCurrentGen(job.generation)) throw e
                    null
                }
            } else {
                deferred.await()
            }
            if (result == null) {
                deferred.cancel()
                LogBus.log(TAG, "번역 시간 초과(${firstBudget}ms) — 원문 유지하고 다음 발화로 (seq=${job.seq})")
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
                    if (!isCurrentGen(job.generation)) throw e
                    null
                }
            } else {
                deferred.await()
            }
            if (result == null) {
                deferred.cancel()
                LogBus.log(TAG, "번역 시간 초과(${translationTimeoutMs}ms) — 원문 유지하고 다음 발화로 (seq=${job.seq})")
                sourceText
            } else {
                result
            }
        }
        if (!isCurrentGen(job.generation)) return

        // 이전 발화의 늦은 번역 결과는 최신 원문 자막을 덮어쓰지 않는다.
        if (latestSeq.get() == job.seq) {
            val first = hybridFirst
            if (first != null) {
                val hasSecond = first.needsSecondPass
                val diag = HybridTranslationPolicy.formatDiag(
                    first.localFirstMs,
                    when {
                        hasSecond -> "대기"
                        first.cached -> "캐시"
                        else -> first.engineLabel
                    },
                    if (hasSecond) -1L else first.onlineMs,
                    when {
                        hasSecond -> "대기"
                        first.cached -> "캐시"
                        else -> "아니오"
                    }
                )
                LogBus.log(
                    TAG,
                    "자막 표시 seq=${job.seq} | 인식→표시 ${(clock() - job.arrivedAtMs).coerceAtLeast(0L)}ms | 번역 ${clock() - translateStartedAt}ms | $diag | 문맥결합=${merge != null}"
                )
            }
            safeOnResult(sourceText, translated, true)
            if (FloatingSubtitleService.isRunning) {
                try {
                    FloatingSubtitleService.updateCue(
                        sourceText,
                        translated,
                        isFinal = true,
                        replacesPrevious = merge != null
                    )
                } catch (_: Throwable) {
                }
            }
        }
        // 대본에는 늦게 끝난 번역도 순서대로 남긴다. 합쳐진 결과는 직전 줄을 교체하도록 알린다.
        try {
            onSegment(sourceText, translated, merge != null)
        } catch (_: Throwable) {
        }

        // 다음 발화와 이어 붙일 수 있도록 현재 문장(합쳐진 문장 포함)을 기억한다.
        if (ctxEnabled) {
            sentenceTracker.rememberCompleted(
                text = sourceText,
                language = job.actualSource,
                seq = job.seq,
                generation = job.generation,
                arrivedAtMs = job.arrivedAtMs,
                startMs = 0L,
                endMs = 0L
            )
        } else {
            sentenceTracker.clear()
        }

        // v0.9.9: 로컬 1차 성공(HYBRID) → 온라인 2차(Edge → Google)를 비동기로 실행해
        // 유의미하게 다르고 아직 최신일 때만 같은 줄을 제자리 교체한다. 번역 루프(다음 발화)는 막지 않는다.
        val runner = hybridRunner
        val firstForRefine = hybridFirst
        if (runner != null && firstForRefine != null && firstForRefine.needsSecondPass) {
            val jobGen = job.generation
            val jobSeq = job.seq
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
                if (!isCurrentGen(jobGen) || latestSeq.get() != jobSeq) {
                    LogBus.log(
                        TAG,
                        "seq=$jobSeq " + HybridTranslationPolicy.formatDiag(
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
                        "seq=$jobSeq " + HybridTranslationPolicy.formatDiag(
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
                        "seq=$jobSeq " + HybridTranslationPolicy.formatDiag(
                            firstForRefine.localFirstMs,
                            ref.engineLabel,
                            ref.elapsedMs,
                            "아니오(동일)"
                        )
                    )
                    return@launch
                }
                // 제자리 교체 — 같은 원문·같은 seq 를 최신 고품질 번역으로 갱신
                safeOnResult(sourceText, refinedText, true)
                if (FloatingSubtitleService.isRunning) {
                    try {
                        FloatingSubtitleService.updateCue(
                            sourceText,
                            refinedText,
                            isFinal = true,
                            replacesPrevious = true
                        )
                    } catch (_: Throwable) {
                    }
                }
                LogBus.log(
                    TAG,
                    "seq=$jobSeq 제자리 교체 | " + HybridTranslationPolicy.formatDiag(
                        firstForRefine.localFirstMs,
                        ref.engineLabel,
                        ref.elapsedMs,
                        "예"
                    )
                )
                try {
                    onSegment(sourceText, refinedText, true)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun safeOnResult(original: String, translated: String, isFinal: Boolean) {
        try {
            onResult(original, translated, isFinal)
        } catch (_: Throwable) {
        }
    }

    /** v0.9.6: 테스트 주입 Groq 호출이 있으면 그것을 쓰고, 없으면 실제 Groq HTTP 로 호출한다. */
    private suspend fun callGroq(
        wavBytes: ByteArray,
        language: String,
        apiKey: String,
        abortForOffline: Boolean
    ): PcmSttResult {
        val injected = groqTranscribe
        if (injected != null) {
            return try {
                injected(wavBytes, language, apiKey)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                PcmSttResult.NetworkError(e.message ?: e.javaClass.simpleName)
            }
        }
        return callGroqWhisper(wavBytes, language, apiKey, abortForOffline)
    }

    /**
     * Groq STT 호출 + 재시도.
     * - v0.9.7: 429/Retry-After 는 기다리지 않고, 5xx/네트워크 오류는 [LiveSttPolicy.liveRetryDelayMs] 로
     *   300ms 짧게 한 번만 재시도한다(실시간 싱크 보호).
     * - [abortForOffline] 가 true(SenseVoice 모델 설치됨)이고 429/5xx/네트워크 등 즉시 폴백 대상 오류이면
     *   재시도 대기 없이 그 결과를 바로 돌려줘 호출부가 SenseVoice 로 전환하게 한다.
     */
    private suspend fun callGroqWhisper(
        wavBytes: ByteArray,
        language: String,
        apiKey: String,
        abortForOffline: Boolean
    ): PcmSttResult {
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "live.wav",
                wavBytes.toRequestBody("audio/wav".toMediaType())
            )
            .addFormDataPart("model", MODEL)
            // verbose_json 이면 text 와 함께 감지 언어(language) 를 돌려줘 자동 모드 번역에 쓴다.
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")

        if (language != "auto") {
            bodyBuilder.addFormDataPart("language", language)
        }

        val req = Request.Builder()
            .url(GROQ_ENDPOINT)
            .header("Authorization", "Bearer $apiKey")
            .post(bodyBuilder.build())
            .build()

        var lastResult: PcmSttResult = PcmSttResult.NetworkError("시도 없음")
        for (attempt in 0 until LiveSttPolicy.MAX_GROQ_ATTEMPTS) {
            var retryAfterSec: Long? = null
            try {
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string() ?: ""
                    if (!resp.isSuccessful) {
                        LogBus.log(
                            TAG,
                            "Groq HTTP ${resp.code} (시도 ${attempt + 1}/${LiveSttPolicy.MAX_GROQ_ATTEMPTS}): ${body.take(120)}"
                        )
                        retryAfterSec = LiveSttPolicy.parseRetryAfterSeconds(resp.header("Retry-After"))
                        lastResult = if (LiveSttPolicy.isRetryableHttp(resp.code)) {
                            PcmSttResult.Retryable(resp.code, retryAfterSec, body.take(160))
                        } else {
                            PcmSttResult.Fatal(resp.code, body.take(160))
                        }
                    } else {
                        val json = JSONObject(body)
                        val detected = if (json.has("language") && !json.isNull("language")) {
                            json.optString("language", "").takeIf { it.isNotBlank() }
                        } else null
                        return PcmSttResult.Success(json.optString("text", ""), detected)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogBus.log(
                    TAG,
                    "Groq 예외 (시도 ${attempt + 1}/${LiveSttPolicy.MAX_GROQ_ATTEMPTS}): ${e.message}"
                )
                lastResult = PcmSttResult.NetworkError(e.message ?: e.javaClass.simpleName)
            }

            if (lastResult !is PcmSttResult.Retryable && lastResult !is PcmSttResult.NetworkError) return lastResult
            if (abortForOffline && SttRoutingPolicy.isImmediateOfflineFallback(lastResult)) {
                LogBus.log(TAG, "Groq 일시 오류 · SenseVoice 즉시 전환을 위해 재시도 생략")
                return lastResult
            }
            if (attempt >= LiveSttPolicy.MAX_GROQ_ATTEMPTS - 1) return lastResult
            // v0.9.7: 실시간 싱크 보호 — 429/Retry-After 는 기다리지 않고, 그 외는 300ms 짧게 1회만.
            val failureCode = (lastResult as? PcmSttResult.Retryable)?.code
            val waitMs = LiveSttPolicy.liveRetryDelayMs(attempt, failureCode, retryAfterSec)
            if (waitMs == null) {
                LogBus.log(TAG, "Groq 일시 오류 · 실시간 싱크 보호를 위해 재시도 없이 다음 발화로")
                return lastResult
            }
            LogBus.log(TAG, "Groq 일시 오류 → ${waitMs}ms 후 1회 재시도")
            delay(waitMs)
        }
        return lastResult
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
