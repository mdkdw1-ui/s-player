package com.mdkdw1.splayer

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.11 업그레이드 단위 테스트 — 디자인 토큰·터치 영역·번역 캐시 통계·
 * 온라인 실패 → 로컬 폴백·번역 상태 라벨.
 */
class V0911UpgradeTest {

    // ===== UiStyle v0.9.11 토큰 =====

    @Test
    fun subtitlePanelGradient_topBrighterThanBottom_andAlphaApplied() {
        val full = UiStyle.cinemaSubtitleGradient(210)
        assertEquals(2, full.size)
        assertTrue(UiStyle.relativeLuminance(full[0]) > UiStyle.relativeLuminance(full[1]))
        assertEquals(210, UiStyle.alphaOf(full[0]))
        assertEquals(210, UiStyle.alphaOf(full[1]))
    }

    @Test
    fun textColors_remainReadableOnNewSubtitlePanel() {
        for (bg in listOf(UiStyle.SUBTITLE_PANEL_TOP, UiStyle.SUBTITLE_PANEL_BOTTOM)) {
            assertTrue(UiStyle.meetsWcagAAA(UiStyle.TEXT_PRIMARY, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_SECONDARY, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_TERTIARY, bg))
            assertTrue(UiStyle.meetsWcagAAA(UiStyle.floatingTranslatedColor(true), bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.floatingOriginalColor(), bg))
        }
    }

    @Test
    fun subtitlePanelBorderStops_fadeDownwards() {
        val stops = UiStyle.subtitlePanelBorderStops()
        assertEquals(3, stops.size)
        var prev = 256
        for (c in stops) {
            val a = UiStyle.alphaOf(c)
            assertTrue("alpha=$a prev=$prev", a <= prev)
            prev = a
        }
        assertEquals(0x66, UiStyle.alphaOf(stops[0]))
    }

    @Test
    fun chromeGradient_isMostlyOpaqueDark() {
        val g = UiStyle.chromeGradient()
        assertEquals(2, g.size)
        assertEquals(UiStyle.CHROME_TOP, g[0])
        assertEquals(UiStyle.CHROME_BOTTOM, g[1])
        for (c in g) {
            assertTrue("헤더가 반투명하면 영상 글자가 비친다", UiStyle.alphaOf(c) >= 0xE0)
            assertTrue(UiStyle.relativeLuminance(c) < 0.05)
        }
    }

    @Test
    fun errorCardColors_areHighContrast() {
        val surfaces = UiStyle.errorCardGradient()
        assertEquals(2, surfaces.size)
        for (bg in surfaces) {
            assertTrue(UiStyle.meetsWcagAA(UiStyle.ERROR_TEXT, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_PRIMARY, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_SECONDARY, bg))
        }
        assertTrue(UiStyle.relativeLuminance(UiStyle.ERROR_ACCENT) > UiStyle.relativeLuminance(UiStyle.ERROR_SURFACE_TOP))
    }

    @Test
    fun subtitleScrimHeight_bottomIsLargest_andAllBounded() {
        val top = UiStyle.subtitleScrimHeightFraction(SubtitlePosition.TOP)
        val mid = UiStyle.subtitleScrimHeightFraction(SubtitlePosition.MIDDLE)
        val bottom = UiStyle.subtitleScrimHeightFraction(SubtitlePosition.BOTTOM)
        assertTrue(bottom > mid)
        assertTrue(mid >= top)
        for (f in listOf(top, mid, bottom)) assertTrue(f in 0.2f..0.7f)
    }

    @Test
    fun subtitlePanelAlpha_finalIsFullerThanPartial_andCoerced() {
        assertEquals(200, UiStyle.subtitlePanelAlpha(200, true))
        assertEquals(156, UiStyle.subtitlePanelAlpha(200, false))
        assertEquals(0, UiStyle.subtitlePanelAlpha(-10, true))
        assertEquals(255, UiStyle.subtitlePanelAlpha(999, true))
        assertTrue(UiStyle.subtitlePanelAlpha(200, true) > UiStyle.subtitlePanelAlpha(200, false))
    }

