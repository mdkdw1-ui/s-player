package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.8.6 LiveBridge 스타일 문맥 이어보기 자막 히스토리 링버퍼 테스트.
 * - 최근 확정 문장 링버퍼 (capacity 유지, 오래된 것부터 제거)
 * - 중복 방지 (연속 동일 문장/공백 정규화 후 동일 문장)
 * - contextFor: 확정/중간 인식에 따른 "직전 문맥" 문장 계산
 */
class SubtitleHistoryBufferTest {

    @Test
    fun defaultCapacity_isThree() {
        assertEquals(3, SubtitleHistoryBuffer.DEFAULT_CAPACITY)
        val buf = SubtitleHistoryBuffer()
        assertEquals(0, buf.size)
        assertNull(buf.latest())
        assertNull(buf.previous())
    }

    @Test
    fun push_storesFinalizedLinesInOrder() {
        val buf = SubtitleHistoryBuffer()
        assertTrue(buf.push("첫 문장"))
        assertTrue(buf.push("둘째 문장"))
        assertEquals(listOf("첫 문장", "둘째 문장"), buf.snapshot())
        assertEquals("둘째 문장", buf.latest())
        assertEquals("첫 문장", buf.previous())
        assertEquals(2, buf.size)
    }

    @Test
    fun push_trimsAndCollapsesWhitespace() {
        val buf = SubtitleHistoryBuffer()
        assertTrue(buf.push("  hello   world \n"))
        assertEquals("hello world", buf.latest())
        assertEquals("hello world", SubtitleHistoryBuffer.normalizeText(" hello  \t world "))
    }

    @Test
    fun push_ignoresBlankLines() {
        val buf = SubtitleHistoryBuffer()
        assertFalse(buf.push(""))
        assertFalse(buf.push("   \n\t "))
        assertEquals(0, buf.size)
        assertNull(buf.latest())
    }

    @Test
    fun push_dedupesConsecutiveDuplicates() {
        val buf = SubtitleHistoryBuffer()
        assertTrue(buf.push("같은 문장"))
        assertFalse(buf.push("같은 문장"))
        assertFalse(buf.push("  같은   문장 "))
        assertEquals(1, buf.size)
        assertEquals("같은 문장", buf.latest())
        assertNull(buf.previous())
    }

    @Test
    fun push_allowsNonConsecutiveRepeat() {
        val buf = SubtitleHistoryBuffer()
        assertTrue(buf.push("A"))
        assertTrue(buf.push("B"))
        assertTrue(buf.push("A"))
        assertEquals(listOf("A", "B", "A"), buf.snapshot())
    }

    @Test
    fun push_ringBuffer_dropsOldestBeyondCapacity() {
        val buf = SubtitleHistoryBuffer(capacity = 3)
        buf.push("1")
        buf.push("2")
        buf.push("3")
        buf.push("4")
        assertEquals(listOf("2", "3", "4"), buf.snapshot())
        assertEquals("4", buf.latest())
        assertEquals("3", buf.previous())
        assertEquals(3, buf.size)
    }

    @Test
    fun customCapacity_oneLine() {
        val buf = SubtitleHistoryBuffer(capacity = 1)
        assertTrue(buf.push("A"))
        assertTrue(buf.push("B"))
        assertEquals(listOf("B"), buf.snapshot())
        assertNull(buf.previous())
        assertEquals("B", buf.latest())
    }

    @Test
    fun constructor_rejectsNonPositiveCapacity() {
        for (bad in listOf(0, -1)) {
            var threw = false
            try {
                SubtitleHistoryBuffer(bad)
            } catch (e: IllegalArgumentException) {
                threw = true
            }
            assertTrue("capacity=$bad should throw", threw)
        }
    }

    @Test
    fun last_returnsMostRecentInOrder() {
        val buf = SubtitleHistoryBuffer()
        buf.push("1")
        buf.push("2")
        buf.push("3")
        assertEquals(listOf("2", "3"), buf.last(2))
        assertEquals(listOf("1", "2", "3"), buf.last(10))
        assertEquals(emptyList<String>(), buf.last(0))
        assertEquals(emptyList<String>(), buf.last(-3))
    }

