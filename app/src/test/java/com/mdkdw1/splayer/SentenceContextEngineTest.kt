package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.PcmSubtitlePolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import kotlin.math.PI
import kotlin.math.sin

/**
 * v0.9.6 문맥 이어 번역 엔진 통합 테스트(ExoPcmSubtitleEngine · LiveSttEngine).
 *
 * 검증 항목:
 * - 첫 발화는 즉시 번역·표시되고, 미완결이면 다음 발화와 합쳐 전체 문장으로 재번역된다
 * - 다음 발화 원문은 부분 자막(isFinal=false)으로 지연 없이 먼저 표시된다
 * - 시간 창 초과 / 문장 종결 부호 / 언어 변경 / 길이 상한 / OFF 토글에서는 합치지 않는다
 * - setActive(false→true) · onSeek() · reset() 시 대기 문맥을 비우고 늦은 결과를 버린다
 * - 합쳐진 세그먼트에는 mergedFromPrevious=true 가 실린다
 */
class SentenceContextEngineTest {

    private val rate = PcmSubtitlePolicy.SAMPLE_RATE

    private data class Cue(val original: String, val translated: String, val isFinal: Boolean)
    private data class Seg(val original: String, val translated: String, val merged: Boolean)

    private fun speech(ms: Int, freq: Double = 1000.0, amp: Double = 0.2): FloatArray {
        val n = PcmSubtitlePolicy.msToSamples(ms.toLong(), rate)
        return FloatArray(n) { i -> (sin(2.0 * PI * freq * i / rate) * amp).toFloat() }
    }

    private fun silence(ms: Int): FloatArray = FloatArray(PcmSubtitlePolicy.msToSamples(ms.toLong(), rate))

    private fun chunkAudio(silenceMs: Int = 220): FloatArray {
        val a = speech(1100)
        val b = silence(silenceMs)
        val out = FloatArray(a.size + b.size)
        System.arraycopy(a, 0, out, 0, a.size)
        System.arraycopy(b, 0, out, a.size, b.size)
        return out
    }

