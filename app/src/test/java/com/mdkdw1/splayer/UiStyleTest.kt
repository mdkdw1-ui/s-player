package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.8.4 디자인 시스템(대비·그라디언트·스크림·LIVE 점멸·배지) 순수 로직 테스트.
 */
class UiStyleTest {

    // ===== WCAG 대비 계산 =====

    @Test
    fun contrastRatio_blackOnWhite_is21() {
        val ratio = UiStyle.contrastRatio(0xFFFFFFFF.toInt(), 0xFF000000.toInt())
        assertEquals(21.0, ratio, 0.01)
    }

    @Test
    fun contrastRatio_sameColor_is1() {
        val ratio = UiStyle.contrastRatio(UiStyle.PANEL_TOP, UiStyle.PANEL_TOP)
        assertEquals(1.0, ratio, 0.0001)
    }

    @Test
    fun contrastRatio_isSymmetric() {
        val a = UiStyle.contrastRatio(UiStyle.TEXT_PRIMARY, UiStyle.PANEL_BOTTOM)
        val b = UiStyle.contrastRatio(UiStyle.PANEL_BOTTOM, UiStyle.TEXT_PRIMARY)
        assertEquals(a, b, 0.0001)
    }

    @Test
    fun relativeLuminance_black0_white1() {
        assertEquals(0.0, UiStyle.relativeLuminance(0xFF000000.toInt()), 0.0001)
        assertEquals(1.0, UiStyle.relativeLuminance(0xFFFFFFFF.toInt()), 0.0001)
    }

    @Test
    fun relativeLuminance_increasesWithGray() {
        val dark = UiStyle.relativeLuminance(0xFF303030.toInt())
        val mid = UiStyle.relativeLuminance(0xFF808080.toInt())
        val light = UiStyle.relativeLuminance(0xFFD0D0D0.toInt())
        assertTrue(dark < mid && mid < light)
    }

    // ===== 버튼/그라디언트 대비 (WCAG AA) =====

    @Test
    fun whiteTextOnGradientButton_meetsAA() {
        for (bg in UiStyle.buttonGradient()) {
            assertTrue(
                "흰 글씨 대비 부족: ${Integer.toHexString(bg)}",
                UiStyle.meetsWcagAA(0xFFFFFFFF.toInt(), bg)
            )
        }
    }

    @Test
    fun primaryTextOnPanelGradient_meetsAAA() {
        for (bg in UiStyle.panelGradient()) {
            assertTrue(UiStyle.meetsWcagAAA(UiStyle.TEXT_PRIMARY, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_SECONDARY, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_TERTIARY, bg))
        }
    }

    @Test
    fun whiteTextOnHeroGradient_meetsAA() {
        for (bg in UiStyle.heroGradient()) {
            assertTrue(UiStyle.meetsWcagAA(0xFFFFFFFF.toInt(), bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_SECONDARY, bg))
            assertTrue(UiStyle.meetsWcagAA(UiStyle.LIVE_GREEN, bg))
        }
    }

    @Test
    fun liveColorsOnDarkBackgrounds_meetAA() {
        assertTrue(UiStyle.meetsWcagAA(UiStyle.LIVE_GREEN, UiStyle.BG_MID))
        assertTrue(UiStyle.meetsWcagAA(UiStyle.LIVE_RED, UiStyle.BG_DEEP))
        assertTrue(UiStyle.meetsWcagAA(UiStyle.ACCENT_SKY, UiStyle.HERO_BOTTOM))
        assertTrue(UiStyle.meetsWcagAA(UiStyle.ACCENT_AMBER, UiStyle.PANEL_BOTTOM))
    }

    @Test
    fun onBrightTextOnLightAccent_meetsAA() {
        assertTrue(UiStyle.meetsWcagAA(UiStyle.TEXT_ON_BRIGHT, UiStyle.ACCENT_INDIGO_LIGHT))
    }

    @Test
    fun floatingSubtitleColors_highContrastOnDarkGlass() {
        assertTrue(UiStyle.meetsWcagAAA(UiStyle.floatingTranslatedColor(true), UiStyle.GLASS_BOTTOM_RGB))
        assertTrue(UiStyle.meetsWcagAAA(UiStyle.floatingTranslatedColor(false), UiStyle.GLASS_BOTTOM_RGB))
        assertTrue(UiStyle.meetsWcagAA(UiStyle.floatingOriginalColor(), UiStyle.GLASS_BOTTOM_RGB))
        assertTrue(UiStyle.meetsWcagAA(UiStyle.floatingPreviewColor(), UiStyle.GLASS_BOTTOM_RGB))
    }

