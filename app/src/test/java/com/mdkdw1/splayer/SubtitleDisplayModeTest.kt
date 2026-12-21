package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.8: 자막 표시 모드(원문+번역 / 번역만 / 원문만) 순수 로직 테스트.
 */
class SubtitleDisplayModeTest {

    @Test
    fun defaultMode_isDual() {
        assertEquals(SubtitleDisplayMode.DUAL, SubtitleStyleConfig.DEFAULT.displayMode)
        assertEquals("원문+번역", SubtitleDisplayMode.DUAL.label)
        assertEquals("번역만", SubtitleDisplayMode.TRANSLATED_ONLY.label)
        assertEquals("원문만", SubtitleDisplayMode.ORIGINAL_ONLY.label)
        assertEquals("이중", SubtitleDisplayMode.DUAL.shortLabel)
        assertEquals("번역", SubtitleDisplayMode.TRANSLATED_ONLY.shortLabel)
        assertEquals("원문", SubtitleDisplayMode.ORIGINAL_ONLY.shortLabel)
    }

    @Test
    fun next_cyclesThreeModesAndWraps() {
        assertEquals(SubtitleDisplayMode.TRANSLATED_ONLY, SubtitleDisplayMode.DUAL.next())
        assertEquals(SubtitleDisplayMode.ORIGINAL_ONLY, SubtitleDisplayMode.TRANSLATED_ONLY.next())
        assertEquals(SubtitleDisplayMode.DUAL, SubtitleDisplayMode.ORIGINAL_ONLY.next())
    }

    @Test
    fun fromName_handlesValidAndInvalid() {
        assertEquals(SubtitleDisplayMode.DUAL, SubtitleDisplayMode.fromName("DUAL"))
        assertEquals(SubtitleDisplayMode.TRANSLATED_ONLY, SubtitleDisplayMode.fromName("TRANSLATED_ONLY"))
        assertEquals(SubtitleDisplayMode.ORIGINAL_ONLY, SubtitleDisplayMode.fromName("ORIGINAL_ONLY"))
        assertEquals(SubtitleDisplayMode.DUAL, SubtitleDisplayMode.fromName(null))
        assertEquals(SubtitleDisplayMode.DUAL, SubtitleDisplayMode.fromName("BOGUS"))
    }

    @Test
    fun fromLegacyDual_migratesOldBooleanSetting() {
        assertEquals(SubtitleDisplayMode.DUAL, SubtitleDisplayMode.fromLegacyDual(true))
        assertEquals(SubtitleDisplayMode.TRANSLATED_ONLY, SubtitleDisplayMode.fromLegacyDual(false))
    }

    @Test
    fun primaryText_dualAndTranslatedOnly_preferTranslationWithOriginalFallback() {
        assertEquals("안녕", SubtitleDisplayMode.DUAL.primaryText("hello", "안녕"))
        assertEquals("hello", SubtitleDisplayMode.DUAL.primaryText("hello", ""))

        assertEquals("안녕", SubtitleDisplayMode.TRANSLATED_ONLY.primaryText("hello", "안녕"))
        assertEquals("hello", SubtitleDisplayMode.TRANSLATED_ONLY.primaryText("hello", "   "))
        assertEquals("", SubtitleDisplayMode.TRANSLATED_ONLY.primaryText("", ""))
    }

    @Test
    fun primaryText_originalOnly_prefersOriginalWithTranslationFallback() {
        assertEquals("hello", SubtitleDisplayMode.ORIGINAL_ONLY.primaryText("hello", "안녕"))
        assertEquals("안녕", SubtitleDisplayMode.ORIGINAL_ONLY.primaryText("", "안녕"))
        assertEquals("", SubtitleDisplayMode.ORIGINAL_ONLY.primaryText("  ", "  "))
    }

    @Test
    fun shouldShowOriginalSubline_onlyDualWithBothTexts() {
        assertTrue(SubtitleDisplayMode.DUAL.shouldShowOriginalSubline("hello", "안녕"))
        assertFalse(SubtitleDisplayMode.DUAL.shouldShowOriginalSubline("hello", ""))
        assertFalse(SubtitleDisplayMode.DUAL.shouldShowOriginalSubline("", "안녕"))
        assertFalse(SubtitleDisplayMode.TRANSLATED_ONLY.shouldShowOriginalSubline("hello", "안녕"))
        assertFalse(SubtitleDisplayMode.ORIGINAL_ONLY.shouldShowOriginalSubline("hello", "안녕"))
    }

    @Test
    fun styleConfig_labelsAndFlagsFollowDisplayMode() {
        val dual = SubtitleStyleConfig(displayMode = SubtitleDisplayMode.DUAL)
        val transOnly = SubtitleStyleConfig(displayMode = SubtitleDisplayMode.TRANSLATED_ONLY)
        val origOnly = SubtitleStyleConfig(displayMode = SubtitleDisplayMode.ORIGINAL_ONLY)

        assertEquals("원문+번역", dual.dualLabel())
        assertEquals("번역만", transOnly.dualLabel())
        assertEquals("원문만", origOnly.dualLabel())

        assertEquals("원문+번역", dual.displayModeLabel())
        assertEquals("원문만", origOnly.displayModeLabel())

        assertTrue(dual.dualSubtitle)
        assertFalse(transOnly.dualSubtitle)
        assertFalse(origOnly.dualSubtitle)

        assertTrue(dual.showOriginalLine())
        assertFalse(transOnly.showOriginalLine())
        assertTrue("원문만 모드에서는 원문을 보여준다", origOnly.showOriginalLine())
    }

    @Test
    fun styleConfig_copyAndNormalize_preserveDisplayMode() {
        val big = SubtitleStyleConfig.DEFAULT.copy(
            displayMode = SubtitleDisplayMode.ORIGINAL_ONLY,
            fontScale = 9f
        ).normalized()
        assertEquals(SubtitleDisplayMode.ORIGINAL_ONLY, big.displayMode)
        assertEquals(SubtitleStyleConfig.MAX_FONT_SCALE, big.fontScale, 0.0001f)

        val reset = SubtitleStyleConfig.DEFAULT
        assertEquals(SubtitleDisplayMode.DUAL, reset.displayMode)
    }

    @Test
    fun uiStyleSummary_includesCurrentDisplayMode() {
        val s = SubtitleStyleConfig(displayMode = SubtitleDisplayMode.ORIGINAL_ONLY)
        assertTrue(UiStyle.subtitleStyleSummary(s).contains("원문만"))
    }
}
