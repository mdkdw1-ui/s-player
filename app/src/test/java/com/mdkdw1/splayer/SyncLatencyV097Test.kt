package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.PcmSubtitleChunker
import com.mdkdw1.splayer.audio.PcmSubtitlePolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.sin

/**
 * v0.9.7 실시간 자막 싱크 지연 최적화 검증.
 *
 * - 묵음 플러시 180→120ms, 최소 청크 1000→800ms, 최대 청크 2200→2000ms, hangover 40→20ms 로
 *   청크 전송 시점이 v0.9.6 보다 빨라졌는지 수치로 확인한다.
 * - Groq 429 실패 시 대기(1s/2s 또는 Retry-After 최대 15s) 없이 바로 다음 청크로 넘어가는지.
 * - 번역이 응답 없이 멈춰도 [PcmSubtitlePolicy.TRANSLATION_TIMEOUT_MS] 안에 원문을 유지하고
 *   다음 자막이 줄을 서지 않는지.
 * - 문맥 이어 번역(SentenceContext)의 두 번째 발화가 추가 번역 호출·추가 대기 없이
 *   한 번의 번역 호출로 끝나는지.
 */
class SyncLatencyV097Test {

    private val rate = PcmSubtitlePolicy.SAMPLE_RATE

    private data class Cue(val original: String, val translated: String, val isFinal: Boolean)

    private fun speech(ms: Int, freq: Double = 1000.0, amp: Double = 0.2): FloatArray {
        val n = PcmSubtitlePolicy.msToSamples(ms.toLong(), rate)
        return FloatArray(n) { i -> (sin(2.0 * PI * freq * i / rate) * amp).toFloat() }
    }

    private fun silence(ms: Int): FloatArray = FloatArray(PcmSubtitlePolicy.msToSamples(ms.toLong(), rate))

