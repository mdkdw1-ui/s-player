package com.mdkdw1.splayer

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.9: 하이브리드 번역 러너 테스트(네트워크/ML Kit 없는 가짜 백엔드).
 */
class HybridTranslationRunnerTest {

    private class Harness(
        var localReady: Boolean = true,
        var localResult: String? = "로컬번역",
        var edgeResult: String? = "엣지번역",
        var googleResult: String = "구글번역",
        var texTraResult: String? = "텍스트라번역",
        var texTraAvailable: Boolean = false,
        var edgeOpen: Boolean = false,
        var localDelayMs: Long = 0L,
        var edgeDelayMs: Long = 0L,
        var localCostMs: Long = 0L,
        var edgeCostMs: Long = 0L,
        val cache: TranslationCache = TranslationCache(),
        val secondPassTimeoutMs: Long = HybridTranslationPolicy.SECOND_PASS_TIMEOUT_MS
    ) {
        var now = 0L
        val calls: MutableList<String> = mutableListOf()
        val downloads: MutableList<String> = mutableListOf()

        val runner: HybridTranslationRunner = HybridTranslationRunner(
            localTranslate = { _: String, _: String, _: String ->
                calls.add("local")
                if (localDelayMs > 0) delay(localDelayMs)
                now += localCostMs
                localResult
            },
            localReady = { _, _ -> localReady },
            requestLocalDownload = { source, target -> downloads.add("$source>$target") },
            edgeTranslate = { _: String, _: String, _: String ->
                calls.add("edge")
                if (edgeDelayMs > 0) delay(edgeDelayMs)
                now += edgeCostMs
                edgeResult
            },
            edgeCircuitOpen = { edgeOpen },
            googleTranslate = { _: String, _: String, _: String ->
                calls.add("google")
                googleResult
            },
            texTraTranslate = { _: String, _: String, _: String ->
                calls.add("textra")
                texTraResult
            },
            texTraAvailable = { texTraAvailable },
            cache = cache,
            secondPassTimeoutMs = secondPassTimeoutMs,
            clock = { now }
        )
    }

    @Test
    fun hybrid_localFirstThenEdgeRefines_andCachesResult() = runBlocking {
        val h = Harness(localCostMs = 50L, edgeCostMs = 120L)
        val firstPasses = mutableListOf<String>()
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID) { firstPasses.add(it) }

        assertTrue(first.fromLocal)
        assertEquals("로컬번역", first.text)
        assertEquals(50L, first.localFirstMs)
        assertTrue(first.needsSecondPass)
        assertEquals(listOf("로컬번역"), firstPasses)
        assertEquals(listOf("local"), h.calls)

        val ref = h.runner.refine("こんにちは", "ko", "ja", first.text)
        assertEquals("엣지번역", ref.translated)
        assertEquals("Edge", ref.engineLabel)
        assertEquals(120L, ref.elapsedMs)
        assertTrue(ref.refined)
        assertEquals("엣지번역", h.cache.get(TranslationCache.key("こんにちは", "ko", "ja")))

