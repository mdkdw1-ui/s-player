package com.mdkdw1.splayer

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v0.8.5 LogBus 포맷/버퍼링/리스너 테스트.
 * - 포맷: `[HH:mm:ss][TAG] 메시지`
 * - 버퍼: 최대 200줄 유지, 오래된 줄부터 제거
 * - 리스너: 새 로그마다 스냅샷 전달, 리스너 예외가 기록을 막지 않음
 */
class LogBusTest {

    @Before
    fun setUp() {
        LogBus.clear()
    }

    @After
    fun tearDown() {
        LogBus.clear()
    }

    @Test
    fun formatLine_matchesBracketFormat() {
        assertEquals("[12:34:56][CAP] rawRms=0.0123", LogBus.formatLine("12:34:56", "CAP", "rawRms=0.0123"))
    }

    @Test
    fun appendLine_keepsInsertionOrder() {
        var buf = emptyList<String>()
        buf = LogBus.appendLine(buf, "a", max = 3)
        buf = LogBus.appendLine(buf, "b", max = 3)
        assertEquals(listOf("a", "b"), buf)
    }

    @Test
    fun appendLine_dropsOldestWhenFull() {
        val buf = LogBus.appendLine(listOf("1", "2", "3"), "4", max = 3)
        assertEquals(listOf("2", "3", "4"), buf)
    }

    @Test
    fun appendLine_defaultMax_is200() {
        var buf = emptyList<String>()
        for (i in 1..250) buf = LogBus.appendLine(buf, "line-$i")
        assertEquals(LogBus.MAX_LINES, buf.size)
        assertEquals(200, buf.size)
        assertEquals("line-51", buf.first())
        assertEquals("line-250", buf.last())
    }

    @Test
    fun appendLine_zeroOrNegativeMax_returnsEmpty() {
        assertTrue(LogBus.appendLine(listOf("x"), "y", max = 0).isEmpty())
        assertTrue(LogBus.appendLine(listOf("x"), "y", max = -5).isEmpty())
    }

    @Test
    fun tail_returnsLastCountLinesOnly() {
        val all = listOf("a", "b", "c", "d")
        assertEquals(listOf("c", "d"), LogBus.tail(all, 2))
        assertEquals(all, LogBus.tail(all, 10))
        assertTrue(LogBus.tail(all, 0).isEmpty())
        assertTrue(LogBus.tail(all, -1).isEmpty())
    }

    @Test
    fun tail_returnsCopyNotBackedView() {
        val all = mutableListOf("a", "b", "c")
        val t = LogBus.tail(all, 2)
        all.add("d")
        assertEquals(listOf("b", "c"), t)
    }

    @Test
    fun copyText_joinsWithNewline() {
        assertEquals("a\nb\nc", LogBus.copyText(listOf("a", "b", "c")))
        assertEquals("", LogBus.copyText(emptyList()))
    }

    @Test
    fun log_appendsFormattedLineToStateFlow() {
        LogBus.log("CAP", "RECORD_AUDIO 권한 없음 — 오디오 캡처 불가")
        val lines = LogBus.lines.value
        assertEquals(1, lines.size)
        assertTrue(
            lines[0].matches(
                Regex("""\[\d{2}:\d{2}:\d{2}]\[CAP] RECORD_AUDIO 권한 없음 — 오디오 캡처 불가""")
            )
        )
    }

    @Test
    fun log_buffersAtMostMaxLines() {
        for (i in 1..205) LogBus.log("T", "m$i")
        val lines = LogBus.lines.value
        assertEquals(LogBus.MAX_LINES, lines.size)
        assertTrue(lines.first().endsWith("] m6"))
        assertTrue(lines.last().endsWith("] m205"))
    }

    @Test
    fun listener_receivesSnapshotOnEachLog() {
        val received = mutableListOf<List<String>>()
        val listener: (List<String>) -> Unit = { received.add(it) }
        LogBus.addListener(listener)
        try {
            LogBus.log("A", "one")
            LogBus.log("A", "two")
            assertEquals(2, received.size)
            assertEquals(1, received[0].size)
            assertEquals(2, received[1].size)
            assertTrue(received[1][0].endsWith("] one"))
            assertTrue(received[1][1].endsWith("] two"))
        } finally {
            LogBus.removeListener(listener)
        }
    }

    @Test
    fun removeListener_stopsNotifications() {
        val received = mutableListOf<List<String>>()
        val listener: (List<String>) -> Unit = { received.add(it) }
        LogBus.addListener(listener)
        LogBus.log("A", "one")
        LogBus.removeListener(listener)
        LogBus.log("A", "two")
        assertEquals(1, received.size)
    }

    @Test
    fun throwingListener_doesNotBlockOtherListenersOrLogging() {
        val bad: (List<String>) -> Unit = { throw RuntimeException("boom") }
        val seen = mutableListOf<List<String>>()
        val good: (List<String>) -> Unit = { seen.add(it) }
        LogBus.addListener(bad)
        LogBus.addListener(good)
        try {
            LogBus.log("X", "ok")
            assertEquals(1, seen.size)
            assertEquals(1, LogBus.lines.value.size)
        } finally {
            LogBus.removeListener(bad)
            LogBus.removeListener(good)
        }
    }

    @Test
    fun clear_emptiesBuffer() {
        LogBus.log("X", "a")
        LogBus.clear()
        assertTrue(LogBus.lines.value.isEmpty())
    }
}