    private fun concat(vararg parts: FloatArray): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var off = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, off, p.size)
            off += p.size
        }
        return out
    }

    /** 1.1초 말 + 0.22초 묵음 → v0.9.7 정책에서 정확히 하나의 청크(1220ms). */
    private fun chunkAudio(): FloatArray = concat(speech(1100), silence(220))

    private fun awaitUntil(timeoutMs: Long = 5000, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(10)
        }
        return cond()
    }

    // ===== 1) 청킹 시점 수치 비교 (v0.9.6 → v0.9.7) =====

    @Test
    fun silenceFlush_is120ms_soChunkIs60msFasterThanV096() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(concat(speech(1100), silence(400)))
        assertEquals(1, chunks.size)
        // v0.9.6: 1100 + 180 = 1280ms → v0.9.7: 1100 + 120 = 1220ms
        assertEquals(1220L, chunks[0].durationMs)
        assertEquals(60L, 1280L - chunks[0].durationMs)
    }

    @Test
    fun shortUtterance_flushesAt800msInsteadOf1000ms() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(concat(speech(500), silence(3000)))
        assertEquals(1, chunks.size)
        // v0.9.6: 최소 1.0초까지 대기 → v0.9.7: 0.8초에서 전송 (200ms 단축)
        assertEquals(800L, chunks[0].durationMs)
        assertEquals(200L, 1000L - chunks[0].durationMs)
        assertEquals(500L, chunks[0].speechMs)
    }

    @Test
    fun continuousSpeech_firstChunkAt2000msInsteadOf2200ms() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(speech(6000))
        assertTrue(chunks.isNotEmpty())
        // v0.9.6: 2200ms → v0.9.7: 2000ms (첫 자막 200ms 단축)
        assertEquals(2000L, chunks[0].durationMs)
        assertEquals(200L, 2200L - chunks[0].durationMs)
        // 두 번째 청크도 2000ms+오버랩 250ms
        assertEquals(2250L, chunks[1].durationMs)
    }

    // ===== 2) Groq 429 는 대기 없이 다음 청크로 =====

    @Test
    fun engine_429_failsFast_andNextChunkIsRecognizedWithoutDelay() {
        val responses = ArrayDeque(
            listOf(
                PcmSttResult.Retryable(429, 9L, "rate limited"),
                PcmSttResult.Success("Second sentence", "en")
            )
        )
        val cues = CopyOnWriteArrayList<Cue>()
        val delays = CopyOnWriteArrayList<Long>()
        val statuses = CopyOnWriteArrayList<String>()
        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            onStatus = { stage, _ -> statuses.add(stage) },
            apiKeyProvider = { "test-key" },
            groqTranscribe = { _, _, _ ->
                synchronized(responses) { responses.removeFirst() }
            },
            translateFn = { text, _, _ -> "번역:$text" },
            delayFn = { delays.add(it) },
            sentenceContextEnabled = { false }
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        // 첫 청크 429 → error 상태로 빠르게 넘어가고 자막은 없다
        assertTrue(awaitUntil { statuses.contains("error") })
        assertTrue("429 로 대기하지 않아야 한다: $delays", delays.isEmpty())
        assertTrue(cues.none { it.isFinal })

        // 다음 청크(STT 성공)는 바로 인식·번역되어 표시된다
        engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { cues.any { it.isFinal && it.original == "Second sentence" } })
        assertTrue("429 로 대기하지 않아야 한다: $delays", delays.isEmpty())
        assertEquals("Second sentence", cues.first { it.isFinal }.original)
        assertEquals("번역:Second sentence", cues.first { it.isFinal }.translated)
        engine.close()
    }

    // ===== 3) 번역 무응답 타임아웃 =====

    @Test
    fun engine_translationTimeout_keepsOriginal_andNextCueIsNotBlocked() {
        val cues = CopyOnWriteArrayList<Cue>()
        val segments = CopyOnWriteArrayList<SubtitlePipeline.Segment>()
        val translations = CopyOnWriteArrayList<String>()
        var stt = 0
        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            onSegment = { segments.add(it) },
            apiKeyProvider = { "test-key" },
            groqTranscribe = { _, _, _ ->
                val n = synchronized(this) { ++stt }
                if (n == 1) PcmSttResult.Success("first", "en") else PcmSttResult.Success("second", "en")
            },
            translateFn = { text, _, _ ->
                translations.add(text)
                // 첫 번역은 영원히 응답하지 않는다(번역 서비스 멈춤 시나리오)
                if (text == "first") awaitCancellation() else "번역:$text"
            },
            delayFn = {},
            sentenceContextEnabled = { false },
            translationTimeoutMs = 150L
        )
        engine.setActive(true)
        val t0 = System.currentTimeMillis()
        engine.pushSamples(chunkAudio())
        // 150ms 타임아웃 뒤 원문 유지로 final 이 온다(30초 blocking 호출에 막히지 않는다)
        assertTrue(awaitUntil(3000) { cues.any { it.isFinal && it.original == "first" } })
        val firstFinal = cues.first { it.isFinal && it.original == "first" }
        assertEquals("first", firstFinal.translated)
        assertTrue("타임아웃은 빨리 돌아와야 한다", System.currentTimeMillis() - t0 < 2500L)

        // 다음 발화의 번역은 멈춘 첫 번역 때문에 줄을 서지 않고 정상 표시된다
        engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil(3000) { cues.any { it.isFinal && it.original == "second" } })
        assertEquals("번역:second", cues.first { it.isFinal && it.original == "second" }.translated)
        assertTrue(awaitUntil(2000) { segments.size == 2 })
        engine.close()
    }

    // ===== 4) 문맥 이어 번역: 두 번째 발화가 추가 호출·추가 대기 없이 한 번에 =====

    @Test
    fun engine_sentenceContext_secondUtterance_singleTranslationCall_noExtraRoundtrip() {
        val responses = ArrayDeque(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            )
        )
        val events = CopyOnWriteArrayList<String>()
        val cues = CopyOnWriteArrayList<Cue>()
        var now = 1_000_000L
        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f ->
                cues.add(Cue(o, t, f))
                events.add("cue:${if (f) "final" else "partial"}:$o")
            },
            apiKeyProvider = { "test-key" },
            positionProvider = { 20_000L },
            groqTranscribe = { _, _, _ ->
                events.add("stt")
                synchronized(responses) { responses.removeFirst() }
            },
            translateFn = { text, _, _ ->
                events.add("translate:$text")
                "번역:$text"
            },
            delayFn = {},
            clock = { now },
            sentenceContextEnabled = { true }
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { cues.any { it.isFinal && it.original == "I went to the store and" } })

        now += 1_500L
        engine.pushSamples(chunkAudio())
        val combined = "I went to the store and bought some milk."
        assertTrue(awaitUntil { cues.any { it.isFinal && it.original == combined } })

        // 두 발화 전체에서 번역 호출은 정확히 2회(① 첫 발화 단독, ② 두 번째 발화는 합친 문장 1회)
        val translateEvents = events.filter { it.startsWith("translate:") }
        assertEquals(
            listOf("translate:I went to the store and", "translate:$combined"),
            translateEvents
        )
        // 첫 발화 번역은 두 번째 발화 STT 전에, 두 번째 발화 번역은 부분 자막 직후에 시작됐다(추가 대기 없음)
        assertTrue(events.indexOf("translate:I went to the store and") < events.lastIndexOf("stt"))
        val secondPartial = events.indexOf("cue:partial:bought some milk.")
        val secondTranslate = events.indexOf("translate:$combined")
        val secondFinal = events.indexOf("cue:final:$combined")
        assertTrue("두 번째 부분 자막이 먼저 떠야 한다: $events", secondPartial >= 0 && secondPartial < secondTranslate)
        assertTrue("합쳐진 최종 자막이 두 번째 번역 뒤에 와야 한다: $events", secondTranslate < secondFinal)
        // 두 번째 발화 구간(부분 자막 → 최종 자막)에서 번역 호출은 딱 1번뿐이다
        assertEquals(1, events.subList(secondPartial, secondFinal).count { it.startsWith("translate:") })
        engine.close()
    }

    // ===== 5) 문맥 저장소: 늦게 끝난 오래된 발화가 최신 문맥을 덮어쓰지 않음 =====

    @Test
    fun sentenceContextTracker_ignoresOlderSeqOverwrite() {
        val tracker = SentenceContextTracker()
        tracker.rememberCompleted("latest incomplete", "en", seq = 5L, generation = 1, arrivedAtMs = 1000L, startMs = 0L, endMs = 10L)
        // 더 오래된 발화가 늦게 도착해도 최신 문맥(seq=5)은 유지된다
        tracker.rememberCompleted("older incomplete", "en", seq = 3L, generation = 1, arrivedAtMs = 900L, startMs = 0L, endMs = 5L)
        assertEquals(5L, tracker.snapshot()?.seq)
        assertEquals("latest incomplete", tracker.snapshot()?.text)
        // 새 sequence 는 정상 반영된다
        tracker.rememberCompleted("newer incomplete", "en", seq = 6L, generation = 1, arrivedAtMs = 2000L, startMs = 0L, endMs = 20L)
        assertEquals(6L, tracker.snapshot()?.seq)
        tracker.clear()
    }

    // ===== 6) 병합 대기 문맥의 시간 창은 그대로(정확도 유지) =====

    @Test
    fun sentenceContext_policyDefaultsUnchanged_forQuality() {
        assertEquals(4_500L, SentenceContextPolicy.DEFAULT_WINDOW_MS)
        assertEquals(320, SentenceContextPolicy.DEFAULT_MAX_COMBINED_CHARS)
        // 오버랩은 정확도 보호를 위해 종전 250ms 유지
        assertEquals(250L, PcmSubtitlePolicy.OVERLAP_MS)
        // 실시간 번역 타임아웃 기본값
        assertEquals(3_200L, PcmSubtitlePolicy.TRANSLATION_TIMEOUT_MS)
    }

    // ===== 7) 합쳐진 번역이 지연돼도(블로킹) 다음 발화의 부분 자막은 즉시 뜬다 =====

    @Test
    fun engine_mergedTranslationStillRunning_secondPartialShownImmediately() {
        val firstTranslateStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val responses = ArrayDeque(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            )
        )
        val cues = CopyOnWriteArrayList<Cue>()
        var now = 2_000_000L
        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            apiKeyProvider = { "test-key" },
            positionProvider = { 20_000L },
            groqTranscribe = { _, _, _ -> synchronized(responses) { responses.removeFirst() } },
            translateFn = { text, _, _ ->
                if (text == "I went to the store and") {
                    firstTranslateStarted.complete(Unit)
                    release.await()
                }
                "번역:$text"
            },
            delayFn = {},
            clock = { now },
            sentenceContextEnabled = { true }
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { firstTranslateStarted.isCompleted })

        // 첫 발화 번역이 아직 막혀 있어도 두 번째 발화 STT → 원문 부분 자막은 바로 표시된다
        now += 1_200L
        engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { cues.any { !it.isFinal && it.original == "bought some milk." } })
        assertTrue(cues.first { !it.isFinal && it.original == "bought some milk." }.translated.isEmpty())

        release.complete(Unit)
        val combined = "I went to the store and bought some milk."
        assertTrue(awaitUntil { cues.any { it.isFinal && it.original == combined } })
        engine.close()
    }
}
