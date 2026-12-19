package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.8.7 앱 내 웹 풀사이즈·스크롤 개선 레이아웃/상태 정책 테스트.
 * - 웹 모드에서 히어로·배속·옵션 줄 기본 접힘
 * - 초슬림 상단 웹 바(주소/검색 1줄) 표시 규칙
 * - 웹 화면 85% 이상 차지 보장 계산
 * - 미디어 스트림 감지 플로팅 캡슐 / 영상 상태 점 표시 규칙
 * - 북마크 별표·URL 복사·배속 라벨 등 순수 헬퍼
 */
class WebLayoutPolicyTest {

    // ===== 기본 접힘 / 펼침 =====

    @Test
    fun webTools_defaultCollapsed() {
        assertFalse(WebLayoutPolicy.WEB_TOOLS_DEFAULT_EXPANDED)
    }

    @Test
    fun webMode_controlsHiddenByDefault() {
        assertFalse(WebLayoutPolicy.showExpandedControls(isWebMode = true, webToolsExpanded = false))
        assertFalse(WebLayoutPolicy.showWebOptionChips(isWebMode = true, webToolsExpanded = false))
    }

    @Test
    fun webMode_controlsShownWhenToolsExpanded() {
        assertTrue(WebLayoutPolicy.showExpandedControls(isWebMode = true, webToolsExpanded = true))
        assertTrue(WebLayoutPolicy.showWebOptionChips(isWebMode = true, webToolsExpanded = true))
    }

    @Test
    fun localMode_controlsAlwaysShown() {
        assertTrue(WebLayoutPolicy.showExpandedControls(isWebMode = false, webToolsExpanded = false))
        assertTrue(WebLayoutPolicy.showWebOptionChips(isWebMode = false, webToolsExpanded = false))
    }

    @Test
    fun toolsToggleLabel_togglesGearAndDownArrow() {
        assertEquals("⚙", WebLayoutPolicy.toolsToggleLabel(false))
        assertEquals("▾", WebLayoutPolicy.toolsToggleLabel(true))
    }

    // ===== 초슬림 주소/탐색 바 =====

    @Test
    fun slimAddressBar_onlyInWebModeWithPanelClosed() {
        assertTrue(WebLayoutPolicy.showSlimAddressBar(isWebMode = true, sttPanelOpen = false))
        assertFalse(WebLayoutPolicy.showSlimAddressBar(isWebMode = true, sttPanelOpen = true))
        assertFalse(WebLayoutPolicy.showSlimAddressBar(isWebMode = false, sttPanelOpen = false))
    }

    @Test
    fun addressPlaceholder_isUrlOrSearch() {
        assertEquals("URL 또는 검색어", WebLayoutPolicy.addressPlaceholder())
    }

    // ===== 웹 화면 85% 이상 보장 =====

    @Test
    fun chromeFraction_reasonableValues() {
        assertEquals(0.1f, WebLayoutPolicy.chromeFraction(80f, 800f), 0.0001f)
        assertEquals(0f, WebLayoutPolicy.chromeFraction(80f, 0f), 0.0001f)
        assertEquals(0f, WebLayoutPolicy.chromeFraction(Float.NaN, 800f), 0.0001f)
        assertEquals(1f, WebLayoutPolicy.chromeFraction(900f, 800f), 0.0001f)
    }

    @Test
    fun compactChrome_meets85Percent_onTypicalPhones() {
        // 640dp(소형) ~ 900dp(대형) 화면에서 모두 85% 이상
        for (h in listOf(640f, 720f, 800f, 873f, 900f)) {
            assertTrue("height=$h", WebLayoutPolicy.meetsFullSizeTarget(h))
            assertTrue("height=$h fraction=${WebLayoutPolicy.webViewportFraction(h)}",
                WebLayoutPolicy.webViewportFraction(h) >= 0.85f)
        }
    }

    @Test
    fun compactChrome_fails85Percent_onlyOnExtremelyShortScreens() {
        // 74 / 450 = 16.4% > 15% → 85% 미달로 판정
        assertFalse(WebLayoutPolicy.meetsFullSizeTarget(450f))
    }

