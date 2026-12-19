package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleTextUtilsTest {

    @Test
    fun normalizeLang_mapsNamesAndCodes() {
        assertEquals("ja", SubtitleTextUtils.normalizeLang("Japanese"))
        assertEquals("ja", SubtitleTextUtils.normalizeLang("ja"))
        assertEquals("ko", SubtitleTextUtils.normalizeLang("ko"))
        assertEquals("en", SubtitleTextUtils.normalizeLang("English"))
        assertEquals("zh", SubtitleTextUtils.normalizeLang("zh"))
        assertEquals("es", SubtitleTextUtils.normalizeLang("es"))
        assertEquals("fr", SubtitleTextUtils.normalizeLang("french"))
        assertEquals("auto", SubtitleTextUtils.normalizeLang("latin"))
        assertEquals("auto", SubtitleTextUtils.normalizeLang("und"))
        assertEquals("auto", SubtitleTextUtils.normalizeLang(""))
    }

    @Test
    fun resolveSourceLang_prefersUserThenDetectedThenDefault() {
        assertEquals("en", SubtitleTextUtils.resolveSourceLang("en", "ja"))
        assertEquals("ko", SubtitleTextUtils.resolveSourceLang("ko", null))
        assertEquals("ja", SubtitleTextUtils.resolveSourceLang("auto", "Japanese"))
        assertEquals("ja", SubtitleTextUtils.resolveSourceLang("auto", "unknown"))
        assertEquals("ja", SubtitleTextUtils.resolveSourceLang("auto", null))
        assertEquals("zh", SubtitleTextUtils.resolveSourceLang("auto", null, default = "zh"))
    }

    @Test
    fun insertSegmentSorted_keepsAscendingOrder() {
        val a = SubtitlePipeline.Segment(0, 1000, "a", "A")
        val b = SubtitlePipeline.Segment(2000, 3000, "b", "B")
        val c = SubtitlePipeline.Segment(1000, 2000, "c", "C")
        var track = SubtitleTextUtils.insertSegmentSorted(emptyList(), b)
        track = SubtitleTextUtils.insertSegmentSorted(track, a)
        track = SubtitleTextUtils.insertSegmentSorted(track, c)
        assertEquals(listOf(a, c, b), track)
    }

    @Test
    fun insertSegmentSorted_fastPathAppendsEqualStart() {
        val a = SubtitlePipeline.Segment(0, 1000, "a", "A")
        val b = SubtitlePipeline.Segment(1000, 2000, "b", "B")
        val same = SubtitlePipeline.Segment(1000, 1500, "c", "C")
        var track = SubtitleTextUtils.insertSegmentSorted(emptyList(), a)
        track = SubtitleTextUtils.insertSegmentSorted(track, b)
        track = SubtitleTextUtils.insertSegmentSorted(track, same)
        assertEquals(listOf(a, b, same), track)
    }

    @Test
    fun splitBySeparator_toleratesWhitespaceVariations() {
        val parts = SubtitleTextUtils.splitBySeparator(" 하나 ||| 둘|||  셋 ")
        assertEquals(listOf("하나", "둘", "셋"), parts)
    }

    @Test
    fun splitBySeparator_noSeparatorReturnsSingle() {
        assertEquals(listOf("hello"), SubtitleTextUtils.splitBySeparator("hello"))
        assertTrue(SubtitleTextUtils.splitBySeparator("").size == 1)
    }
}
