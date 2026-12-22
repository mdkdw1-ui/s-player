package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.PcmSubtitlePolicy
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.sin

/**
 * v0.9.9: 실시간 자막 엔진(ExoPcmSubtitleEngine · LiveSttEngine) 하이브리드 2단계 연결 테스트.
 *
 * - 로컬 1차(onFirstPass)가 즉시 표시되고, 2차(Edge/Google)가 유의미하게 다를 때만 같은 줄을 제자리 교체
 * - 다음 발화가 시작되거나 시크(onSeek/reset)되면 늦은 2차 결과는 폐기되어 최신 자막을 덮지 않는다
 * - 교체 시 세그먼트/대본에는 mergedFromPrevious=true 로 직전 줄을 교체한다
 */
class HybridEngineIntegrationTest {

    private val rate = PcmSubtitlePolicy.SAMPLE_RATE

    private data class Cue(val original: String, val translated: String, val isFinal: Boolean)
    private data class Seg(val original: String, val translated: String, val merged: Boolean)

    private fun speech(ms: Int, freq: Double = 1000.0, amp: Double = 0.2): FloatArray {
        val n = PcmSubtitlePolicy.msToSamples(ms.toLong(), rate)
        return FloatArray(n) { i -> (sin(2.0 * PI * freq * i / rate) * amp).toFloat() }
    }

    private fun silence(ms: Int): FloatArray = FloatArray(PcmSubtitlePolicy.msToSamples(ms.toLong(), rate))