    @Test
    fun oversizedChrome_failsTarget() {
        // 예전처럼 상단 배너들이 200dp 쌓이면 800dp 화면에서 25% → 미달
        assertFalse(WebLayoutPolicy.meetsFullSizeTarget(screenHeightDp = 800f, chromeHeightDp = 200f))
    }

    @Test
    fun webViewportFraction_isComplementOfChrome() {
        assertEquals(0.9f, WebLayoutPolicy.webViewportFraction(screenHeightDp = 800f, chromeHeightDp = 80f), 0.0001f)
    }

    // ===== 미디어 스트림 감지 플로팅 캡슐 =====

    @Test
    fun mediaCapsule_onlyInWebModeWithUrlAndPanelClosed() {
        assertTrue(WebLayoutPolicy.showMediaCapsule(true, "https://x/a.m3u8", false))
        assertFalse(WebLayoutPolicy.showMediaCapsule(true, null, false))
        assertFalse(WebLayoutPolicy.showMediaCapsule(true, "   ", false))
        assertFalse(WebLayoutPolicy.showMediaCapsule(true, "https://x/a.m3u8", true))
        assertFalse(WebLayoutPolicy.showMediaCapsule(false, "https://x/a.m3u8", false))
    }

    @Test
    fun mediaCapsule_labelsAreCompact() {
        assertEquals("🎬 스트림 감지", WebLayoutPolicy.mediaCapsuleTitle())
        assertEquals("🔇 무음 자막", WebLayoutPolicy.mediaCapsuleSilentLabel())
        assertEquals("▶ 재생", WebLayoutPolicy.mediaCapsulePlayLabel())
    }

    // ===== 영상 상태 점 (큰 배너 대체) =====

    @Test
    fun videoStatusDot_replacesLargeBanner() {
        assertTrue(WebLayoutPolicy.showVideoStatusDot(true, videoFound = true, sttRunning = false))
        assertFalse(WebLayoutPolicy.showVideoStatusDot(true, videoFound = true, sttRunning = true))
        assertFalse(WebLayoutPolicy.showVideoStatusDot(true, videoFound = false, sttRunning = false))
        assertFalse(WebLayoutPolicy.showVideoStatusDot(false, videoFound = true, sttRunning = false))
    }

    // ===== 북마크 별표 / URL 매칭 =====

    @Test
    fun bookmarkStar_filledWhenBookmarked() {
        assertEquals("★", WebLayoutPolicy.bookmarkStarSymbol(true))
        assertEquals("☆", WebLayoutPolicy.bookmarkStarSymbol(false))
    }

    @Test
    fun isBookmarked_matchesExactUrlIgnoringOuterWhitespace() {
        val list = listOf("https://edition.cnn.com/", " https://www.bbc.com/news ")
        assertTrue(WebLayoutPolicy.isBookmarked("https://edition.cnn.com/", list))
        assertTrue(WebLayoutPolicy.isBookmarked("https://www.bbc.com/news", list))
        assertFalse(WebLayoutPolicy.isBookmarked("https://www.bbc.com/news/", list))
        assertFalse(WebLayoutPolicy.isBookmarked("https://other.com/", list))
    }

    @Test
    fun isBookmarked_blankCurrentUrlIsNeverBookmarked() {
        assertFalse(WebLayoutPolicy.isBookmarked("", listOf("", "https://a.com")))
        assertFalse(WebLayoutPolicy.isBookmarked("   ", listOf("https://a.com")))
    }

    // ===== 배속 라벨 =====

    @Test
    fun speedLabel_formatsTwoDecimalsWithDot() {
        assertEquals("1.00x", WebLayoutPolicy.speedLabel(1f))
        assertEquals("2.50x", WebLayoutPolicy.speedLabel(2.5f))
        assertEquals("4.00x", WebLayoutPolicy.speedLabel(9f))
        assertEquals("0.25x", WebLayoutPolicy.speedLabel(0.1f))
        assertEquals("1.00x", WebLayoutPolicy.speedLabel(Float.NaN))
    }
}
