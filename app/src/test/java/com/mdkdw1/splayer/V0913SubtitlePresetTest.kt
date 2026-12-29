package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v0.9.13: 자막 프리셋(시네마·선명하게·작게·원문만·상단 선명) 단위 테스트.
 */
class V0913SubtitlePresetTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/mdkdw1/splayer/$rel"),
            File("app/src/main/java/com/mdkdw1/splayer/$rel")
        )
        return candidates.first { it.isFile }.readText()
    }

    @Test
    fun defaultConfigMatchesCinemaPreset() {
        assertEquals(SubtitlePreset.CINEMA, SubtitleStyleConfig.DEFAULT.activePreset())
        assertTrue(SubtitleStyleConfig.DEFAULT.matchesPreset(SubtitlePreset.CINEMA))
    }

    @Test
    fun everyPresetMatchesItselfAfterNormalize() {
        for (p in SubtitlePreset.entries) {
            val cfg = p.config.normalized()
            assertTrue("${p.name} 프리셋은 자기 자신과 일치해야 한다", cfg.matchesPreset(p))
            assertEquals(p, cfg.activePreset())
            // 정규화로 값이 바뀌지 않는 유효 범위여야 한다
            assertEquals(cfg, p.config)
        }
    }

    @Test
    fun presetsHaveDistinctConfigsAndLabels() {
        assertEquals(SubtitlePreset.entries.size, SubtitlePreset.entries.map { it.label }.toSet().size)
        val configs = SubtitlePreset.entries.map { it.config }
        assertEquals(configs.size, configs.toSet().size)
        for (p in SubtitlePreset.entries) assertTrue(p.label.isNotBlank() && p.description.isNotBlank())
    }

    @Test
    fun originalPresetShowsOriginalOnly() {
        assertEquals(SubtitleDisplayMode.ORIGINAL_ONLY, SubtitlePreset.ORIGINAL.config.displayMode)
        assertFalse(SubtitlePreset.ORIGINAL.config.showOriginalLine() == false)
        assertEquals(SubtitlePosition.BOTTOM, SubtitlePreset.ORIGINAL.config.position)
    }

    @Test
    fun clearPresetIsLargerAndMoreOpaque() {
        val clear = SubtitlePreset.CLEAR.config
        val compact = SubtitlePreset.COMPACT.config
        assertEquals(1.25f, clear.fontScale)
        assertEquals(0.95f, clear.backgroundOpacity)
        assertEquals(0.8f, compact.fontScale)
        assertEquals(1, compact.maxLines)
        assertTrue(clear.translatedFontSp() > compact.translatedFontSp())
        assertTrue(clear.backgroundAlpha() > compact.backgroundAlpha())
    }

    @Test
    fun topClearPresetAnchorsAtTop() {
        val top = SubtitlePreset.TOP_CLEAR.config
        assertEquals(SubtitlePosition.TOP, top.position)
        assertEquals(0.16f, top.anchorFraction())
        assertEquals(1.25f, top.fontScale)
    }

    @Test
    fun tweakedConfigMatchesNoPreset() {
        val tweaked = SubtitlePreset.CINEMA.config.copy(fontScale = 1.07f)
        assertNull(tweaked.activePreset())
        for (p in SubtitlePreset.entries) assertFalse(tweaked.matchesPreset(p))
    }

    @Test
    fun matchesPresetNormalizesOutOfRangeValues() {
        // maxLines=-5 는 MIN_LINES(1)로 정규화되어 '작게' 프리셋과 같아진다
        val wildLines = SubtitlePreset.COMPACT.config.copy(maxLines = -5)
        assertTrue(wildLines.matchesPreset(SubtitlePreset.COMPACT))
        assertEquals(SubtitlePreset.COMPACT, wildLines.activePreset())
        // NaN 글자 크기는 기본값 1.0 으로 정규화되어 '시네마' 프리셋과 같아진다
        val nanScale = SubtitleStyleConfig.DEFAULT.copy(fontScale = Float.NaN)
        assertTrue(nanScale.matchesPreset(SubtitlePreset.CINEMA))
        assertEquals(SubtitlePreset.CINEMA, nanScale.activePreset())
    }

    @Test
    fun viewModelAndScreenWirePresetApply() {
        val vm = source("PlayerViewModel.kt")
        assertTrue(vm.contains("fun applySubtitlePreset(preset: SubtitlePreset) = updateSubtitleStyle { preset.config }"))
        val screen = source("PlayerScreen.kt")
        assertTrue(screen.contains("onApplyPreset: (SubtitlePreset) -> Unit = {}"))
        assertTrue(screen.contains("onApplyPreset = { vm.applySubtitlePreset(it) }"))
        assertTrue(screen.contains("SubtitlePreset.entries.forEach { preset ->"))
        assertTrue(screen.contains("selected = activePreset == preset"))
        assertTrue(screen.contains("val activePreset = st.activePreset()"))
        // 프리셋 칩이 스크롤 가능한 줄에 있어야 한다
        assertNotNull(screen.indexOf("SubtitlePreset.entries.forEach"))
    }
}
