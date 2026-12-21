package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.3 자막 스타일 커스터마이징 순수 로직 테스트.
 */
class SubtitleStyleV093Test {

    @Test
    fun default_isSaneAndNormalized() {
        val d = SubtitleStyleConfig.DEFAULT
        assertEquals(SubtitleStyleConfig.DEFAULT, d.normalized())
        assertEquals(1.0f, d.fontScale, 0.0001f)
        assertEquals(0.78f, d.backgroundOpacity, 0.0001f)
        assertEquals(SubtitlePosition.BOTTOM, d.position)
        assertEquals(2, d.maxLines)
        assertTrue(d.dualSubtitle)
    }

    @Test
    fun normalized_clampsOutOfRangeValues() {
        val hi = SubtitleStyleConfig(fontScale = 9f, backgroundOpacity = 3f, maxLines = 99).normalized()
        assertEquals(SubtitleStyleConfig.MAX_FONT_SCALE, hi.fontScale, 0.0001f)
        assertEquals(SubtitleStyleConfig.MAX_BACKGROUND_OPACITY, hi.backgroundOpacity, 0.0001f)
        assertEquals(SubtitleStyleConfig.MAX_LINES, hi.maxLines)

        val lo = SubtitleStyleConfig(fontScale = -1f, backgroundOpacity = -2f, maxLines = -5).normalized()
        assertEquals(SubtitleStyleConfig.MIN_FONT_SCALE, lo.fontScale, 0.0001f)
        assertEquals(SubtitleStyleConfig.MIN_BACKGROUND_OPACITY, lo.backgroundOpacity, 0.0001f)
        assertEquals(SubtitleStyleConfig.MIN_LINES, lo.maxLines)
    }

    @Test
    fun normalized_handlesNaN() {
        val n = SubtitleStyleConfig(fontScale = Float.NaN, backgroundOpacity = Float.NaN).normalized()
        assertEquals(SubtitleStyleConfig.DEFAULT_FONT_SCALE, n.fontScale, 0.0001f)
        assertEquals(SubtitleStyleConfig.DEFAULT_BACKGROUND_OPACITY, n.backgroundOpacity, 0.0001f)
    }

    @Test
    fun backgroundAlphaAndArgb_trackOpacity() {
        val transparent = SubtitleStyleConfig(backgroundOpacity = 0f)
        assertEquals(0, transparent.backgroundAlpha())
        assertEquals(0x000B1126, transparent.backgroundArgb())

        val opaque = SubtitleStyleConfig(backgroundOpacity = 1f)
        assertEquals(255, opaque.backgroundAlpha())
        assertEquals(0xFF0B1126.toInt(), opaque.backgroundArgb())

        val half = SubtitleStyleConfig(backgroundOpacity = 0.5f)
        assertEquals(128, half.backgroundAlpha())
        assertEquals(0x80000000.toInt() or 0x000B1126, half.backgroundArgb())
    }

    @Test
    fun fontSizes_scaleWithFontScaleAndBase() {
        val base = SubtitleStyleConfig(fontScale = 1.0f)
        assertEquals(19f, base.translatedFontSp(), 0.001f)
        assertEquals(13f, base.originalFontSp(), 0.001f)

        val big = SubtitleStyleConfig(fontScale = 1.5f)
        assertEquals(28.5f, big.translatedFontSp(), 0.001f)
        assertEquals(19.5f, big.originalFontSp(), 0.001f)

        val tiny = SubtitleStyleConfig(fontScale = 0.01f).normalized()
        assertTrue(tiny.translatedFontSp() >= 9f)
        assertTrue(tiny.originalFontSp() >= 8f)
    }

    @Test
    fun positions_haveOrderedAnchorAndPadding() {
        val top = SubtitleStyleConfig(position = SubtitlePosition.TOP)
        val mid = SubtitleStyleConfig(position = SubtitlePosition.MIDDLE)
        val bot = SubtitleStyleConfig(position = SubtitlePosition.BOTTOM)
        assertTrue(top.anchorFraction() < mid.anchorFraction())
        assertTrue(mid.anchorFraction() < bot.anchorFraction())
        assertTrue(top.bottomPaddingFraction() > mid.bottomPaddingFraction())
        assertTrue(mid.bottomPaddingFraction() > bot.bottomPaddingFraction())
        assertEquals(0.5f, mid.anchorFraction(), 0.0001f)
        assertTrue(top.anchorFraction() + bot.anchorFraction() > 1f)
    }

