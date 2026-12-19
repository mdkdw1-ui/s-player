package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroqParserTest {

    @Test
    fun groupWords_emptyInput() {
        assertTrue(GroqParser.groupWords(emptyList()).isEmpty())
    }

    @Test
    fun groupWords_splitsOnGapAndMaxDuration() {
        val words = listOf(
            GroqParser.TimedWord(0.0, 0.5, "Hello"),
            GroqParser.TimedWord(0.5, 1.0, " world"),   // 같은 세그먼트
            GroqParser.TimedWord(1.5, 2.0, "again"),    // 0.5s 갭 → 새 세그먼트
            GroqParser.TimedWord(2.0, 2.5, " more"),
            GroqParser.TimedWord(2.5, 9.0, " long"),
            GroqParser.TimedWord(9.0, 9.5, " tail")      // 누적 7.5초 > 6초 → 새 세그먼트
        )
        val out = GroqParser.groupWords(words, offsetMs = 1000L)
        assertEquals(3, out.size)
        assertEquals("Hello world", out[0].text)
        assertEquals(1000L, out[0].startMs)
        assertEquals(2000L, out[0].endMs)
        assertEquals("again more long", out[1].text)
        assertEquals("tail", out[2].text)
        assertEquals(10_500L, out[2].endMs)
    }

    @Test
    fun groupWords_filtersByAllowedRanges() {
        val words = listOf(
            GroqParser.TimedWord(0.0, 1.0, "bad"),
            GroqParser.TimedWord(2.0, 3.0, "good"),
            GroqParser.TimedWord(4.0, 5.0, "good2")
        )
        val out = GroqParser.groupWords(words, allowedRanges = listOf(1.9 to 3.1, 3.9 to 5.1))
        assertEquals(listOf("good", "good2"), out.map { it.text })
    }

    @Test
    fun groupWords_emptyAllowedRangesDropsAll() {
        val words = listOf(GroqParser.TimedWord(0.0, 1.0, "x"))
        assertTrue(GroqParser.groupWords(words, allowedRanges = emptyList()).isEmpty())
    }

    @Test
    fun groupWords_noFilterUsesAllWords() {
        val words = listOf(GroqParser.TimedWord(0.0, 1.0, "a"), GroqParser.TimedWord(1.0, 2.0, "b"))
        val out = GroqParser.groupWords(words, allowedRanges = null)
        assertEquals(1, out.size)
        assertEquals("ab", out[0].text)
    }

    @Test
    fun groupWords_sortsUnsortedInputByStart() {
        val words = listOf(
            GroqParser.TimedWord(2.0, 2.5, " later"),
            GroqParser.TimedWord(0.0, 0.5, "early")
        )
        val out = GroqParser.groupWords(words)
        assertEquals("early", out.first().text)
        assertEquals(0L, out.first().startMs)
    }
}