    @Test
    fun effectiveTouchDp_liftsSmallRequestedSizesToMinimum() {
        assertEquals(UiStyle.COMPACT_TOUCH_DP.toFloat(), UiStyle.effectiveTouchDp(26f), 0.001f)
        assertEquals(UiStyle.COMPACT_TOUCH_DP.toFloat(), UiStyle.effectiveTouchDp(30f), 0.001f)
        assertEquals(40f, UiStyle.effectiveTouchDp(40f), 0.001f)
        assertEquals(44f, UiStyle.effectiveTouchDp(40f, UiStyle.COMFORT_TOUCH_DP), 0.001f)
        assertEquals(UiStyle.COMPACT_TOUCH_DP.toFloat(), UiStyle.effectiveTouchDp(Float.NaN), 0.001f)
        assertTrue(UiStyle.COMPACT_TOUCH_DP >= 34)
        assertTrue(UiStyle.COMFORT_TOUCH_DP >= 44)
    }

    // ===== TranslationCache v0.9.11 통계 =====

    @Test
    fun cache_tracksHitsAndMisses_andHitRate() {
        val c = TranslationCache(maxEntries = 8)
        assertEquals(0, c.hits())
        assertEquals(0, c.misses())
        assertEquals(0, c.hitRatePercent())
        c.put("k1", "v1")
        assertEquals("v1", c.get("k1"))     // hit
        assertEquals("v1", c.get("k1"))     // hit
        assertEquals(null, c.get("nope"))    // miss
        assertEquals(2, c.hits())
        assertEquals(1, c.misses())
        assertEquals(66, c.hitRatePercent())
        assertEquals(8, c.capacity)
    }

    @Test
    fun cache_clearResetsStats() {
        val c = TranslationCache()
        c.put("k", "v")
        c.get("k")
        c.get("missing")
        assertTrue(c.hits() > 0 && c.misses() > 0)
        c.clear()
        assertEquals(0, c.size())
        assertEquals(0, c.hits())
        assertEquals(0, c.misses())
        assertEquals(0, c.hitRatePercent())
        assertEquals(TranslationCache.DEFAULT_MAX_ENTRIES, c.capacity)
    }

    // ===== HybridTranslationPolicy v0.9.11 라벨 =====

    @Test
    fun edgeHealthLabel_normalAndCooldown() {
        assertEquals("Edge 정상", HybridTranslationPolicy.edgeHealthLabel(false, 0L))
        assertEquals("Edge 쿨다운 3초 · Google 직행", HybridTranslationPolicy.edgeHealthLabel(true, 2_100L))
        assertEquals("Edge 쿨다운 1초 · Google 직행", HybridTranslationPolicy.edgeHealthLabel(true, 1L))
        assertTrue(HybridTranslationPolicy.edgeHealthLabel(true, 0L).contains("Google 직행"))
    }

    @Test
    fun cacheStatsLabel_formatsSizeAndRate() {
        assertEquals("캐시 12/256 · 적중 8/20 (40%)", HybridTranslationPolicy.cacheStatsLabel(12, 256, 8, 12))
        assertEquals("캐시 0/256 · 적중 0/0 (0%)", HybridTranslationPolicy.cacheStatsLabel(0, 256, 0, 0))
        assertTrue(HybridTranslationPolicy.cacheStatsLabel(-3, 0, -1, -1).contains("0/1"))
    }