    @Test
    fun wcagAA_largeTextThresholdIs3() {
        // VIOLET on BG_DEEP ≈ 3.4 → 큰 글씨 AA 통과, 일반 글씨 AA 실패
        val ratio = UiStyle.contrastRatio(UiStyle.ACCENT_VIOLET, UiStyle.BG_DEEP)
        assertTrue(ratio in 3.0..4.5)
        assertTrue(UiStyle.meetsWcagAA(UiStyle.ACCENT_VIOLET, UiStyle.BG_DEEP, largeText = true))
        assertFalse(UiStyle.meetsWcagAA(UiStyle.ACCENT_VIOLET, UiStyle.BG_DEEP, largeText = false))
        assertFalse(UiStyle.meetsWcagAAA(UiStyle.ACCENT_VIOLET, UiStyle.BG_DEEP, largeText = true))
    }

    // ===== 알파/그라디언트 =====

    @Test
    fun alpha_replacesAlphaAndPreservesRgb() {
        val out = UiStyle.alpha(0xFF123456.toInt(), 205)
        assertEquals(205, UiStyle.alphaOf(out))
        assertEquals(0x12, UiStyle.red(out))
        assertEquals(0x34, UiStyle.green(out))
        assertEquals(0x56, UiStyle.blue(out))
    }

    @Test
    fun alpha_clampsOutOfRange() {
        assertEquals(0, UiStyle.alphaOf(UiStyle.alpha(0xFF123456.toInt(), -10)))
        assertEquals(255, UiStyle.alphaOf(UiStyle.alpha(0xFF123456.toInt(), 999)))
    }

    @Test
    fun glassGradient_deepDarkVerticalGradient() {
        val colors = UiStyle.glassGradient(205)
        assertEquals(2, colors.size)
        assertEquals(205, UiStyle.alphaOf(colors[0]))
        assertEquals(205, UiStyle.alphaOf(colors[1]))
        // 위가 아래보다 밝고, 둘 다 매우 어두운 남색 계열
        assertTrue(UiStyle.relativeLuminance(colors[0]) > UiStyle.relativeLuminance(colors[1]))
        assertTrue(UiStyle.relativeLuminance(colors[0]) < 0.05)
        assertTrue(UiStyle.blue(colors[0]) > UiStyle.red(colors[0]))
        // alpha 0 이면 완전 투명
        assertEquals(0, UiStyle.alphaOf(UiStyle.glassGradient(0)[0]))
    }

    @Test
    fun heroGradient_hasThreeStops_deepToIndigo() {
        val g = UiStyle.heroGradient()
        assertEquals(3, g.size)
        assertTrue(UiStyle.relativeLuminance(g[0]) < UiStyle.relativeLuminance(g[2]))
        // 푸른 계열 (B > R)
        for (c in g) assertTrue(UiStyle.blue(c) > UiStyle.red(c))
    }

    @Test
    fun panelGradient_topBrighterThanBottom() {
        val g = UiStyle.panelGradient()
        assertEquals(2, g.size)
        assertTrue(UiStyle.relativeLuminance(g[0]) > UiStyle.relativeLuminance(g[1]))
    }

    // ===== 하단 스크림 =====

    @Test
    fun scrimAlpha_isMonotonicallyIncreasingDownwards() {
        var prev = -1
        for (i in 0..100) {
            val a = UiStyle.scrimAlphaAt(i / 100f)
            assertTrue("index $i: $a < $prev", a >= prev)
            prev = a
        }
        assertEquals(0, UiStyle.scrimAlphaAt(0f))
        assertEquals(0xE6, UiStyle.scrimAlphaAt(1f))
    }

    @Test
    fun scrimAlpha_coercesOutOfRangeAndNaN() {
        assertEquals(0, UiStyle.scrimAlphaAt(-5f))
        assertEquals(0, UiStyle.scrimAlphaAt(Float.NaN))
        assertEquals(0xE6, UiStyle.scrimAlphaAt(5f))
    }

    @Test
    fun scrimColor_isBlackWithInterpolatedAlpha() {
        for (f in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val c = UiStyle.scrimColorAt(f)
            assertEquals(0, UiStyle.red(c))
            assertEquals(0, UiStyle.green(c))
            assertEquals(0, UiStyle.blue(c))
            assertEquals(UiStyle.scrimAlphaAt(f), UiStyle.alphaOf(c))
        }
    }

    @Test
    fun scrimStops_coverZeroToOne() {
        val stops = UiStyle.scrimStops()
        assertTrue(stops.size >= 3)
        assertEquals(0f, stops.first().first, 0.0001f)
        assertEquals(1f, stops.last().first, 0.0001f)
        for (i in 1 until stops.size) {
            assertTrue(UiStyle.alphaOf(stops[i].second) >= UiStyle.alphaOf(stops[i - 1].second))
        }
    }

    // ===== LIVE 점멸 =====

    @Test
    fun liveDotAlpha_startsAtMin_peaksAtHalfPeriod() {
        assertEquals(UiStyle.LIVE_DOT_ALPHA_MIN, UiStyle.liveDotAlpha(0L), 0.0001f)
        assertEquals(UiStyle.LIVE_DOT_ALPHA_MAX, UiStyle.liveDotAlpha(UiStyle.LIVE_DOT_PERIOD_MS / 2), 0.0001f)
        // 한 주기 뒤에는 다시 최소
        assertEquals(UiStyle.LIVE_DOT_ALPHA_MIN, UiStyle.liveDotAlpha(UiStyle.LIVE_DOT_PERIOD_MS), 0.0001f)
    }

