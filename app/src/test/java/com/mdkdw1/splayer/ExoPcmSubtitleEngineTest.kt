package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.PcmSubtitlePolicy
import com.mdkdw1.splayer.audio.SpeechHint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import kotlin.math.PI
import kotlin.math.sin

/**
 * v0.8.9 ExoPlayer PCM 실시간 자막 엔진의 안정성 테스트.
 * - 429/네트워크 오류 재시도·백오프
 * - 재시도 모두 실패해도 다음 청크로 계속
 * - 재시도 불가(400/401) 즉시 중단
 * - 로컬 Whisper 폴백
 * - 0.3초 오버랩 중복 제거
 * - 비활성화(일시정지/해제) 시 늦게 온 결과 폐기
 * - 환각 필터
 */
class ExoPcmSubtitleEngineTest {

    private val rate = PcmSubtitlePolicy.SAMPLE_RATE

    private data class Cue(val original: String, val translated: String, val isFinal: Boolean)
    private data class Status(val stage: String, val message: String)

    private fun speech(ms: Int, freq: Double = 1000.0, amp: Double = 0.2): FloatArray {
        val n = PcmSubtitlePolicy.msToSamples(ms.toLong(), rate)
        return FloatArray(n) { i -> (sin(2.0 * PI * freq * i / rate) * amp).toFloat() }
    }

    private fun silence(ms: Int): FloatArray = FloatArray(PcmSubtitlePolicy.msToSamples(ms.toLong(), rate))

    /** 1.1초 말 + 0.22초 묵음 → v0.9.7 정책(최소 0.8초·묵음 120ms)에서 청커가 정확히 하나의 청크(1220ms)를 만든다. */
    private fun chunkAudio(): FloatArray {
        val a = speech(1100)
        val b = silence(220)
        val out = FloatArray(a.size + b.size)
        System.arraycopy(a, 0, out, 0, a.size)
        System.arraycopy(b, 0, out, a.size, b.size)
        return out
    }