    @Test
    fun shouldFallbackToLocal_onlyWhenOnlineFailedAndLocalReadyAndNotLocalMode() {
        assertTrue(HybridTranslationPolicy.shouldFallbackToLocal(TranslationMode.ONLINE, null, true, true))
        assertTrue(HybridTranslationPolicy.shouldFallbackToLocal(TranslationMode.ONLINE, "  ", true, true))
        assertFalse(HybridTranslationPolicy.shouldFallbackToLocal(TranslationMode.ONLINE, "번역됨", true, true))
        assertFalse(HybridTranslationPolicy.shouldFallbackToLocal(TranslationMode.ONLINE, null, false, true))
        assertFalse(HybridTranslationPolicy.shouldFallbackToLocal(TranslationMode.ONLINE, null, true, false))
        assertFalse(HybridTranslationPolicy.shouldFallbackToLocal(TranslationMode.LOCAL, null, true, true))
    }

    // ===== HybridTranslationRunner v0.9.11: ONLINE 실패 → 로컬 폴백 =====

    private class FallbackHarness(
        var localReady: Boolean = true,
        var localResult: String? = "로컬번역",
        var edgeResult: String? = null,
        var googleResult: String = "",
        var edgeOpen: Boolean = false
    ) {
        val calls = mutableListOf<String>()
        val cache = TranslationCache()
        val runner = HybridTranslationRunner(
            localTranslate = { _, _, _ -> calls.add("local"); localResult },
            localReady = { _, _ -> localReady },
            requestLocalDownload = { _, _ -> calls.add("download") },
            edgeTranslate = { _, _, _ -> calls.add("edge"); edgeResult },
            edgeCircuitOpen = { edgeOpen },
            googleTranslate = { _, _, _ -> calls.add("google"); googleResult },
            texTraTranslate = { _, _, _ -> calls.add("textra"); null },
            texTraAvailable = { false },
            cache = cache
        )
    }

    @Test
    fun onlineMode_onlineFails_fallsBackToLocalMlKit() = runBlocking {
        val h = FallbackHarness(localReady = true, edgeResult = null, googleResult = "")
        val firstPasses = mutableListOf<String>()
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.ONLINE) { firstPasses.add(it) }
        assertEquals("로컬번역", first.text)
        assertTrue(first.fromLocal)
        assertEquals(HybridTranslationPolicy.LOCAL_FALLBACK_LABEL, first.engineLabel)
        assertFalse(first.needsSecondPass)
        assertEquals(listOf("로컬번역"), firstPasses)
        assertEquals(listOf("edge", "google", "local"), h.calls)
    }

    @Test
    fun onlineMode_onlineFails_localNotReady_returnsOriginal() = runBlocking {
        val h = FallbackHarness(localReady = false, edgeResult = null, googleResult = "")
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.ONLINE)
        assertEquals("こんにちは", first.text)
        assertFalse(first.fromLocal)
        assertFalse(h.calls.contains("local"))
    }

    @Test
    fun onlineMode_onlineSucceeds_neverCallsLocal() = runBlocking {
        val h = FallbackHarness(localReady = true, edgeResult = "엣지번역")
        val first = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.ONLINE)
        assertEquals("엣지번역", first.text)
        assertFalse(first.fromLocal)
        assertEquals(listOf("edge"), h.calls)
    }

    @Test
    fun onlineMode_localFallbackResult_isNotCachedAsHighQuality() = runBlocking {
        val h = FallbackHarness(localReady = true, edgeResult = null, googleResult = "")
        h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.ONLINE)
        assertEquals(null, h.cache.get(TranslationCache.key("こんにちは", "ko", "ja")))
    }

    @Test
    fun onlineMode_onlineSucceeds_resultIsCached() = runBlocking {
        val h = FallbackHarness(edgeResult = "엣지번역")
        h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.ONLINE)
        // 같은 문장은 캐시 히트
        val again = h.runner.translateFirst("こんにちは", "ko", "ja", TranslationMode.ONLINE)
        assertTrue(again.cached)
        assertEquals("엣지번역", again.text)
        assertEquals(1, h.cache.hits())
        assertEquals(1, h.cache.misses())
    }
}