        // 같은 문장 반복 → 캐시 히트로 1차 생략, 0ms 고품질 반환
        val second = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID)
        assertTrue(second.cached)
        assertEquals("엣지번역", second.text)
        assertEquals("캐시", second.engineLabel)
        assertEquals(0L, second.onlineMs)
        assertEquals("캐시 히트도 추가 호출 없음", listOf("local", "edge"), h.calls)
    }

    @Test
    fun hybrid_edgeFails_fallsBackToGoogleForRefinement() = runBlocking {
        val h = Harness(edgeResult = null, googleResult = "구글정제")
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID)
        val ref = h.runner.refine("こんにちは", "ko", "ja", first.text)
        assertEquals("구글정제", ref.translated)
        assertEquals("Google", ref.engineLabel)
        assertTrue(ref.refined)
        assertEquals(listOf("local", "edge", "google"), h.calls)
    }

    @Test
    fun hybrid_onlineFails_keepsFirstPass() = runBlocking {
        val h = Harness(edgeResult = null, googleResult = "")
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID)
        val ref = h.runner.refine("こんにちは", "ko", "ja", first.text)
        assertNull(ref.translated)
        assertFalse(ref.refined)
        assertEquals("로컬번역", first.text)
    }

    @Test
    fun hybrid_secondPassTimeout_keepsFirstPass() = runBlocking {
        val h = Harness(edgeDelayMs = 500L, secondPassTimeoutMs = 40L)
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID)
        val started = System.currentTimeMillis()
        val ref = h.runner.refine("こんにちは", "ko", "ja", first.text)
        val wall = System.currentTimeMillis() - started
        assertNull(ref.translated)
        assertFalse(ref.refined)
        assertTrue("2차 타임아웃이 빨리 끊어야 한다 (${wall}ms)", wall < 1_000L)
    }

    @Test
    fun hybrid_localNotReady_requestsBackgroundDownload_andUsesSingleOnlinePass() = runBlocking {
        val h = Harness(localReady = false)
        var firstPassCalled = false
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID) { firstPassCalled = true }
        assertFalse(first.fromLocal)
        assertEquals("엣지번역", first.text)
        assertEquals("Edge", first.engineLabel)
        assertFalse(first.needsSecondPass)
        assertEquals(-1L, first.localFirstMs)
        assertFalse(firstPassCalled)
        assertEquals(listOf("ja>ko"), h.downloads)
        assertEquals(listOf("edge"), h.calls)
    }

    @Test
    fun onlineMode_withTexTra_usesTexTraFirstWithoutLocal() = runBlocking {
        val h = Harness(texTraAvailable = true)
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.ONLINE)
        assertEquals("텍스트라번역", first.text)
        assertEquals("TexTra", first.engineLabel)
        assertFalse(first.fromLocal)
        assertEquals(listOf("textra"), h.calls)
        assertTrue("ONLINE 모드에서는 모델 다운로드를 트리거하지 않는다", h.downloads.isEmpty())
    }

    @Test
    fun onlineMode_edgeCircuitOpen_goesGoogleDirectly() = runBlocking {
        val h = Harness(edgeOpen = true)
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.ONLINE)
        assertEquals("구글번역", first.text)
        assertEquals("Google", first.engineLabel)
        assertEquals(listOf("google"), h.calls)
    }

    @Test
    fun localMode_usesLocalOnly_noOnlineSecondPass() = runBlocking {
        val h = Harness()
        val firstPasses = mutableListOf<String>()
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.LOCAL) { firstPasses.add(it) }
        assertTrue(first.fromLocal)
        assertEquals("로컬번역", first.text)
        assertEquals("로컬", first.engineLabel)
        assertFalse(first.needsSecondPass)
        assertEquals(listOf("로컬번역"), firstPasses)
        assertEquals(listOf("local"), h.calls)
    }

    @Test
    fun localMode_notReady_fallsBackToOnlineAndRequestsDownload() = runBlocking {
        val h = Harness(localReady = false)
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.LOCAL)
        assertFalse(first.fromLocal)
        assertEquals("엣지번역", first.text)
        assertEquals(listOf("ja>ko"), h.downloads)
        assertEquals(listOf("edge"), h.calls)
    }

    @Test
    fun localMode_localFails_fallsBackToOnline() = runBlocking {
        val h = Harness(localResult = null)
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.LOCAL)
        assertFalse(first.fromLocal)
        assertEquals("엣지번역", first.text)
        assertEquals("Edge", first.engineLabel)
        assertEquals(listOf("local", "edge"), h.calls)
    }

    @Test
    fun identicalRefinement_isNotReplaced() = runBlocking {
        val h = Harness(edgeResult = "로컬번역.")
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID)
        val ref = h.runner.refine("こんにちは", "ko", "ja", first.text)
        assertFalse(ref.refined)
        assertEquals("로컬번역.", ref.translated)
    }

    @Test
    fun cacheHit_skipsFirstPassEntirely() = runBlocking {
        val cache = TranslationCache()
        cache.put(TranslationCache.key("こんにちは", "ko", "ja"), "캐시번역")
        val h = Harness(cache = cache)
        var firstPassCalled = false
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID) { firstPassCalled = true }
        assertTrue(first.cached)
        assertEquals("캐시번역", first.text)
        assertFalse(firstPassCalled)
        assertTrue(h.calls.isEmpty())
        assertEquals(-1L, first.localFirstMs)
    }

    @Test
    fun noLocalAndAllOnlineFail_returnsOriginalText() = runBlocking {
        val h = Harness(localReady = false, edgeResult = null, googleResult = "")
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID)
        assertEquals("こんにちは", first.text)
        assertFalse(first.needsSecondPass)
    }

    @Test
    fun hybrid_secondPass_edgeCircuitOpen_usesGoogleOnly() = runBlocking {
        val h = Harness(edgeOpen = true, googleResult = "구글정제")
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.HYBRID)
        val ref = h.runner.refine("こんにちは", "ko", "ja", first.text)
        assertEquals("구글정제", ref.translated)
        assertEquals("Google", ref.engineLabel)
        assertEquals(listOf("local", "google"), h.calls)
    }
}