    private fun awaitUntil(timeoutMs: Long = 4000, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(10)
        }
        return cond()
    }

    private class Harness(
        val responses: ArrayDeque<PcmSttResult> = ArrayDeque(),
        val srcLang: String = "en",
        val localFallback: (suspend (ByteArray, String) -> String?)? = null,
        val customTranscribe: (suspend (ByteArray, String, String) -> PcmSttResult)? = null,
        // ===== v0.9.5: SenseVoice 오프라인/VAD 힌트 주입 =====
        val senseVoiceInstalled: Boolean = false,
        val senseVoiceTranscribe: (suspend (FloatArray, String) -> PcmSttResult)? = null,
        val sttMode: SttEngineMode = SttEngineMode.AUTO,
        val vadHintFactory: (() -> SpeechHint?)? = null,
        var positionMs: Long = 12345L,
        // ===== v0.9.6: 문맥 이어 번역 기본값은 기존 테스트 보존을 위해 OFF =====
        val sentenceContextEnabled: Boolean = false,
        var nowMs: Long = 1_000_000L,
        val translateOverride: (suspend (String, String, String) -> String)? = null
    ) {
        val calls: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        val offlineCalls: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        val delays: MutableList<Long> = java.util.concurrent.CopyOnWriteArrayList()
        val statuses: MutableList<Status> = java.util.concurrent.CopyOnWriteArrayList()
        val cues: MutableList<Cue> = java.util.concurrent.CopyOnWriteArrayList()
        val segments: MutableList<SubtitlePipeline.Segment> = java.util.concurrent.CopyOnWriteArrayList()
        val translations: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { srcLang },
            targetLangCode = { "ko" },
            onStatus = { s, m -> statuses.add(Status(s, m)) },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            onSegment = { segments.add(it) },
            onLanguageDetected = {},
            localFallback = localFallback,
            positionProvider = { positionMs },
            apiKeyProvider = { "test-key" },
            groqTranscribe = { bytes, lang, key ->
                calls.add(lang)
                val custom = customTranscribe
                if (custom != null) {
                    custom(bytes, lang, key)
                } else {
                    synchronized(responses) {
                        if (responses.isEmpty()) PcmSttResult.NetworkError("empty-fake") else responses.removeFirst()
                    }
                }
            },
            translateFn = { text, _, _ ->
                translations.add(text)
                translateOverride?.invoke(text, "ko", "en") ?: "번역:$text"
            },
            delayFn = { delays.add(it) },
            clock = { nowMs },
            senseVoiceInstalled = { senseVoiceInstalled },
            senseVoiceTranscribe = senseVoiceTranscribe?.let { fn ->
                val wrapped: suspend (FloatArray, String) -> PcmSttResult = { samples, lang ->
                    offlineCalls.add(lang)
                    fn(samples, lang)
                }
                wrapped
            },
            sttModeProvider = { sttMode },
            vadHintFactory = vadHintFactory,
            sentenceContextEnabled = { sentenceContextEnabled }
        )
    }

    @Test
    fun retryable429_failsFastWithoutWaiting_thenNextChunkSucceeds() {
        // v0.9.7: 429(한도 초과)는 대기 재시도하지 않고 이 청크를 바로 건너뛴다
        val h = Harness(
            responses = ArrayDeque(
                listOf(
                    PcmSttResult.Retryable(429, null, "rate limited"),
                    PcmSttResult.Success("Hello world", "en")
                )
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        // 첫 청크 429 → 지연 없이 한 번만 호출하고 건너뛴다(자막 없음, 워커는 바로 다음 청크 대기)
        assertTrue(awaitUntil { h.calls.size == 1 })
        assertTrue(awaitUntil { h.statuses.any { it.stage == "error" } })
        assertTrue("429 는 기다렸다 재시도하지 않는다", h.delays.isEmpty())
        assertEquals(1, h.calls.size)
        assertTrue(h.cues.none { it.isFinal })

        // 다음 청크는 정상 처리되어 번역까지 나온다
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        val finalCue = h.cues.first { it.isFinal }
        assertEquals("Hello world", finalCue.original)
        assertEquals("번역:Hello world", finalCue.translated)
        // 원문은 먼저(final=false) 표시된다
        assertTrue(h.cues.any { !it.isFinal && it.original == "Hello world" && it.translated == "" })
        assertEquals(2, h.calls.size)
        assertTrue(h.statuses.any { it.stage == "transcribing" })
        assertTrue(h.statuses.any { it.stage == "translating" })
        assertEquals(1, h.segments.size)
        // 현재 정책: 1.1초 말 + 100ms 묵음 플러시 + 직전 160ms 프리롤 = 1360ms 청크 → 시작점 = 완료 위치 - 1360ms
        // (첫 청크는 429로 건너뛰었으므로 두 번째 청크에는 프리롤 160ms가 붙는다)
        assertEquals(12345L - (PcmSubtitlePolicy.OVERLAP_MS + 1100L + PcmSubtitlePolicy.SILENCE_FLUSH_MS), h.segments[0].startMs)
        assertEquals(12345L, h.segments[0].endMs)
        h.engine.close()
    }

    @Test
    fun retryable429_withRetryAfter_doesNotWaitForRetryAfter() {
        // v0.9.7: Retry-After(7초)가 와도 실시간 자막을 7초 늦게 띄우지 않는다 — 대기 없이 건너뛴다
        val h = Harness(
            responses = ArrayDeque(
                listOf(
                    PcmSttResult.Retryable(429, 7L, "slow down"),
                    PcmSttResult.Success("Hello again", "en")
                )
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.calls.size == 1 })
        assertTrue(awaitUntil { h.statuses.any { it.stage == "error" } })
        assertEquals(1, h.calls.size)
        assertTrue(h.delays.isEmpty())
        assertTrue(h.cues.none { it.isFinal })
        h.engine.close()
    }

    @Test
    fun retryable5xx_retriesOnceAfterShort300ms_thenSkipsChunk() {
        // v0.9.7: 5xx 는 300ms 짧게 한 번만 재시도(기존 1s/2s 백오프), 두 번째도 실패하면 건너뛴다
        val h = Harness(
            responses = ArrayDeque(
                listOf(
                    PcmSttResult.Retryable(503, null, "unavailable"),
                    PcmSttResult.Retryable(503, null, "unavailable"),
                    PcmSttResult.Success("Third time works", "en")
                )
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.statuses.any { it.stage == "error" } })
        assertTrue(h.cues.none { it.isFinal })
        assertEquals(2, h.calls.size)
        assertEquals(listOf(LiveSttPolicy.LIVE_RETRY_WAIT_MS), h.delays)
        assertEquals(300L, h.delays[0])

        // 다음 청크는 정상 처리
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "Third time works" } })
        assertEquals(3, h.calls.size)
        h.engine.close()
    }

    @Test
    fun retryable5xx_thenSuccess_onQuickRetry_deliversCue() {
        val h = Harness(
            responses = ArrayDeque(
                listOf(
                    PcmSttResult.Retryable(500, null, "server error"),
                    PcmSttResult.Success("Recovered", "en")
                )
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        assertEquals("Recovered", h.cues.first { it.isFinal }.original)
        assertEquals(2, h.calls.size)
        assertEquals(listOf(300L), h.delays)
        h.engine.close()
    }

    @Test
    fun networkErrors_retryOnceAfter300ms_thenLoopContinuesToNextChunk() {
        // v0.9.7: 네트워크 오류는 300ms 짧게 한 번만 재시도하고, 실패하면 건너뛰고 다음 청크로 이어간다
        val h = Harness(
            responses = ArrayDeque(
                listOf(
                    PcmSttResult.NetworkError("timeout"),
                    PcmSttResult.NetworkError("timeout"),
                    PcmSttResult.Success("Second chunk", "en")
                )
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        // 첫 청크 2회 시도 모두 실패 → error 상태를 남기고 루프는 살아 있다
        assertTrue(awaitUntil { h.statuses.any { it.stage == "error" } })
        assertTrue(h.cues.none { it.isFinal })
        assertEquals(2, h.calls.size)
        assertEquals(listOf(300L), h.delays)

        // 다음 청크는 정상 처리되어 자막이 나온다
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "Second chunk" } })
        assertEquals(3, h.calls.size)
        assertTrue(h.engine.isActive)
        h.engine.close()
    }

    @Test
    fun fatal400_doesNotRetry_andContinuesToNextChunk() {
        val h = Harness(
            responses = ArrayDeque(
                listOf(
                    PcmSttResult.Fatal(400, "bad request"),
                    PcmSttResult.Success("After fatal", "en")
                )
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.statuses.any { it.stage == "error" } })
        assertEquals(1, h.calls.size)           // 재시도하지 않음

        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "After fatal" } })
        assertEquals(2, h.calls.size)
        assertTrue(h.delays.isEmpty())
        h.engine.close()
    }

    @Test
    fun localFallback_usedWhenGroqFails() {
        val h = Harness(
            responses = ArrayDeque(listOf(PcmSttResult.Fatal(401, "unauthorized"))),
            srcLang = "ko",
            localFallback = { _, _ -> "로컬 인식 결과" }
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        val cue = h.cues.first { it.isFinal }
        assertEquals("로컬 인식 결과", cue.original)
        assertEquals("로컬 인식 결과", cue.translated) // ko→ko 는 번역 생략
        assertTrue(h.statuses.any { it.message.contains("로컬 Whisper") })
        h.engine.close()
    }

    @Test
    fun overlapDuplicateText_removedBetweenConsecutiveChunks() {
        val h = Harness(
            responses = ArrayDeque(
                listOf(
                    PcmSttResult.Success("hello world", "en"),
                    PcmSttResult.Success("world again", "en")
                )
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "hello world" } })
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.count { it.isFinal } == 2 })
        val second = h.cues.filter { it.isFinal }[1]
        assertEquals("again", second.original)
        assertEquals("번역:again", second.translated)
        h.engine.close()
    }

    @Test
    fun fullyDuplicatedChunk_doesNotEmitAnotherCue() {
        val h = Harness(
            responses = ArrayDeque(
                listOf(
                    PcmSttResult.Success("same text here", "en"),
                    PcmSttResult.Success("same text here", "en")
                )
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.calls.size == 2 })
        Thread.sleep(250)
        assertEquals(1, h.cues.count { it.isFinal })
        assertEquals(1, h.segments.size)
        h.engine.close()
    }

    @Test
    fun hallucination_isFilteredOut() {
        val h = Harness(
            responses = ArrayDeque(listOf(PcmSttResult.Success("Thank you for watching", "en")))
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.calls.size == 1 })
        Thread.sleep(250)
        assertTrue(h.cues.isEmpty())
        assertTrue(h.segments.isEmpty())
        h.engine.close()
    }

    @Test
    fun setActiveFalse_discardsLateResult_andResumesCleanly() {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var call = 0
        val cues: MutableList<Cue> = java.util.concurrent.CopyOnWriteArrayList()
        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            apiKeyProvider = { "test-key" },
            groqTranscribe = { _, _, _ ->
                val idx = ++call
                if (idx == 1) {
                    started.complete(Unit)
                    gate.await()
                    PcmSttResult.Success("late result", "en")
                } else {
                    PcmSttResult.Success("fresh result", "en")
                }
            },
            translateFn = { text, _, _ -> "번역:$text" },
            delayFn = {},
            sentenceContextEnabled = { false }
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        runBlocking { withTimeout(2000) { started.await() } }

        // 일시정지/해제 상황: 캡처 비활성화 → 진행 중이던 결과는 폐기돼야 한다
        engine.setActive(false)
        runBlocking {
            gate.complete(Unit)
            delay(250)
        }
        assertTrue("late result must be discarded", cues.none { it.original.contains("late") })
        assertTrue(engine.pendingChunks == 0)

        // 다시 활성화하면 새 청크가 정상 처리된다
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { cues.any { it.isFinal && it.original == "fresh result" } })
        engine.close()
    }

    @Test
    fun modelIsWhisperLargeV3Turbo() {
        assertEquals("whisper-large-v3-turbo", ExoPcmSubtitleEngine.MODEL)
    }

    @Test
    fun translationIsAsync_workerDoesNotWait_andLateTranslationDoesNotOverwriteLatest() {
        val firstTranslationStarted = CompletableDeferred<Unit>()
        val releaseFirstTranslation = CompletableDeferred<Unit>()
        var sttCall = 0
        val cues: MutableList<Cue> = java.util.concurrent.CopyOnWriteArrayList()
        val segments: MutableList<SubtitlePipeline.Segment> = java.util.concurrent.CopyOnWriteArrayList()
        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            onSegment = { segments.add(it) },
            apiKeyProvider = { "test-key" },
            groqTranscribe = { _, _, _ ->
                val idx = synchronized(this) { ++sttCall }
                if (idx == 1) PcmSttResult.Success("first", "en") else PcmSttResult.Success("second", "en")
            },
            translateFn = { text, _, _ ->
                if (text == "first") {
                    firstTranslationStarted.complete(Unit)
                    releaseFirstTranslation.await()
                    "번역:first"
                } else {
                    "번역:$text"
                }
            },
            delayFn = {},
            sentenceContextEnabled = { false }
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        runBlocking { withTimeout(2000) { firstTranslationStarted.await() } }

        // 번역이 막혀 있어도 워커는 다음 청크 STT 를 바로 처리한다
        engine.pushSamples(chunkAudio())
        assertTrue("second STT must run while first translation is blocked", awaitUntil { sttCall == 2 })
        assertTrue(awaitUntil { cues.any { !it.isFinal && it.original == "second" } })

        // 이제 첫 청크 번역이 늦게 끝난다 → 최신 자막(second)을 덮어쓰면 안 된다
        runBlocking {
            releaseFirstTranslation.complete(Unit)
            delay(200)
        }
        assertTrue(awaitUntil { cues.any { it.isFinal && it.original == "second" } })
        val secondFinal = cues.first { it.isFinal && it.original == "second" }
        assertEquals("번역:second", secondFinal.translated)
        assertTrue("late translation must not overwrite latest", cues.none { it.isFinal && it.original == "first" })
        // 대본(세그먼트)에는 두 청크가 순서대로 남는다
        assertTrue(awaitUntil { segments.size == 2 })
        assertEquals("first", segments[0].original)
        assertEquals("번역:first", segments[0].translated)
        assertEquals("second", segments[1].original)
        engine.close()
    }

    @Test
    fun translationFailure_keepsOriginalTextAndStillFinalizes() {
        val h = Harness(
            responses = ArrayDeque(listOf(PcmSttResult.Success("Hello fallback", "en")))
        )
        val failingEngine = ExoPcmSubtitleEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> h.cues.add(Cue(o, t, f)) },
            onSegment = { h.segments.add(it) },
            apiKeyProvider = { "test-key" },
            groqTranscribe = { _, _, _ -> PcmSttResult.Success("Hello fallback", "en") },
            translateFn = { _, _, _ -> throw IllegalStateException("translate down") },
            delayFn = {},
            sentenceContextEnabled = { false }
        )
        failingEngine.setActive(true)
        failingEngine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        val cue = h.cues.first { it.isFinal }
        assertEquals("Hello fallback", cue.original)
        assertEquals("Hello fallback", cue.translated)
        assertEquals(1, h.segments.size)
        failingEngine.close()
    }

    // ===== v0.9.5: SenseVoice 오프라인 + Groq 자동 폴백 + VAD 힌트 =====

    @Test
    fun offlineMode_usesSenseVoiceOnly_neverCallsGroq() {
        val h = Harness(
            senseVoiceInstalled = true,
            senseVoiceTranscribe = { _, _ -> PcmSttResult.Success("안녕하세요", "ko") },
            sttMode = SttEngineMode.OFFLINE
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        val finalCue = h.cues.first { it.isFinal }
        assertEquals("안녕하세요", finalCue.original)
        assertEquals("번역:안녕하세요", finalCue.translated)
        assertEquals(1, h.offlineCalls.size)
        assertTrue("오프라인 모드에서는 Groq 를 호출하지 않는다", h.calls.isEmpty())
        assertTrue(h.statuses.any { it.message.contains("SenseVoice 오프라인") })
        h.engine.close()
    }

    @Test
    fun auto429_withSenseVoiceInstalled_fallsBackImmediatelyWithoutRetryDelay() {
        val h = Harness(
            responses = ArrayDeque(listOf(PcmSttResult.Retryable(429, 30L, "rate limited"))),
            senseVoiceInstalled = true,
            senseVoiceTranscribe = { _, _ -> PcmSttResult.Success("Offline text", "en") }
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        val cue = h.cues.first { it.isFinal }
        assertEquals("Offline text", cue.original)
        assertEquals("번역:Offline text", cue.translated)
        assertEquals(1, h.calls.size)             // 재시도하지 않음
        assertTrue(h.delays.isEmpty())            // Retry-After 대기 없이 즉시 전환
        assertEquals(1, h.offlineCalls.size)
        assertTrue(h.statuses.any { it.message.contains("SenseVoice 자동 전환") })
        h.engine.close()
    }

    @Test
    fun autoNetworkError_withSenseVoiceInstalled_fallsBackToSenseVoice() {
        val h = Harness(
            responses = ArrayDeque(listOf(PcmSttResult.NetworkError("offline"))),
            senseVoiceInstalled = true,
            senseVoiceTranscribe = { _, _ -> PcmSttResult.Success("Network offline result", "en") }
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        assertEquals("Network offline result", h.cues.first { it.isFinal }.original)
        assertEquals(1, h.calls.size)
        assertTrue(h.delays.isEmpty())
        assertEquals(1, h.offlineCalls.size)
        h.engine.close()
    }

    @Test
    fun autoGroqSuccess_doesNotInvokeSenseVoice() {
        val h = Harness(
            responses = ArrayDeque(listOf(PcmSttResult.Success("Cloud text", "en"))),
            senseVoiceInstalled = true,
            senseVoiceTranscribe = { _, _ -> PcmSttResult.Success("should not be used", "en") }
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        assertEquals("Cloud text", h.cues.first { it.isFinal }.original)
        assertTrue(h.offlineCalls.isEmpty())
        h.engine.close()
    }

    @Test
    fun offlineModeWithoutModel_fallsBackToGroq() {
        val h = Harness(
            responses = ArrayDeque(listOf(PcmSttResult.Success("Groq still works", "en"))),
            senseVoiceInstalled = false,
            senseVoiceTranscribe = { _, _ -> PcmSttResult.Success("unused", "en") },
            sttMode = SttEngineMode.OFFLINE
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        assertEquals("Groq still works", h.cues.first { it.isFinal }.original)
        assertEquals(1, h.calls.size)
        assertTrue(h.offlineCalls.isEmpty())
        h.engine.close()
    }

    @Test
    fun offlineEmptyResult_noCue_noLocalWhisper_staysListening() {
        val localCalls = Collections.synchronizedList(mutableListOf<String>())
        val h = Harness(
            senseVoiceInstalled = true,
            senseVoiceTranscribe = { _, _ -> PcmSttResult.Success("", null) },
            sttMode = SttEngineMode.OFFLINE,
            localFallback = { _, _ -> localCalls.add("called"); "should not run" }
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.offlineCalls.size == 1 })
        Thread.sleep(250)
        assertTrue(h.cues.isEmpty())
        assertTrue("오프라인 결과가 비면 로컬 Whisper 폴백을 부르지 않는다", localCalls.isEmpty())
        assertTrue(h.statuses.any { it.stage == "listening" })
        assertTrue(h.calls.isEmpty())
        h.engine.close()
    }

    @Test
    fun offlineFailure_inOfflineMode_reportsError_andContinuesToNextChunk() {
        var n = 0
        val h = Harness(
            senseVoiceInstalled = true,
            senseVoiceTranscribe = { _, _ ->
                synchronized(this) {
                    n++
                    if (n == 1) PcmSttResult.Fatal(500, "boom") else PcmSttResult.Success("Second offline", "en")
                }
            },
            sttMode = SttEngineMode.OFFLINE
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.statuses.any { it.stage == "error" } })
        assertTrue(h.cues.isEmpty())

        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "Second offline" } })
        assertTrue(h.engine.isActive)
        assertTrue(h.calls.isEmpty())
        h.engine.close()
    }

    @Test
    fun vadHintFactory_trueOnSilence_makesEngineEmitChunk() {
        val alwaysSpeech = object : SpeechHint {
            override fun onFrame(frame: FloatArray, length: Int, sampleRate: Int): Boolean = true
            override fun reset() {}
        }
        val h = Harness(
            responses = ArrayDeque(listOf(PcmSttResult.Success("heard from silence", "en"))),
            vadHintFactory = { alwaysSpeech }
        )
        h.engine.setActive(true)
        // 에너지 VAD 라면 무음으로 무시할 2.3초 묵음을 Silero 힌트가 발화로 판단 → 청크 전송
        h.engine.pushSamples(silence(2300))
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        assertEquals("heard from silence", h.cues.first { it.isFinal }.original)
        assertEquals(1, h.calls.size)
        h.engine.close()
    }

    @Test
    fun segmentTimeline_usesCapturePositionMinusChunkDuration() {
        val h = Harness(
            responses = ArrayDeque(listOf(PcmSttResult.Success("Timeline check", "en"))),
            positionMs = 20_000L
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal } })
        assertEquals(1, h.segments.size)
        // chunkAudio() = 1.1초 말 + 100ms 묵음 플러시 = 1200ms 청크
        assertEquals(20_000L - (1100L + PcmSubtitlePolicy.SILENCE_FLUSH_MS), h.segments[0].startMs)
        assertEquals(20_000L, h.segments[0].endMs)
        h.engine.close()
    }
}