    @Test
    fun clear_emptiesBuffer() {
        val buf = SubtitleHistoryBuffer()
        buf.push("A")
        buf.push("B")
        buf.clear()
        assertEquals(0, buf.size)
        assertNull(buf.latest())
        assertNull(buf.previous())
        assertEquals(emptyList<String>(), buf.snapshot())
    }

    // ===== contextFor: 문맥 이어보기 =====

    @Test
    fun contextFor_firstFinal_hasNoContext() {
        val buf = SubtitleHistoryBuffer()
        assertNull(buf.contextFor("첫 문장", isFinal = true))
        assertEquals("첫 문장", buf.latest())
    }

    @Test
    fun contextFor_newFinal_returnsPreviousFinal() {
        val buf = SubtitleHistoryBuffer()
        buf.contextFor("첫 문장", isFinal = true)
        assertEquals("첫 문장", buf.contextFor("둘째 문장", isFinal = true))
        assertEquals("둘째 문장", buf.contextFor("셋째 문장", isFinal = true))
    }

    @Test
    fun contextFor_repeatedFinal_doesNotDuplicateAndKeepsContext() {
        val buf = SubtitleHistoryBuffer()
        buf.contextFor("첫 문장", isFinal = true)
        buf.contextFor("둘째 문장", isFinal = true)
        // 같은 문장이 다시 확정돼도 중복으로 쌓이지 않고 문맥은 첫 문장 유지
        assertEquals("첫 문장", buf.contextFor("둘째 문장", isFinal = true))
        assertEquals(listOf("첫 문장", "둘째 문장"), buf.snapshot())
    }

    @Test
    fun contextFor_interimLine_showsLastFinalAsContextWithoutPushing() {
        val buf = SubtitleHistoryBuffer()
        buf.contextFor("첫 문장", isFinal = true)
        // 중간 인식 문장은 히스토리에 쌓지 않고, 직전 확정 문장을 문맥으로 보여 준다
        assertEquals("첫 문장", buf.contextFor("둘째 문장 인식 중…", isFinal = false))
        assertEquals(listOf("첫 문장"), buf.snapshot())
        // 그 문장이 확정되면 비로소 히스토리에 쌓이고 문맥은 첫 문장
        assertEquals("첫 문장", buf.contextFor("둘째 문장", isFinal = true))
        assertEquals(listOf("첫 문장", "둘째 문장"), buf.snapshot())
        // 다음 중간 문장의 문맥은 둘째 문장
        assertEquals("둘째 문장", buf.contextFor("셋째 문장 인식 중…", isFinal = false))
    }

    @Test
    fun contextFor_interimSameAsLatestFinal_returnsPrevious() {
        val buf = SubtitleHistoryBuffer()
        buf.contextFor("첫 문장", isFinal = true)
        buf.contextFor("둘째 문장", isFinal = true)
        assertEquals("첫 문장", buf.contextFor("둘째 문장", isFinal = false))
        assertEquals(2, buf.size)
    }

    @Test
    fun contextFor_emptyText_doesNotPush() {
        val buf = SubtitleHistoryBuffer()
        buf.contextFor("첫 문장", isFinal = true)
        assertEquals("첫 문장", buf.contextFor("   ", isFinal = true))
        assertEquals(1, buf.size)
    }

    @Test
    fun contextFor_longConversation_ringBufferKeepsRecentContext() {
        val buf = SubtitleHistoryBuffer(capacity = 3)
        val lines = listOf("1", "2", "3", "4", "5")
        var lastCtx: String? = null
        for (l in lines) lastCtx = buf.contextFor(l, isFinal = true)
        assertEquals("4", lastCtx)
        assertEquals(listOf("3", "4", "5"), buf.snapshot())
    }
}
