package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Test

class SrtUtilsTest {

    @Test
    fun formatTime_formatsAndClampsNegative() {
        assertEquals("00:00:00,000", SrtUtils.formatTime(0))
        assertEquals("00:00:01,005", SrtUtils.formatTime(1005))
        assertEquals("01:02:03,004", SrtUtils.formatTime(3723004))
        assertEquals("00:00:00,000", SrtUtils.formatTime(-500))
    }

    @Test
    fun shiftSrtText_positiveOffsetMovesTimestamps() {
        val srt = "1\n00:00:01,000 --> 00:00:02,500\n안녕\n\n"
        val shifted = SrtUtils.shiftSrtText(srt, 500)
        assertEquals("1\n00:00:01,500 --> 00:00:03,000\n안녕\n\n", shifted)
    }

    @Test
    fun shiftSrtText_negativeOffsetClampsAtZero() {
        val srt = "1\n00:00:01,000 --> 00:00:02,500\n안녕\n\n"
        val shifted = SrtUtils.shiftSrtText(srt, -1500)
        assertEquals("1\n00:00:00,000 --> 00:00:01,000\n안녕\n\n", shifted)
    }

    @Test
    fun shiftSrtText_ignoresNonTimestampLines() {
        val srt = "hello --> world\n00:00:00,500 --> 00:00:01,000\ntext\n"
        val shifted = SrtUtils.shiftSrtText(srt, 100)
        assertEquals("hello --> world\n00:00:00,600 --> 00:00:01,100\ntext\n", shifted)
    }
}
