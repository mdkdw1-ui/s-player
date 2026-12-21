package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.8: 펼친 설정(도구) 패널 세로 스크롤 정책 테스트.
 */
class WebLayoutPolicyV098Test {

    @Test
    fun maxFraction_isReasonableAndLeavesVideoSpace() {
        assertTrue(WebLayoutPolicy.EXPANDED_SETTINGS_MAX_FRACTION in 0.3f..0.7f)
        assertTrue(WebLayoutPolicy.EXPANDED_SETTINGS_MIN_VIDEO_DP > 0f)
        assertTrue(WebLayoutPolicy.EXPANDED_SETTINGS_MIN_HEIGHT_DP > 0f)
    }

    @Test
    fun typicalPortraitPhone_usesFractionCap() {
        // 800dp 높이 화면: 58% = 464dp, 영상에 336dp 남는다
        val h = WebLayoutPolicy.expandedSettingsMaxHeight(800f)
        assertEquals(800f * WebLayoutPolicy.EXPANDED_SETTINGS_MAX_FRACTION, h, 0.01f)
        assertTrue(h <= 800f - WebLayoutPolicy.EXPANDED_SETTINGS_MIN_VIDEO_DP)
        assertTrue(800f - h >= WebLayoutPolicy.EXPANDED_SETTINGS_MIN_VIDEO_DP)
    }

    @Test
    fun landscapePhone_leavesMinimumVideoSpace() {
        // 400dp 높이 가로 화면: 58% = 232dp, 최소 영상 110dp 확보 → 290dp 이하
        val h = WebLayoutPolicy.expandedSettingsMaxHeight(400f)
        assertTrue("가로 모드에서도 영상 영역을 남긴다", 400f - h >= WebLayoutPolicy.EXPANDED_SETTINGS_MIN_VIDEO_DP)
        assertTrue("스크롤 상자는 최소 높이를 확보한다", h >= WebLayoutPolicy.EXPANDED_SETTINGS_MIN_HEIGHT_DP)
        assertTrue(h <= 400f)
    }

    @Test
    fun tinyScreen_neverExceedsScreenHeightAndKeepsMinHeight() {
        val h = WebLayoutPolicy.expandedSettingsMaxHeight(150f)
        assertTrue(h <= 150f)
        assertTrue(h >= minOf(WebLayoutPolicy.EXPANDED_SETTINGS_MIN_HEIGHT_DP, 150f))
    }

    @Test
    fun invalidScreenHeight_returnsSafeFallback() {
        assertEquals(WebLayoutPolicy.EXPANDED_SETTINGS_MIN_HEIGHT_DP, WebLayoutPolicy.expandedSettingsMaxHeight(0f), 0.01f)
        assertEquals(WebLayoutPolicy.EXPANDED_SETTINGS_MIN_HEIGHT_DP, WebLayoutPolicy.expandedSettingsMaxHeight(-10f), 0.01f)
        assertEquals(WebLayoutPolicy.EXPANDED_SETTINGS_MIN_HEIGHT_DP, WebLayoutPolicy.expandedSettingsMaxHeight(Float.NaN), 0.01f)
    }

    @Test
    fun monotonic_withScreenHeight() {
        val small = WebLayoutPolicy.expandedSettingsMaxHeight(500f)
        val mid = WebLayoutPolicy.expandedSettingsMaxHeight(800f)
        val large = WebLayoutPolicy.expandedSettingsMaxHeight(1200f)
        assertTrue(small <= mid)
        assertTrue(mid <= large)
    }

    @Test
    fun expandedControlsStillGatedByToggleAndSttPanel() {
        assertTrue(WebLayoutPolicy.showExpandedControls(false, true, false))
        assertTrue(!WebLayoutPolicy.showExpandedControls(false, false, false))
        assertTrue(!WebLayoutPolicy.showExpandedControls(false, true, true))
    }
}