    private fun awaitUntil(timeoutMs: Long = 5000, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(10)
        }
        return cond()
    }

    // ===================== ExoPcmSubtitleEngine =====================

    private class ExoHarness(
        initialResponses: List<PcmSttResult>,
        val sentenceContextEnabled: Boolean = true,
        private val srcLang: String = "en"
    ) {
        val responses: ArrayDeque<PcmSttResult> = ArrayDeque(initialResponses)
        var now: Long = 1_000_000L
        var position: Long = 20_000L
        val calls: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        val cues: MutableList<Cue> = java.util.concurrent.CopyOnWriteArrayList()
        val segments: MutableList<SubtitlePipeline.Segment> = java.util.concurrent.CopyOnWriteArrayList()
        val translations: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { srcLang },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            onSegment = { segments.add(it) },
            apiKeyProvider = { "test-key" },
            groqTranscribe = { _, lang, _ ->
                calls.add(lang)
                synchronized(responses) {
                    if (responses.isEmpty()) PcmSttResult.NetworkError("empty-fake") else responses.removeFirst()
                }
            },
            translateFn = { text, _, _ ->
                translations.add(text)
                "번역:$text"
            },
            delayFn = {},
            clock = { now },
            positionProvider = { position },
            sentenceContextEnabled = { sentenceContextEnabled }
        )
    }

    @Test
    fun exo_mergesIncompleteSentence_andTranslatesCombinedText() {
        val h = ExoHarness(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "I went to the store and" } })
        // 첫 발화는 즉시 번역되어 먼저 화면에 표시된다(v0.9.4 반응성 유지)
        assertEquals("번역:I went to the store and", h.cues.first { it.isFinal }.translated)
        assertEquals(1, h.segments.size)
        assertFalse(h.segments[0].mergedFromPrevious)

        h.now += 1_500L
        h.position = 23_000L
        h.engine.pushSamples(chunkAudio())
        val combined = "I went to the store and bought some milk."
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == combined } })

        val mergedCue = h.cues.first { it.isFinal && it.original == combined }
        assertEquals("번역:$combined", mergedCue.translated)

        // 다음 발화 원문은 번역을 기다리지 않고 부분 자막으로 먼저 표시된다
        assertTrue(
            "부분 자막이 먼저 표시되어야 한다",
            h.cues.any { !it.isFinal && it.original == "bought some milk." && it.translated == "" }
        )
        // 두 번째 발화는 단독 번역하지 않고 합쳐진 전체 문장만 다시 번역한다
        assertEquals(listOf("I went to the store and", combined), h.translations)

        // 세그먼트: 합쳐진 결과는 직전 시작 시각을 유지하고 mergedFromPrevious=true
        assertEquals(2, h.segments.size)
        assertEquals(combined, h.segments[1].original)
        assertEquals("번역:$combined", h.segments[1].translated)
        assertTrue(h.segments[1].mergedFromPrevious)
        assertEquals(h.segments[0].startMs, h.segments[1].startMs)
        assertEquals(23_000L, h.segments[1].endMs)
        h.engine.close()
    }

    @Test
    fun exo_doesNotMergeAfterTimeWindow() {
        val h = ExoHarness(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "I went to the store and" } })

        // 4.5초 창을 1ms 넘기면 합치지 않는다
        h.now += SentenceContextPolicy.DEFAULT_WINDOW_MS + 1L
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "bought some milk." } })
        assertTrue(h.cues.none { it.original == "I went to the store and bought some milk." })
        assertEquals(2, h.segments.size)
        assertFalse(h.segments[1].mergedFromPrevious)
        assertEquals("번역:bought some milk.", h.segments[1].translated)
        h.engine.close()
    }

    @Test
    fun exo_doesNotMergeWhenPreviousSentenceCompleted() {
        val h = ExoHarness(
            listOf(
                PcmSttResult.Success("Hello world.", "en"),
                PcmSttResult.Success("How are you", "en")
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "Hello world." } })
        h.now += 1_000L
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "How are you" } })
        assertTrue(h.cues.none { it.original == "Hello world. How are you" })
        assertEquals(2, h.segments.size)
        assertFalse(h.segments[1].mergedFromPrevious)
        h.engine.close()
    }

    @Test
    fun exo_doesNotMergeWhenDetectedLanguageChanges() {
        val h = ExoHarness(
            listOf(
                PcmSttResult.Success("Hello there", "en"),
                PcmSttResult.Success("こんにちは", "ja")
            ),
            srcLang = "auto"
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "Hello there" } })
        h.now += 1_000L
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "こんにちは" } })
        assertTrue(h.cues.none { it.original.contains("Hello there こんにちは") })
        assertEquals(2, h.segments.size)
        assertFalse(h.segments[1].mergedFromPrevious)
        h.engine.close()
    }

    @Test
    fun exo_doesNotMergeWhenCombinedExceedsMaxChars() {
        val longA = "alpha ".repeat(50).trim()   // 299자
        val longB = "beta ".repeat(50).trim()    // 199자
        val h = ExoHarness(
            listOf(
                PcmSttResult.Success(longA, "en"),
                PcmSttResult.Success(longB, "en")
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == longA } })
        h.now += 1_000L
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == longB } })
        assertEquals(2, h.segments.size)
        assertFalse(h.segments[1].mergedFromPrevious)
        h.engine.close()
    }

    @Test
    fun exo_sentenceContextToggleOff_translatesEachUtteranceSeparately() {
        val h = ExoHarness(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            ),
            sentenceContextEnabled = false
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "I went to the store and" } })
        h.now += 1_000L
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "bought some milk." } })
        assertEquals(listOf("I went to the store and", "bought some milk."), h.translations)
        assertTrue(h.segments.none { it.mergedFromPrevious })
        h.engine.close()
    }

    @Test
    fun exo_removesOverlapBoundaryWhenMerging() {
        val h = ExoHarness(
            listOf(
                PcmSttResult.Success("hello world", "en"),
                PcmSttResult.Success("world again", "en")
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "hello world" } })
        h.now += 1_000L
        h.engine.pushSamples(chunkAudio())
        val combined = "hello world again"
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == combined } })
        assertTrue(h.segments[1].mergedFromPrevious)
        assertEquals(combined, h.segments[1].original)
        h.engine.close()
    }

    @Test
    fun exo_deactivateClearsPendingContext() {
        val h = ExoHarness(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "I went to the store and" } })

        h.engine.setActive(false)
        h.engine.setActive(true)
        h.now += 1_000L
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "bought some milk." } })
        assertTrue(h.cues.none { it.original == "I went to the store and bought some milk." })
        assertFalse(h.segments.last().mergedFromPrevious)
        h.engine.close()
    }

    @Test
    fun exo_onSeekClearsPendingContext() {
        val h = ExoHarness(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            )
        )
        h.engine.setActive(true)
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "I went to the store and" } })

        h.engine.onSeek()
        h.now += 1_000L
        h.engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "bought some milk." } })
        assertTrue(h.cues.none { it.original == "I went to the store and bought some milk." })
        assertFalse(h.segments.last().mergedFromPrevious)
        h.engine.close()
    }

    @Test
    fun exo_onSeekDiscardsInFlightTranslation() {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val cues: MutableList<Cue> = java.util.concurrent.CopyOnWriteArrayList()
        val segments: MutableList<SubtitlePipeline.Segment> = java.util.concurrent.CopyOnWriteArrayList()
        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            onSegment = { segments.add(it) },
            apiKeyProvider = { "test-key" },
            groqTranscribe = { _, _, _ -> PcmSttResult.Success("Late sentence", "en") },
            translateFn = { text, _, _ ->
                started.complete(Unit)
                gate.await()
                "번역:$text"
            },
            delayFn = {},
            sentenceContextEnabled = { true }
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        runBlocking { withTimeout(3000) { started.await() } }
        // 시크 → 시크 전 오디오의 늦은 번역은 새 위치 자막을 덮지 않는다
        engine.onSeek()
        runBlocking {
            gate.complete(Unit)
            delay(300)
        }
        assertTrue("시크 전 늦은 번역은 최종 자막으로 나오면 안 된다", cues.none { it.isFinal })
        assertTrue(segments.isEmpty())
        engine.close()
    }

    // ===================== LiveSttEngine =====================

    private class LiveHarness(
        initialResponses: List<PcmSttResult>,
        val sentenceContextEnabled: Boolean = true
    ) {
        val responses: ArrayDeque<PcmSttResult> = ArrayDeque(initialResponses)
        var now: Long = 1_000_000L
        val calls: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        val cues: MutableList<Cue> = java.util.concurrent.CopyOnWriteArrayList()
        val segments: MutableList<Seg> = java.util.concurrent.CopyOnWriteArrayList()
        val translations: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

        val engine = LiveSttEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            onSegment = { o, t, m -> segments.add(Seg(o, t, m)) },
            sentenceContextEnabled = { sentenceContextEnabled },
            translateFn = { text, _, _ ->
                translations.add(text)
                "번역:$text"
            },
            clock = { now },
            groqTranscribe = { _, lang, _ ->
                calls.add(lang)
                synchronized(responses) {
                    if (responses.isEmpty()) PcmSttResult.NetworkError("empty-fake") else responses.removeFirst()
                }
            },
            apiKeyProvider = { "test-key" }
        )
    }

    @Test
    fun live_mergesIncompleteSentence_andTranslatesCombinedText() {
        SpeedCorrection.update(1.0f)
        val h = LiveHarness(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            )
        )
        h.engine.pushSamples(chunkAudio(300), rate)
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "I went to the store and" } })
        assertEquals(1, h.segments.size)
        assertFalse(h.segments[0].merged)

        h.now += 1_200L
        h.engine.pushSamples(chunkAudio(300), rate)
        val combined = "I went to the store and bought some milk."
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == combined } })

        assertEquals("번역:$combined", h.cues.first { it.isFinal && it.original == combined }.translated)
        // 다음 발화 원문은 부분 자막으로 먼저 표시된다
        assertTrue(h.cues.any { !it.isFinal && it.original == "bought some milk." && it.translated == "" })
        assertEquals(listOf("I went to the store and", combined), h.translations)
        assertEquals(2, h.segments.size)
        assertEquals(combined, h.segments[1].original)
        assertTrue(h.segments[1].merged)
        h.engine.close()
    }

    @Test
    fun live_resetClearsPendingContext() {
        SpeedCorrection.update(1.0f)
        val h = LiveHarness(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            )
        )
        h.engine.pushSamples(chunkAudio(300), rate)
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "I went to the store and" } })

        h.engine.reset()
        h.now += 1_000L
        h.engine.pushSamples(chunkAudio(300), rate)
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "bought some milk." } })
        assertTrue(h.cues.none { it.original == "I went to the store and bought some milk." })
        assertFalse(h.segments.last().merged)
        h.engine.close()
    }

    @Test
    fun live_sentenceContextToggleOff_translatesEachUtteranceSeparately() {
        SpeedCorrection.update(1.0f)
        val h = LiveHarness(
            listOf(
                PcmSttResult.Success("I went to the store and", "en"),
                PcmSttResult.Success("bought some milk.", "en")
            ),
            sentenceContextEnabled = false
        )
        h.engine.pushSamples(chunkAudio(300), rate)
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "I went to the store and" } })
        h.now += 1_000L
        h.engine.pushSamples(chunkAudio(300), rate)
        assertTrue(awaitUntil { h.cues.any { it.isFinal && it.original == "bought some milk." } })
        assertEquals(listOf("I went to the store and", "bought some milk."), h.translations)
        assertTrue(h.segments.none { it.merged })
        h.engine.close()
    }
}
