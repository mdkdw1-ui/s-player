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
    fun webMode_controlsHiddenWhileSttPanelOpen() {
        assertFalse(WebLayoutPolicy.showExpandedControls(isWebMode = true, webToolsExpanded = true, sttPanelOpen = true))
        assertFalse(WebLayoutPolicy.showWebOptionChips(isWebMode = true, webToolsExpanded = true, sttPanelOpen = true))
    }

    @Test
    fun localMode_controlsHiddenByDefault() {
        // v0.8.8: 로컬(무음 자막) 모드도 대형 카드·배속 슬라이더·자막 패널 기본 접힘
        assertFalse(WebLayoutPolicy.showExpandedControls(isWebMode = false, webToolsExpanded = false))
        assertFalse(WebLayoutPolicy.showWebOptionChips(isWebMode = false, webToolsExpanded = false))
    }

    @Test
    fun localMode_controlsShownWhenToolsExpanded() {
        assertTrue(WebLayoutPolicy.showExpandedControls(isWebMode = false, webToolsExpanded = true))
        // 웹 전용 옵션 칩은 로컬 모드에서 펼쳐도 표시하지 않는다
        assertFalse(WebLayoutPolicy.showWebOptionChips(isWebMode = false, webToolsExpanded = true))
    }

    @Test
    fun localMode_controlsHiddenWhileSttPanelOpen() {
        assertFalse(WebLayoutPolicy.showExpandedControls(isWebMode = false, webToolsExpanded = true, sttPanelOpen = true))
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

    // ===== v0.8.8: LOCAL(무음 자막) 모드 풀사이즈 =====

    @Test
    fun localTools_defaultCollapsed() {
        assertFalse(WebLayoutPolicy.LOCAL_TOOLS_DEFAULT_EXPANDED)
        assertFalse(WebLayoutPolicy.showExpandedControls(isWebMode = false, webToolsExpanded = WebLayoutPolicy.LOCAL_TOOLS_DEFAULT_EXPANDED))
    }

    @Test
    fun localCompactBar_heightWithinTargetRange() {
        assertTrue(WebLayoutPolicy.isCompactLocalBarHeight())
        assertTrue(WebLayoutPolicy.LOCAL_COMPACT_BAR_HEIGHT_DP in 36f..40f)
        assertTrue(WebLayoutPolicy.isCompactLocalBarHeight(36f))
        assertTrue(WebLayoutPolicy.isCompactLocalBarHeight(40f))
        assertFalse(WebLayoutPolicy.isCompactLocalBarHeight(35.9f))
        assertFalse(WebLayoutPolicy.isCompactLocalBarHeight(40.1f))
    }

    @Test
    fun localCompactBar_onlyVisibleInLocalModeWithPanelClosed() {
        assertTrue(WebLayoutPolicy.showLocalCompactBar(isLocalMode = true, sttPanelOpen = false))
        assertFalse(WebLayoutPolicy.showLocalCompactBar(isLocalMode = true, sttPanelOpen = true))
        assertFalse(WebLayoutPolicy.showLocalCompactBar(isLocalMode = false, sttPanelOpen = false))
    }

    @Test
    fun localChrome_meets80Percent_onTypicalPhones() {
        // 640dp(소형) ~ 900dp(대형) 화면에서 영상 영역이 항상 80% 이상
        for (h in listOf(640f, 720f, 800f, 873f, 900f)) {
            assertTrue("height=$h chrome=${WebLayoutPolicy.localChromeFraction(h)}",
                WebLayoutPolicy.meetsLocalFullSizeTarget(h))
            assertTrue("height=$h fraction=${WebLayoutPolicy.localVideoViewportFraction(h)}",
                WebLayoutPolicy.localVideoViewportFraction(h) >= 0.80f)
        }
    }

    @Test
    fun localChrome_fails80Percent_onlyWhenOverExpandedOrExtremelyShort() {
        // 예전처럼 로컬에서 대형 카드 4층이 펼쳐져 상단 크롬이 300dp 쌓이면 800dp 화면에서 62.5% → 미달
        assertFalse(WebLayoutPolicy.meetsLocalFullSizeTarget(screenHeightDp = 800f, chromeHeightDp = 300f))
        // 102 / 480 = 21.25% > 20% → 80% 미달
        assertFalse(WebLayoutPolicy.meetsLocalFullSizeTarget(480f))
        // 102 / 510 = 20% 경계 → 영상 80%
        assertEquals(0.80f, WebLayoutPolicy.localVideoViewportFraction(510f), 0.0001f)
    }

    @Test
    fun localChrome_videoFractionIsComplement() {
        assertEquals(0.875f, WebLayoutPolicy.localVideoViewportFraction(screenHeightDp = 816f), 0.0001f)
        assertEquals(0f, WebLayoutPolicy.localChromeFraction(0f), 0.0001f)
        assertEquals(0f, WebLayoutPolicy.localChromeFraction(800f, Float.NaN), 0.0001f)
    }

    @Test
    fun localCompactBar_labelsAreCompact() {
        assertEquals("자막 ON", WebLayoutPolicy.localSubtitleToggleLabel(true))
        assertEquals("자막 OFF", WebLayoutPolicy.localSubtitleToggleLabel(false))
        assertEquals("🔇 무음 ON", WebLayoutPolicy.localSilentToggleLabel(true))
        assertEquals("🔇 무음", WebLayoutPolicy.localSilentToggleLabel(false))
        assertEquals("⚡ 1.00x", WebLayoutPolicy.localSpeedChipLabel(1f))
        assertEquals("⚡ 2.00x", WebLayoutPolicy.localSpeedChipLabel(2f))
        assertEquals("📝 STT 34%", WebLayoutPolicy.localSttChipLabel(true, 34, 0))
        assertEquals("📝 STT 100%", WebLayoutPolicy.localSttChipLabel(true, 140, 0))
        assertEquals("📝 자막 3", WebLayoutPolicy.localSttChipLabel(false, 100, 3))
    }

    @Test
    fun webReturnButton_labelsAndOneTap() {
        assertEquals("🌐 웹", WebLayoutPolicy.webReturnLabel())
        assertEquals("🌐 웹으로", WebLayoutPolicy.localWebReturnChipLabel())
        assertEquals("▶ 영상으로", WebLayoutPolicy.sttPanelCloseLabel())
    }

    @Test
    fun cycleSpeedPreset_walksAllPresetsAndWraps() {
        assertEquals(1.0f, WebLayoutPolicy.cycleSpeedPreset(0.5f), 0.0001f)
        assertEquals(1.5f, WebLayoutPolicy.cycleSpeedPreset(1.0f), 0.0001f)
        assertEquals(2.0f, WebLayoutPolicy.cycleSpeedPreset(1.5f), 0.0001f)
        assertEquals(3.0f, WebLayoutPolicy.cycleSpeedPreset(2.0f), 0.0001f)
        assertEquals(4.0f, WebLayoutPolicy.cycleSpeedPreset(3.0f), 0.0001f)
        assertEquals(0.5f, WebLayoutPolicy.cycleSpeedPreset(4.0f), 0.0001f)
    }

    @Test
    fun cycleSpeedPreset_handlesInBetweenAndInvalidValues() {
        // 0.7 은 가장 가까운 0.5 다음인 1.0 으로
        assertEquals(1.0f, WebLayoutPolicy.cycleSpeedPreset(0.7f), 0.0001f)
        // NaN 은 1.0x 로 간주해 다음 프리셋 1.5x 로
        assertEquals(1.5f, WebLayoutPolicy.cycleSpeedPreset(Float.NaN), 0.0001f)
        // 0.25x 로 클램프 → 최저 프리셋 0.5x 다음인 1.0x
        assertEquals(1.0f, WebLayoutPolicy.cycleSpeedPreset(0.01f), 0.0001f)
        // 4.0x 로 클램프 → 순환해서 0.5x
        assertEquals(0.5f, WebLayoutPolicy.cycleSpeedPreset(99f), 0.0001f)
    }

    // ===== v0.8.9: ExoPlayer PCM 실시간 자막 상태 배지 =====

    @Test
    fun liveCaptionBadgeText_mapsStages() {
        assertEquals("🎧 듣는 중...", WebLayoutPolicy.liveCaptionBadgeText("listening"))
        assertEquals("📝 인식 중...", WebLayoutPolicy.liveCaptionBadgeText("transcribing"))
        assertEquals("🌐 번역 중...", WebLayoutPolicy.liveCaptionBadgeText("translating"))
        assertEquals("⚠ 음성 인식 실패 · 계속", WebLayoutPolicy.liveCaptionBadgeText("error", "음성 인식 실패 · 계속"))
        assertEquals("⚠ 자막 오류", WebLayoutPolicy.liveCaptionBadgeText("error", ""))
        assertEquals(null, WebLayoutPolicy.liveCaptionBadgeText("idle"))
        assertEquals(null, WebLayoutPolicy.liveCaptionBadgeText(""))
    }

    @Test
    fun liveCaptionBadgeText_truncatesLongErrorMessages() {
        val longMsg = "123456789012345678901234567890"
        val label = WebLayoutPolicy.liveCaptionBadgeText("error", longMsg)!!
        assertEquals("⚠ " + longMsg.take(24), label)
        assertEquals(26, label.length)
    }

    @Test
    fun isLiveCaptionError_onlyForErrorStage() {
        assertTrue(WebLayoutPolicy.isLiveCaptionError("error"))
        assertFalse(WebLayoutPolicy.isLiveCaptionError("listening"))
        assertFalse(WebLayoutPolicy.isLiveCaptionError("translating"))
        assertFalse(WebLayoutPolicy.isLiveCaptionError(""))
    }

    @Test
    fun localLiveStatusChipLabel_sameAsBadgeText() {
        assertEquals("🎧 듣는 중...", WebLayoutPolicy.localLiveStatusChipLabel("listening"))
        assertEquals(null, WebLayoutPolicy.localLiveStatusChipLabel("idle"))
    }
}