    @Test
    fun positionNext_cyclesTopMiddleBottomAndWraps() {
        assertEquals(SubtitlePosition.MIDDLE, SubtitlePosition.BOTTOM.next())
        assertEquals(SubtitlePosition.TOP, SubtitlePosition.MIDDLE.next())
        assertEquals(SubtitlePosition.BOTTOM, SubtitlePosition.TOP.next())
    }

    @Test
    fun positionFromName_handlesInvalid() {
        assertEquals(SubtitlePosition.TOP, SubtitlePosition.fromName("TOP"))
        assertEquals(SubtitlePosition.MIDDLE, SubtitlePosition.fromName("MIDDLE"))
        assertEquals(SubtitlePosition.BOTTOM, SubtitlePosition.fromName(null))
        assertEquals(SubtitlePosition.BOTTOM, SubtitlePosition.fromName("BOGUS"))
    }

    @Test
    fun nextFontScale_cyclesPresetsAndWraps() {
        assertEquals(1.0f, SubtitleStyleConfig.nextFontScale(0.8f), 0.0001f)
        assertEquals(1.25f, SubtitleStyleConfig.nextFontScale(1.0f), 0.0001f)
        assertEquals(1.5f, SubtitleStyleConfig.nextFontScale(1.25f), 0.0001f)
        assertEquals(0.8f, SubtitleStyleConfig.nextFontScale(1.5f), 0.0001f)
        // 범위 밖/NaN 도 안전하게 프리셋으로
        assertEquals(0.8f, SubtitleStyleConfig.nextFontScale(99f), 0.0001f)
        assertEquals(1.25f, SubtitleStyleConfig.nextFontScale(Float.NaN), 0.0001f)
    }

    @Test
    fun nextBackgroundOpacity_cyclesPresetsAndWraps() {
        assertEquals(0.45f, SubtitleStyleConfig.nextBackgroundOpacity(0.78f), 0.0001f)
        assertEquals(0f, SubtitleStyleConfig.nextBackgroundOpacity(0.45f), 0.0001f)
        assertEquals(0.78f, SubtitleStyleConfig.nextBackgroundOpacity(0f), 0.0001f)
        assertEquals(0.45f, SubtitleStyleConfig.nextBackgroundOpacity(Float.NaN), 0.0001f)
    }

    @Test
    fun nextMaxLines_cyclesOneTwoThree() {
        assertEquals(2, SubtitleStyleConfig.nextMaxLines(1))
        assertEquals(3, SubtitleStyleConfig.nextMaxLines(2))
        assertEquals(1, SubtitleStyleConfig.nextMaxLines(3))
        assertEquals(2, SubtitleStyleConfig.nextMaxLines(0))
        assertEquals(1, SubtitleStyleConfig.nextMaxLines(99))
    }

    @Test
    fun labels_reflectNormalizedValues() {
        val s = SubtitleStyleConfig(fontScale = 1.25f, backgroundOpacity = 0.45f, maxLines = 3, displayMode = SubtitleDisplayMode.TRANSLATED_ONLY)
        assertEquals("125%", s.fontScaleLabel())
        assertEquals("45%", s.backgroundLabel())
        assertEquals("3줄", s.maxLinesLabel())
        assertEquals("번역만", s.dualLabel())
        assertFalse(s.showOriginalLine())
        assertTrue(SubtitleStyleConfig.DEFAULT.showOriginalLine())
        assertEquals("하단", SubtitleStyleConfig.DEFAULT.positionLabel())
    }

    @Test
    fun dualToggle_copyPreservesOtherFields() {
        val toggled = SubtitleStyleConfig.DEFAULT.copy(displayMode = SubtitleDisplayMode.TRANSLATED_ONLY)
        assertEquals(SubtitleStyleConfig.DEFAULT_FONT_SCALE, toggled.fontScale, 0.0001f)
        assertEquals(SubtitleStyleConfig.DEFAULT_MAX_LINES, toggled.maxLines)
        assertEquals("번역만", toggled.dualLabel())
        assertEquals("원문+번역", toggled.copy(displayMode = SubtitleDisplayMode.DUAL).dualLabel())
    }
}
