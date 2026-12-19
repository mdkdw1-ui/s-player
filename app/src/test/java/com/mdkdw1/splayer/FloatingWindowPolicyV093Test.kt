package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.3 플로팅 자막창 리사이즈·스냅·투명도·실시간 상태 피드백 순수 정책 테스트.
 */
class FloatingWindowPolicyV093Test {

    @Test
    fun clampWidthFraction_handlesBoundsAndNaN() {
        assertEquals(FloatingWindowPolicy.MIN_WIDTH_FRACTION, FloatingWindowPolicy.clampWidthFraction(0.1f), 0.0001f)
        assertEquals(FloatingWindowPolicy.MAX_WIDTH_FRACTION, FloatingWindowPolicy.clampWidthFraction(2f), 0.0001f)
        assertEquals(FloatingWindowPolicy.DEFAULT_WIDTH_FRACTION, FloatingWindowPolicy.clampWidthFraction(Float.NaN), 0.0001f)
        assertEquals(0.8f, FloatingWindowPolicy.clampWidthFraction(0.8f), 0.0001f)
    }

    @Test
    fun widthPx_scalesWithScreenAndNeverZero() {
        assertEquals(920, FloatingWindowPolicy.widthPx(1000, 0.92f))
        assertEquals(550, FloatingWindowPolicy.widthPx(1000, 0.1f))
        assertEquals(1000, FloatingWindowPolicy.widthPx(1000, 5f))
        assertEquals(1, FloatingWindowPolicy.widthPx(0, 0.92f))
    }

    @Test
    fun stepWidthFraction_movesByStepAndClamps() {
        assertEquals(0.97f, FloatingWindowPolicy.stepWidthFraction(0.92f, 0.05f), 0.0001f)
        assertEquals(0.87f, FloatingWindowPolicy.stepWidthFraction(0.92f, -0.05f), 0.0001f)
        assertEquals(1.0f, FloatingWindowPolicy.stepWidthFraction(0.98f, 0.05f), 0.0001f)
        assertEquals(0.55f, FloatingWindowPolicy.stepWidthFraction(0.57f, -0.05f), 0.0001f)
    }

    @Test
    fun widthLabel_roundsToPercent() {
        assertEquals("92%", FloatingWindowPolicy.widthLabel(0.92f))
        assertEquals("100%", FloatingWindowPolicy.widthLabel(9f))
        assertEquals("55%", FloatingWindowPolicy.widthLabel(0.01f))
    }

    @Test
    fun nextOpacity_cyclesAllLevelsAndWraps() {
        assertEquals(0.85f, FloatingWindowPolicy.nextOpacity(1.0f), 0.0001f)
        assertEquals(0.70f, FloatingWindowPolicy.nextOpacity(0.85f), 0.0001f)
        assertEquals(0.55f, FloatingWindowPolicy.nextOpacity(0.70f), 0.0001f)
        assertEquals(1.0f, FloatingWindowPolicy.nextOpacity(0.55f), 0.0001f)
        assertEquals(0.85f, FloatingWindowPolicy.nextOpacity(Float.NaN), 0.0001f)
    }

    @Test
    fun opacityLabel_formatsPercent() {
        assertEquals("100%", FloatingWindowPolicy.opacityLabel(1.0f))
        assertEquals("70%", FloatingWindowPolicy.opacityLabel(0.7f))
        assertEquals("100%", FloatingWindowPolicy.opacityLabel(Float.NaN))
        assertEquals("0%", FloatingWindowPolicy.opacityLabel(-1f))
    }

    @Test
    fun nextMaxLines_cyclesOneToFour() {
        assertEquals(2, FloatingWindowPolicy.nextMaxLines(1))
        assertEquals(3, FloatingWindowPolicy.nextMaxLines(2))
        assertEquals(4, FloatingWindowPolicy.nextMaxLines(3))
        assertEquals(1, FloatingWindowPolicy.nextMaxLines(4))
        assertEquals(2, FloatingWindowPolicy.nextMaxLines(0))
        assertEquals("3줄", FloatingWindowPolicy.maxLinesLabel(3))
        assertEquals("1줄", FloatingWindowPolicy.maxLinesLabel(0))
        assertEquals("4줄", FloatingWindowPolicy.maxLinesLabel(99))
    }

    @Test
    fun snapX_leftCenterRightOffsets() {
        // screen 1000, window 600 → 양쪽 여유 200
        assertEquals(-200, FloatingWindowPolicy.snapX(FloatingWindowPolicy.SnapSide.LEFT, 1000, 600))
        assertEquals(0, FloatingWindowPolicy.snapX(FloatingWindowPolicy.SnapSide.CENTER, 1000, 600))
        assertEquals(200, FloatingWindowPolicy.snapX(FloatingWindowPolicy.SnapSide.RIGHT, 1000, 600))
        // margin 20px 적용 시 여유 180
        assertEquals(-180, FloatingWindowPolicy.snapX(FloatingWindowPolicy.SnapSide.LEFT, 1000, 600, 20))
        assertEquals(180, FloatingWindowPolicy.snapX(FloatingWindowPolicy.SnapSide.RIGHT, 1000, 600, 20))
        // 창이 화면보다 크면 오프셋 0
        assertEquals(0, FloatingWindowPolicy.snapX(FloatingWindowPolicy.SnapSide.RIGHT, 400, 600))
    }

