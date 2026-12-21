package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.3 디자인 토큰(딥 스페이스 글래스·그라디언트 보더·펄스·상태 요약) 테스트.
 */
class UiStyleV093Test {

    @Test
    fun glassPanelGradient_topBrighterThanBottom() {
        val g = UiStyle.glassPanelGradient()
        assertEquals(2, g.size)
        assertEquals(UiStyle.GLASS_PANEL_TOP, g[0])
        assertEquals(UiStyle.GLASS_PANEL_BOTTOM, g[1])
        assertTrue(UiStyle.relativeLuminance(g[0]) > UiStyle.relativeLuminance(g[1]))
    }

    @Test
    fun newTextColors_meetContrastOnGlassPanels() {
        for (bg in UiStyle.glassPanelGradient()) {
            assertTrue(UiStyle.meetsWcagAAA(UiStyle.TEXT_PRIMARY, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_SECONDARY, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_TERTIARY, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.ACCENT_TEAL, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.ACCENT_MINT, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.ACCENT_ROSE, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.ACCENT_SKY, bg))
        }
    }

    @Test
    fun accentBorderStops_fadeDownwards() {
        val stops = UiStyle.accentBorderStops()
        assertEquals(3, stops.size)
        var prev = 256
        for (c in stops) {
            val a = UiStyle.alphaOf(c)
            assertTrue("alpha=$a prev=$prev", a <= prev)
            prev = a
        }
        assertEquals(0x66, UiStyle.alphaOf(stops[0]))
        assertEquals(0x14, UiStyle.alphaOf(stops[2]))
    }

    @Test
    fun pulseAlpha_staysWithinRangeAndPeaksMidPeriod() {
        assertEquals(0.35f, UiStyle.pulseAlpha(0L), 0.0001f)
        assertEquals(1.0f, UiStyle.pulseAlpha(700L), 0.0001f)
        for (t in 0L..3000L step 23L) {
            val a = UiStyle.pulseAlpha(t)
            assertTrue(a in 0.35f..1.0f)
        }
    }

    @Test
    fun stageAccentColor_mapsAllStages() {
        assertEquals(UiStyle.LIVE_GREEN, UiStyle.stageAccentColor("listening"))
        assertEquals(UiStyle.ACCENT_SKY, UiStyle.stageAccentColor("transcribing"))
        assertEquals(UiStyle.ACCENT_AMBER, UiStyle.stageAccentColor("translating"))
        assertEquals(UiStyle.LIVE_RED, UiStyle.stageAccentColor("error"))
        assertEquals(UiStyle.TEXT_TERTIARY, UiStyle.stageAccentColor(""))
    }

    @Test
    fun badgeAndSummaryTexts_formatValues() {
        assertEquals("⏪ 이어보기 12:34", UiStyle.resumeBadgeText(754_000L))
        assertEquals("📄 대본 12줄", UiStyle.transcriptBadgeText(12))
        assertEquals("📄 대본 0줄", UiStyle.transcriptBadgeText(-3))
        assertEquals("PIP ON · 백오디오 ON", UiStyle.featureOptionsBadge(true, true))
        assertEquals("옵션 꺼짐", UiStyle.featureOptionsBadge(false, false))
        val summary = UiStyle.subtitleStyleSummary(
            SubtitleStyleConfig(fontScale = 1.25f, backgroundOpacity = 0.45f, maxLines = 3, displayMode = SubtitleDisplayMode.TRANSLATED_ONLY)
        )
        assertTrue(summary.contains("125%"))
        assertTrue(summary.contains("45%"))
        assertTrue(summary.contains("3줄"))
        assertTrue(summary.contains("번역만"))
    }

    @Test
    fun newPaletteValues_distinctFromExisting() {
        val set = setOf(
            UiStyle.GLASS_PANEL_TOP, UiStyle.GLASS_PANEL_BOTTOM,
            UiStyle.ACCENT_TEAL, UiStyle.ACCENT_ROSE, UiStyle.ACCENT_MINT
        )
        assertEquals(5, set.size)
        assertFalse(set.contains(UiStyle.BG_DEEP))
    }
}
