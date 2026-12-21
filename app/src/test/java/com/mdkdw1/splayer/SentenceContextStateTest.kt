package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.6 문맥 이어 번역 결과가 자막 히스토리(이전 문맥 줄)와 대본에
 * 중복 줄 없이 깔끔히 반영되는지 검증한다.
 */
class SentenceContextStateTest {

    // ===== SubtitleHistoryBuffer (플로팅 자막창 이전 문맥 줄) =====

    @Test
    fun historyBuffer_replaceLast_replacesPreviousSentenceWithoutDuplicate() {
        val buf = SubtitleHistoryBuffer()
        buf.push("첫 문장입니다.")
        buf.push("둘째 문장은")

        // 합쳐진 번역이 확정되면 직전 확정 문장을 교체한다.
        val ctx = buf.contextFor("둘째 문장은 이어집니다.", isFinal = true, replacesPrevious = true)
        assertEquals(listOf("첫 문장입니다.", "둘째 문장은 이어집니다."), buf.snapshot())
        assertEquals("첫 문장입니다.", ctx)
    }

    @Test
    fun historyBuffer_replaceLast_keepsSingleLineWhenChainedRepeatedly() {
        val buf = SubtitleHistoryBuffer()
        buf.push("앞 문장.")
        buf.push("가운데")
        buf.contextFor("가운데 이어짐", isFinal = true, replacesPrevious = true)
        val ctx = buf.contextFor("가운데 이어짐 끝.", isFinal = true, replacesPrevious = true)
        assertEquals(listOf("앞 문장.", "가운데 이어짐 끝."), buf.snapshot())
        assertEquals("앞 문장.", ctx)
    }

    @Test
    fun historyBuffer_replaceLast_onEmptyBufferAddsSentence() {
        val buf = SubtitleHistoryBuffer()
        assertTrue(buf.replaceLast("첫 문장"))
        assertEquals(listOf("첫 문장"), buf.snapshot())
        assertFalse(buf.replaceLast("   "))
        assertEquals(listOf("첫 문장"), buf.snapshot())
    }

    @Test
    fun historyBuffer_defaultContextForUnchanged() {
        val buf = SubtitleHistoryBuffer()
        buf.push("A")
        val ctx = buf.contextFor("B", isFinal = true)
        assertEquals(listOf("A", "B"), buf.snapshot())
        assertEquals("A", ctx)
    }

    @Test
    fun historyBuffer_partialCueDoesNotPushOrReplace() {
        val buf = SubtitleHistoryBuffer()
        buf.push("확정 문장")
        val ctx = buf.contextFor("중간 인식", isFinal = false, replacesPrevious = true)
        assertEquals(listOf("확정 문장"), buf.snapshot())
        assertEquals("확정 문장", ctx)
    }

    // ===== TranscriptSession (대본 타임라인) =====

    @Test
    fun transcriptSession_replacesPreviousLineWithMergedSentence() {
        val session = TranscriptSession()
        assertTrue(session.add("I went to the store and", "나는 가게에 갔고", 1_000L, 2_500L))
        assertTrue(session.add(
            "I went to the store and bought some milk.",
            "나는 가게에 가서 우유를 샀다.",
            1_000L,
            4_200L,
            replacesPrevious = true
        ))
        val snap = session.snapshot()
        assertEquals(1, snap.size)
        assertEquals(1_000L, snap[0].startMs)
        assertEquals(4_200L, snap[0].endMs)
        assertEquals("I went to the store and bought some milk.", snap[0].original)
        assertEquals("나는 가게에 가서 우유를 샀다.", snap[0].translated)
    }

    @Test
    fun transcriptSession_chainedMergesStayOneLine_thenNextLineAppends() {
        val session = TranscriptSession()
        session.add("A B", "가 나", 1_000L, 2_000L)
        session.add("A B C", "가 나 다", 1_000L, 3_000L, replacesPrevious = true)
        session.add("A B C D", "가 나 다 라", 1_000L, 4_000L, replacesPrevious = true)
        assertEquals(1, session.size)
        assertEquals("가 나 다 라", session.snapshot()[0].translated)

        session.add("다음 문장.", "Next sentence.", 5_000L, 6_000L)
        val snap = session.snapshot()
        assertEquals(2, snap.size)
        assertEquals("가 나 다 라", snap[0].translated)
        assertEquals("Next sentence.", snap[1].translated)
    }

    @Test
    fun transcriptSession_replacePreviousOnEmptyFallsBackToAdd() {
        val session = TranscriptSession()
        assertTrue(session.add("첫 문장", "first", 0L, 500L, replacesPrevious = true))
        assertEquals(1, session.size)
        assertEquals("first", session.snapshot()[0].translated)
    }

    @Test
    fun transcriptSession_defaultAddStillMergesDuplicateAsBefore() {
        val session = TranscriptSession()
        session.add("hello", "", 1_000L, 2_000L)
        session.add("hello", "안녕", 1_000L, 2_000L)
        val snap = session.snapshot()
        assertEquals(1, snap.size)
        assertEquals("안녕", snap[0].translated)
    }

    @Test
    fun segmentMergedFlagDefaultsFalse_forBackwardCompatibility() {
        val seg = SubtitlePipeline.Segment(0L, 100L, "a", "b")
        assertFalse(seg.mergedFromPrevious)
        assertTrue(seg.copy(mergedFromPrevious = true).mergedFromPrevious)
        assertNull(SubtitleHistoryBuffer().previous())
    }
}