    private fun chunkAudio(): FloatArray {
        val a = speech(1100)
        val b = silence(220)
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

    private fun runner(
        localReady: Boolean = true,
        gate: CompletableDeferred<Unit>? = null,
        edgeResult: (suspend (String) -> String?)? = null
    ): HybridTranslationRunner = HybridTranslationRunner(
        localTranslate = { text: String, _: String, _: String -> "로컬:$text" },
        localReady = { _, _ -> localReady },
        requestLocalDownload = { _, _ -> },
        edgeTranslate = { text: String, _: String, _: String ->
            if (edgeResult != null) edgeResult(text) else {
                gate?.await()
                "정제:$text"
            }
        },
        edgeCircuitOpen = { false },
        googleTranslate = { _, _: String, _: String -> "" },
        texTraTranslate = { _, _: String, _: String -> null },
        texTraAvailable = { false },
        cache = TranslationCache(),
        secondPassTimeoutMs = 3_200L
    )

    private fun exoEngine(
        runner: HybridTranslationRunner,
        responses: ArrayDeque<PcmSttResult>,
        cues: MutableList<Cue>,
        segments: MutableList<SubtitlePipeline.Segment>,
        mode: TranslationMode = TranslationMode.HYBRID
    ): ExoPcmSubtitleEngine = ExoPcmSubtitleEngine(
        sourceLangCode = { "en" },
        targetLangCode = { "ko" },
        onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
        onSegment = { segments.add(it) },
        apiKeyProvider = { "test-key" },
        groqTranscribe = { _, _, _ ->
            synchronized(responses) {
                if (responses.isEmpty()) PcmSttResult.NetworkError("empty-fake") else responses.removeFirst()
            }
        },
        delayFn = {},
        sentenceContextEnabled = { false },
        hybridRunner = runner,
        translationModeProvider = { mode }
    )

    @Test
    fun exo_hybrid_firstPassShown_thenRefinedInPlace() {
        val gate = CompletableDeferred<Unit>()
        val cues = CopyOnWriteArrayList<Cue>()
        val segments = CopyOnWriteArrayList<SubtitlePipeline.Segment>()
        val engine = exoEngine(
            runner(gate = gate),
            ArrayDeque(listOf(PcmSttResult.Success("Hello world.", "en"))),
            cues,
            segments
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())

        // 로컬 1차가 온라인 2차를 기다리지 않고 즉시 표시된다
        assertTrue(awaitUntil { cues.any { it.isFinal && it.translated == "로컬:Hello world." } })
        assertTrue("1차 결과가 부분 표시되어야 한다", cues.any { !it.isFinal && it.translated == "로컬:Hello world." })
        assertTrue(cues.none { it.translated.startsWith("정제:") })

        // 2차(Edge) 도착 → 같은 줄을 고품질 번역으로 제자리 교체
        gate.complete(Unit)
        assertTrue(awaitUntil { cues.any { it.isFinal && it.translated == "정제:Hello world." } })

        // 세그먼트: 1차 줄을 같은 시작 시각으로 교체(mergedFromPrevious=true)
        assertTrue(awaitUntil { segments.size >= 2 })
        val refined = segments.last { it.translated == "정제:Hello world." }
        assertTrue(refined.mergedFromPrevious)
        assertEquals("Hello world.", refined.original)
        engine.close()
    }

    @Test
    fun exo_hybrid_lateRefine_isDroppedAfterNextUtterance() {
        val gate = CompletableDeferred<Unit>()
        val cues = CopyOnWriteArrayList<Cue>()
        val segments = CopyOnWriteArrayList<SubtitlePipeline.Segment>()
        val runner = runner(edgeResult = { text ->
            if (text == "First line.") {
                gate.await()
                "정제:$text"
            } else {
                null
            }
        })
        val engine = exoEngine(
            runner,
            ArrayDeque(
                listOf(
                    PcmSttResult.Success("First line.", "en"),
                    PcmSttResult.Success("Second line.", "en")
                )
            ),
            cues,
            segments
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { cues.any { it.isFinal && it.translated == "로컬:First line." } })

        // 다음 발화가 최신이 된 뒤에야 첫 발화의 2차 결과가 도착
        engine.pushSamples(chunkAudio())
        assertTrue(
            awaitUntil {
                cues.any { it.isFinal && it.original == "Second line." && it.translated == "로컬:Second line." }
            }
        )
        gate.complete(Unit)
        Thread.sleep(300)

        assertTrue("늦은 2차 결과는 폐기되어야 한다", cues.none { it.translated.contains("정제:First line.") })
        assertEquals("Second line.", cues.last().original)
        assertEquals("로컬:Second line.", cues.last().translated)
        assertTrue(segments.none { it.translated.startsWith("정제:") })
        engine.close()
    }

    @Test
    fun exo_hybrid_onSeek_discardsInFlightRefinement() {
        val gate = CompletableDeferred<Unit>()
        val cues = CopyOnWriteArrayList<Cue>()
        val segments = CopyOnWriteArrayList<SubtitlePipeline.Segment>()
        val engine = exoEngine(
            runner(gate = gate),
            ArrayDeque(listOf(PcmSttResult.Success("Hello world.", "en"))),
            cues,
            segments
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { cues.any { it.isFinal && it.translated == "로컬:Hello world." } })

        engine.onSeek()
        gate.complete(Unit)
        Thread.sleep(300)

        assertTrue("시크 후 늦은 2차 교체는 폐기", cues.none { it.translated.startsWith("정제:") })
        assertTrue(segments.none { it.translated.startsWith("정제:") })
        engine.close()
    }

    @Test
    fun exo_hybrid_onlineFails_keepsLocalFirstPass() {
        val cues = CopyOnWriteArrayList<Cue>()
        val segments = CopyOnWriteArrayList<SubtitlePipeline.Segment>()
        val runner = runner(edgeResult = { null })
        val engine = exoEngine(
            runner,
            ArrayDeque(listOf(PcmSttResult.Success("Hello world.", "en"))),
            cues,
            segments
        )
        engine.setActive(true)
        engine.pushSamples(chunkAudio())
        assertTrue(awaitUntil { cues.any { it.isFinal && it.translated == "로컬:Hello world." } })
        Thread.sleep(300)
        // 실패 시 1차를 유지하고 빈 자막/깜박임 없음
        assertEquals("로컬:Hello world.", cues.last().translated)
        assertTrue(cues.none { it.translated.isBlank() && it.original.isNotBlank() && it.isFinal })
        engine.close()
    }

    @Test
    fun live_hybrid_firstPassShown_thenRefinedInPlace() {
        SpeedCorrection.update(1.0f)
        val gate = CompletableDeferred<Unit>()
        val cues = CopyOnWriteArrayList<Cue>()
        val segments = CopyOnWriteArrayList<Seg>()
        val responses = ArrayDeque(listOf(PcmSttResult.Success("Hello world.", "en")))
        val engine = LiveSttEngine(
            sourceLangCode = { "en" },
            targetLangCode = { "ko" },
            onResult = { o, t, f -> cues.add(Cue(o, t, f)) },
            senseVoiceInstalled = { false },
            onSegment = { o, t, m -> segments.add(Seg(o, t, m)) },
            sentenceContextEnabled = { false },
            groqTranscribe = { _, _, _ ->
                synchronized(responses) {
                    if (responses.isEmpty()) PcmSttResult.NetworkError("empty-fake") else responses.removeFirst()
                }
            },
            apiKeyProvider = { "test-key" },
            hybridRunner = runner(gate = gate),
            translationModeProvider = { TranslationMode.HYBRID }
        )
        engine.pushSamples(chunkAudio(), rate)
        assertTrue(awaitUntil { cues.any { it.isFinal && it.translated == "로컬:Hello world." } })
        assertTrue(cues.none { it.translated.startsWith("정제:") })

        gate.complete(Unit)
        assertTrue(awaitUntil { cues.any { it.isFinal && it.translated == "정제:Hello world." } })
        assertTrue(awaitUntil { segments.any { it.translated == "정제:Hello world." && it.merged } })
        engine.close()
    }
}