    @Test
    fun nearestSnap_picksClosestEdgeOrCenter() {
        // -200 left, 0 center, 200 right
        assertEquals(FloatingWindowPolicy.SnapSide.LEFT, FloatingWindowPolicy.nearestSnap(-190, 1000, 600))
        assertEquals(FloatingWindowPolicy.SnapSide.LEFT, FloatingWindowPolicy.nearestSnap(-150, 1000, 600))
        assertEquals(FloatingWindowPolicy.SnapSide.CENTER, FloatingWindowPolicy.nearestSnap(30, 1000, 600))
        assertEquals(FloatingWindowPolicy.SnapSide.CENTER, FloatingWindowPolicy.nearestSnap(-40, 1000, 600))
        assertEquals(FloatingWindowPolicy.SnapSide.RIGHT, FloatingWindowPolicy.nearestSnap(120, 1000, 600))
        assertEquals(FloatingWindowPolicy.SnapSide.RIGHT, FloatingWindowPolicy.nearestSnap(999, 1000, 600))
    }

    @Test
    fun clampX_keepsWindowInsideScreen() {
        assertEquals(-200, FloatingWindowPolicy.clampX(-999, 1000, 600, 0))
        assertEquals(200, FloatingWindowPolicy.clampX(999, 1000, 600, 0))
        assertEquals(50, FloatingWindowPolicy.clampX(50, 1000, 600, 0))
        assertEquals(0, FloatingWindowPolicy.clampX(80, 1000, 1000, 0))
        // margin 20 적용: ±180
        assertEquals(-180, FloatingWindowPolicy.clampX(-500, 1000, 600, 20))
    }

    @Test
    fun snapSideFromName_defaultsToCenter() {
        assertEquals(FloatingWindowPolicy.SnapSide.LEFT, FloatingWindowPolicy.snapSideFromName("LEFT"))
        assertEquals(FloatingWindowPolicy.SnapSide.RIGHT, FloatingWindowPolicy.snapSideFromName("RIGHT"))
        assertEquals(FloatingWindowPolicy.SnapSide.CENTER, FloatingWindowPolicy.snapSideFromName(null))
        assertEquals(FloatingWindowPolicy.SnapSide.CENTER, FloatingWindowPolicy.snapSideFromName("??"))
    }

    @Test
    fun liveStageLabel_mapsStagesAndTruncatesError() {
        assertEquals("🎧 듣는 중", FloatingWindowPolicy.liveStageLabel("listening"))
        assertEquals("📝 인식 중", FloatingWindowPolicy.liveStageLabel("transcribing"))
        assertEquals("🌐 번역 중", FloatingWindowPolicy.liveStageLabel("translating"))
        assertEquals("⚠ 음성 인식 실패", FloatingWindowPolicy.liveStageLabel("error", "음성 인식 실패"))
        assertEquals("⚠ 오류", FloatingWindowPolicy.liveStageLabel("error", "  "))
        assertTrue(FloatingWindowPolicy.liveStageLabel("error", "1234567890123456789012345")!!.length <= 22)
        assertNull(FloatingWindowPolicy.liveStageLabel("idle"))
        assertNull(FloatingWindowPolicy.liveStageLabel(""))
        assertTrue(FloatingWindowPolicy.isLiveStageError("error"))
        assertFalse(FloatingWindowPolicy.isLiveStageError("listening"))
    }

    @Test
    fun liveStageColors_meetContrastOnDarkGlass() {
        val bg = UiStyle.alpha(UiStyle.GLASS_BOTTOM_RGB, 255)
        for (stage in listOf("listening", "transcribing", "translating", "error", "idle")) {
            val c = FloatingWindowPolicy.liveStageColor(stage)
            assertTrue(
                "stage=$stage color=${Integer.toHexString(c)}",
                UiStyle.meetsWcagAA(c, bg)
            )
        }
    }

    @Test
    fun feedbackLabels_areHumanReadable() {
        assertEquals("폭 92%", FloatingWindowPolicy.resizeFeedback(0.92f))
        assertEquals("창 투명도 85%", FloatingWindowPolicy.opacityFeedback(0.85f))
        assertEquals("자막 3줄", FloatingWindowPolicy.linesFeedback(3))
        assertEquals("위치 왼쪽 스냅", FloatingWindowPolicy.snapFeedback(FloatingWindowPolicy.SnapSide.LEFT))
        assertEquals("폭 92% · 투명도 100% · 3줄", FloatingWindowPolicy.statusFeedback(0.92f, 1.0f, 3))
    }
}