    @Test
    fun liveDotAlpha_staysInRange_allTimes() {
        for (t in 0L..3000L step 17L) {
            val a = UiStyle.liveDotAlpha(t)
            assertTrue("t=$t alpha=$a", a >= UiStyle.LIVE_DOT_ALPHA_MIN - 0.0001f && a <= UiStyle.LIVE_DOT_ALPHA_MAX + 0.0001f)
        }
    }

    @Test
    fun liveDotAlpha_handlesNegativeAndZeroPeriod() {
        val a = UiStyle.liveDotAlpha(-450L)
        assertTrue(a >= UiStyle.LIVE_DOT_ALPHA_MIN && a <= UiStyle.LIVE_DOT_ALPHA_MAX)
        assertEquals(UiStyle.LIVE_DOT_ALPHA_MAX, UiStyle.liveDotAlpha(100L, periodMs = 0L), 0.0001f)
    }

    // ===== 배지/캡슐 문구 =====

    @Test
    fun formatSpeed_trimsTrailingZero() {
        assertEquals("4.0x", UiStyle.formatSpeed(4.0f))
        assertEquals("2.0x", UiStyle.formatSpeed(2.0f))
        assertEquals("1.25x", UiStyle.formatSpeed(1.25f))
        assertEquals("2.5x", UiStyle.formatSpeed(2.5f))
        assertEquals("1.0x", UiStyle.formatSpeed(1.0f))
    }

    @Test
    fun formatSpeed_clampsAndHandlesNaN() {
        assertEquals("1.0x", UiStyle.formatSpeed(Float.NaN))
        assertEquals("4.0x", UiStyle.formatSpeed(9.0f))
    }

    @Test
    fun liveCapsuleText_showsLanguageAndSpeedCorrection() {
        assertEquals("자동 감지 · 4.0x 보정", UiStyle.liveCapsuleText("자동 감지", 4.0f))
        assertEquals("영어 · 1.0x", UiStyle.liveCapsuleText("영어", 1.0f))
        assertEquals("자동 감지 · 1.0x", UiStyle.liveCapsuleText("   ", 1.0f))
    }

    @Test
    fun correctionCapsuleText_marksOnlyActiveCorrection() {
        assertEquals("1.0x", UiStyle.correctionCapsuleText(1.0f))
        assertEquals("2.0x 보정", UiStyle.correctionCapsuleText(2.0f))
        assertEquals("4.0x 보정", UiStyle.correctionCapsuleText(4.0f))
    }

    @Test
    fun speedHudText_hiddenAtNormalSpeed() {
        assertNull(UiStyle.speedHudText(1.0f))
        assertNull(UiStyle.speedHudText(1.02f))
        assertNull(UiStyle.speedHudText(Float.NaN))
        assertEquals("▶ 1.25x 배속", UiStyle.speedHudText(1.25f))
        assertEquals("▶ 4.0x 배속", UiStyle.speedHudText(4.0f))
    }

    @Test
    fun mutedHudText_onlyWhenMuted() {
        assertNull(UiStyle.mutedHudText(false))
        assertNotNull(UiStyle.mutedHudText(true))
        assertTrue(UiStyle.mutedHudText(true)!!.contains("무음"))
    }

    @Test
    fun slimToggleLabel_differsByState() {
        val collapsed = UiStyle.slimToggleLabel(true)
        val expanded = UiStyle.slimToggleLabel(false)
        assertNotEquals(collapsed, expanded)
        assertTrue(collapsed.contains("컨트롤"))
        assertTrue(expanded.contains("접기"))
    }

    @Test
    fun chipTextColor_meetsAAInBothStates() {
        assertEquals(0xFFFFFFFF.toInt(), UiStyle.chipTextColor(true))
        assertEquals(UiStyle.TEXT_SECONDARY, UiStyle.chipTextColor(false))
        assertTrue(UiStyle.meetsWcagAA(UiStyle.chipTextColor(true), UiStyle.ACCENT_INDIGO))
        assertTrue(UiStyle.meetsWcagAA(UiStyle.chipTextColor(true), UiStyle.ACCENT_VIOLET))
        assertTrue(UiStyle.meetsWcagAA(UiStyle.chipTextColor(false), UiStyle.PANEL_TOP))
    }

    @Test
    fun floatingSubtitleColors_distinguishFinalAndOriginal() {
        assertEquals(0xFFFFFFFF.toInt(), UiStyle.floatingTranslatedColor(true))
        assertNotEquals(UiStyle.floatingTranslatedColor(true), UiStyle.floatingTranslatedColor(false))
        // 원문은 번역문보다 한 톤 낮은 밝기
        assertTrue(
            UiStyle.relativeLuminance(UiStyle.floatingOriginalColor()) <
                UiStyle.relativeLuminance(UiStyle.floatingTranslatedColor(true))
        )
    }
}
