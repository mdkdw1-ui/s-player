package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Test

class OverlapTextDedupTest {

    @Test
    fun wordOverlap_removesDuplicatedPrefix() {
        assertEquals("again", OverlapTextDedup.removeOverlap("hello world", "world again"))
        assertEquals("정말로 좋습니다", OverlapTextDedup.removeOverlap("오늘은 날씨가 좋습니다", "날씨가 좋습니다 정말로 좋습니다"))
    }

    @Test
    fun wordOverlap_ignoresCaseAndPunctuation() {
        assertEquals("again", OverlapTextDedup.removeOverlap("Hello, World!", "world! again"))
    }

    @Test
    fun multiWordOverlap_prefersLongestMatch() {
        // "you tomorrow" 2토큰이 겹침 → "morning tomorrow"
        assertEquals("morning tomorrow", OverlapTextDedup.removeOverlap("see you tomorrow", "you tomorrow morning tomorrow"))
    }

    @Test
    fun cjkCharOverlap_removesPrefix() {
        assertEquals("ね", OverlapTextDedup.removeOverlap("今日はいい天気です", "いい天気ですね"))
    }

    @Test
    fun noOverlap_returnsCurrentUnchanged() {
        assertEquals("완전히 다른 문장", OverlapTextDedup.removeOverlap("안녕하세요 반갑습니다", "완전히 다른 문장"))
        assertEquals("next sentence", OverlapTextDedup.removeOverlap("hello world", "next sentence"))
    }

    @Test
    fun fullDuplicate_returnsEmpty() {
        assertEquals("", OverlapTextDedup.removeOverlap("hello world", "hello world"))
        assertEquals("", OverlapTextDedup.removeOverlap("今日はいい天気です", "今日はいい天気です"))
    }

    @Test
    fun emptyInputs_areSafe() {
        assertEquals("current", OverlapTextDedup.removeOverlap("", "current"))
        assertEquals("", OverlapTextDedup.removeOverlap("prev", "  "))
        assertEquals("", OverlapTextDedup.removeOverlap("prev", ""))
    }

    @Test
    fun veryShortSingleToken_isNotRemovedAsFalsePositive() {
        // 1~2글자 단독 토큰("is")은 우연히 겹칠 수 있으므로 1토큰 일치로는 자르지 않는다
        assertEquals("is good", OverlapTextDedup.removeOverlap("this is", "is good"))
        // 3글자 이상 단독 토큰은 실제 오버랩으로 보고 자른다
        assertEquals("is", OverlapTextDedup.removeOverlap("Hello there", "there is"))
    }
}
