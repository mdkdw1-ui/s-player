package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleCacheParseTest {

    @Test
    fun parseSrt_handlesCrlfAndMultilineText() {
        val srt = "1\r\n00:00:01,000 --> 00:00:02,000\r\n첫 번째 줄\r\n두 번째 줄\r\n\r\n" +
            "2\r\n00:00:03,500 --> 00:00:04,000\r\n안녕\r\n"
        val segments = SubtitleCache.parseSrt(srt)
        assertEquals(2, segments.size)
        assertEquals(1000L, segments[0].startMs)
        assertEquals(2000L, segments[0].endMs)
        assertEquals("첫 번째 줄 두 번째 줄", segments[0].translated)
        assertEquals(3500L, segments[1].startMs)
        assertEquals("안녕", segments[1].translated)
    }

    @Test
    fun parseSrt_malformedDoesNotCrash() {
        val segments = SubtitleCache.parseSrt("garbage\n\n1\nnot a time\nxx\n\n")
        assertTrue(segments.isEmpty())
        assertTrue(SubtitleCache.parseSrt("").isEmpty())
    }

    @Test
    fun parseSrt_skipsBlocksWithoutText() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\n\n\n2\n00:00:03,000 --> 00:00:04,000\nok\n"
        val segments = SubtitleCache.parseSrt(srt)
        assertEquals(1, segments.size)
        assertEquals("ok", segments[0].translated)
    }
}
