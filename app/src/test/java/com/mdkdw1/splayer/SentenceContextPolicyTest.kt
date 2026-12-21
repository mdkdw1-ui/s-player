package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.6 문맥 이어 번역 정책/상태 단위 테스트.
 * - 문장 종결 판별(언어별 종결 부호·닫는 따옴표)
 * - 언어별 결합(공백 언어 vs CJK)
 * - 경계 겹침 제거(OverlapTextDedup) 후 합치기
 * - 시간 창·길이 상한·언어 변경·sequence/generation 가드
 */
class SentenceContextPolicyTest {

    // ===== 문장 종결 판별 =====

    @Test
    fun sentenceComplete_detectsTerminators() {
        assertTrue(SentenceContextPolicy.isSentenceComplete("Hello world."))
        assertTrue(SentenceContextPolicy.isSentenceComplete("정말?"))
        assertTrue(SentenceContextPolicy.isSentenceComplete("やった！"))
        assertTrue(SentenceContextPolicy.isSentenceComplete("你好。"))
        assertTrue(SentenceContextPolicy.isSentenceComplete("wait…"))
        assertTrue(SentenceContextPolicy.isSentenceComplete("wait..."))
        assertTrue(SentenceContextPolicy.isSentenceComplete("정말???"))
        // 종결 부호 뒤 닫는 따옴표/괄호
        assertTrue(SentenceContextPolicy.isSentenceComplete("He said \"go.\""))
        assertTrue(SentenceContextPolicy.isSentenceComplete("「정말?」"))
        assertTrue(SentenceContextPolicy.isSentenceComplete("(끝.)"))
        // 끝 공백 허용
        assertTrue(SentenceContextPolicy.isSentenceComplete("Hello.   "))
    }

    @Test
    fun sentenceComplete_treatsUnfinishedAsIncomplete() {
        assertFalse(SentenceContextPolicy.isSentenceComplete("I went to the store and"))
        assertFalse(SentenceContextPolicy.isSentenceComplete("오늘 날씨가"))
        assertFalse(SentenceContextPolicy.isSentenceComplete("今日はいい天気"))
        assertFalse(SentenceContextPolicy.isSentenceComplete("well,"))
        assertFalse(SentenceContextPolicy.isSentenceComplete("3.14"))
        assertFalse(SentenceContextPolicy.isSentenceComplete("hello-"))
        assertFalse(SentenceContextPolicy.isSentenceComplete(""))
        assertFalse(SentenceContextPolicy.isSentenceComplete("   "))
    }

    // ===== 언어별 결합 =====

    @Test
    fun joinText_usesSpaceForSpaceLanguages() {
        assertEquals("Hello world", SentenceContextPolicy.joinText("Hello", "world", "en"))
        assertEquals("I went to the store and bought milk.", SentenceContextPolicy.joinText("I went to the store and", "bought milk.", "en"))
        assertEquals("오늘 날씨가 좋아요.", SentenceContextPolicy.joinText("오늘 날씨가", "좋아요.", "ko"))
        assertEquals("hola mundo", SentenceContextPolicy.joinText("hola", "mundo", "es"))
        // 앞뒤 공백 정리
        assertEquals("a b", SentenceContextPolicy.joinText("a  ", "  b", "en"))
    }

    @Test
    fun joinText_noSpaceForCjkLanguages() {
        assertEquals("今日はいい天気ですね。", SentenceContextPolicy.joinText("今日はいい天気", "ですね。", "ja"))
        assertEquals("我今天去商店买牛奶。", SentenceContextPolicy.joinText("我今天去商店", "买牛奶。", "zh"))
        // 언어 별칭도 정규화
        assertEquals("你好吗", SentenceContextPolicy.joinText("你好", "吗", "chinese"))
    }

    @Test
    fun joinText_autoUsesBoundaryScript() {
        // 가나/한자가 경계에 있으면 공백 없이
        assertEquals("こんにちは世界", SentenceContextPolicy.joinText("こんにちは", "世界", "auto"))
        // 한글·라틴은 공백 언어
        assertEquals("안녕 하세요", SentenceContextPolicy.joinText("안녕", "하세요", "auto"))
        assertEquals("hello world", SentenceContextPolicy.joinText("hello", "world", "auto"))
    }

    @Test
    fun languagesCompatible_matchesOrWildcard() {
        assertTrue(SentenceContextPolicy.languagesCompatible("en", "en"))
        assertTrue(SentenceContextPolicy.languagesCompatible("English", "en"))
        assertTrue(SentenceContextPolicy.languagesCompatible("jp", "ja"))
        assertTrue(SentenceContextPolicy.languagesCompatible("auto", "en"))
        assertTrue(SentenceContextPolicy.languagesCompatible("en", ""))
        assertFalse(SentenceContextPolicy.languagesCompatible("en", "ja"))
        assertFalse(SentenceContextPolicy.languagesCompatible("ko", "zh"))
    }

    // ===== 경계 겹침 제거 후 합치기 =====

    @Test
    fun planMerge_removesWordOverlapAtBoundary() {
        val plan = SentenceContextPolicy.planMerge("I went to the", "to the store.", "en")
        assertNotNull(plan)
        assertEquals("store.", plan!!.cleanNext)
        assertEquals("I went to the store.", plan.combinedText)

        val ko = SentenceContextPolicy.planMerge("오늘 날씨가", "날씨가 좋아요.", "ko")
        assertNotNull(ko)
        assertEquals("좋아요.", ko!!.cleanNext)
        assertEquals("오늘 날씨가 좋아요.", ko.combinedText)
    }

    @Test
    fun planMerge_removesCharOverlapForJapaneseAndChinese() {
        val ja = SentenceContextPolicy.planMerge("今日はいい天気", "天気ですね。", "ja")
        assertNotNull(ja)
        assertEquals("ですね。", ja!!.cleanNext)
        assertEquals("今日はいい天気ですね。", ja.combinedText)

        val zh = SentenceContextPolicy.planMerge("我今天去商店", "商店买牛奶。", "zh")
        assertNotNull(zh)
        assertEquals("买牛奶。", zh!!.cleanNext)
        assertEquals("我今天去商店买牛奶。", zh.combinedText)
    }

    @Test
    fun planMerge_returnsNullForBlankOrFullyDuplicatedNext() {
        assertNull(SentenceContextPolicy.planMerge("", "next", "en"))
        assertNull(SentenceContextPolicy.planMerge("prev", "   ", "en"))
        assertNull(SentenceContextPolicy.planMerge("hello world", "hello world", "en"))
    }

    // ===== SentenceContextTracker =====

    private fun trackerWithPending(
        text: String = "I went to the store and",
        lang: String = "en",
        seq: Long = 1L,
        gen: Int = 1,
        arrivedAt: Long = 10_000L,
        startMs: Long = 1_000L,
        endMs: Long = 2_500L,
        tracker: SentenceContextTracker = SentenceContextTracker()
    ): SentenceContextTracker {
        tracker.rememberCompleted(text, lang, seq, gen, arrivedAt, startMs, endMs)
        return tracker
    }

    @Test
    fun tracker_mergesWithinWindow_sameLanguageAndNextSequence() {
        val tracker = trackerWithPending()
        val merge = tracker.tryMerge(
            nextText = "bought some milk.",
            nextLanguage = "en",
            nextSeq = 2L,
            nextGeneration = 1,
            nextArrivedAtMs = 10_000L + SentenceContextPolicy.DEFAULT_WINDOW_MS,
            nextStartMs = 2_600L,
            nextEndMs = 4_000L
        )
        assertNotNull(merge)
        assertEquals("I went to the store and bought some milk.", merge!!.combinedText)
        assertEquals("bought some milk.", merge.cleanNext)
        assertEquals(1_000L, merge.startMs)
        assertEquals(4_000L, merge.endMs)
        assertEquals(1L, merge.previousSeq)
    }

    @Test
    fun tracker_rejectsAfterTimeWindowOrBackwardClock() {
        val tracker = trackerWithPending(arrivedAt = 10_000L)
        val tooLate = tracker.tryMerge(
            "bought some milk.", "en", 2L, 1, 10_000L + SentenceContextPolicy.DEFAULT_WINDOW_MS + 1L, 0, 0
        )
        assertNull(tooLate)
        val backward = tracker.tryMerge("bought some milk.", "en", 2L, 1, 9_500L, 0, 0)
        assertNull(backward)
    }

    @Test
    fun tracker_doesNotStoreCompletedSentence() {
        val tracker = SentenceContextTracker()
        tracker.rememberCompleted("Hello world.", "en", 1L, 1, 10_000L, 0, 1_000L)
        assertNull(tracker.snapshot())
        assertNull(tracker.tryMerge("Next one", "en", 2L, 1, 10_500L, 0, 0))
    }

    @Test
    fun tracker_rejectsLanguageChange() {
        val tracker = trackerWithPending(lang = "en")
        assertNull(tracker.tryMerge("こんにちは", "ja", 2L, 1, 10_500L, 0, 0))
        // auto/빈 값은 와일드카드로 허용
        assertNotNull(tracker.tryMerge("bought milk.", "auto", 2L, 1, 10_500L, 0, 0))
    }

    @Test
    fun tracker_rejectsSequenceGapAndGenerationMismatch() {
        val tracker = trackerWithPending(seq = 3L, gen = 5)
        // 바로 다음 sequence 가 아니면(건너뛴 발화·유실) 합치지 않는다
        assertNull(tracker.tryMerge("bought milk.", "en", 5L, 5, 10_500L, 0, 0))
        // 다른 세대(재활성화·시크 전후)와 합치지 않는다
        assertNull(tracker.tryMerge("bought milk.", "en", 4L, 6, 10_500L, 0, 0))
        assertNotNull(tracker.tryMerge("bought milk.", "en", 4L, 5, 10_500L, 0, 0))
    }

    @Test
    fun tracker_rejectsCombinedOverMaxChars() {
        val longPrev = "alpha ".repeat(50).trim()   // 299자
        val longNext = "beta ".repeat(50).trim()    // 199자 → 합치면 499자
        val tracker = trackerWithPending(text = longPrev)
        val merge = tracker.tryMerge(longNext, "en", 2L, 1, 10_500L, 0, 0)
        assertNull("합산 길이 상한(320자) 초과는 합치지 않는다", merge)
    }

    @Test
    fun tracker_chainsThreeUtterancesIntoSingleSentence() {
        val tracker = trackerWithPending(text = "I went to the store", seq = 1L, arrivedAt = 10_000L, startMs = 100L, endMs = 900L)
        val merge1 = tracker.tryMerge("and bought some milk", "en", 2L, 1, 11_000L, 1_000L, 1_800L)
        assertNotNull(merge1)
        val combined1 = merge1!!.combinedText
        assertEquals("I went to the store and bought some milk", combined1)
        tracker.rememberCompleted(combined1, "en", 2L, 1, 11_000L, merge1.startMs, merge1.endMs)

        val merge2 = tracker.tryMerge("yesterday.", "en", 3L, 1, 12_000L, 1_900L, 2_500L)
        assertNotNull(merge2)
        assertEquals("I went to the store and bought some milk yesterday.", merge2!!.combinedText)
        // 시작 시각은 첫 발화의 시작을 유지한다
        assertEquals(100L, merge2.startMs)
        assertEquals(2_500L, merge2.endMs)
    }

    @Test
    fun tracker_clearDropsPending() {
        val tracker = trackerWithPending()
        assertNotNull(tracker.snapshot())
        tracker.clear()
        assertNull(tracker.snapshot())
        assertNull(tracker.tryMerge("bought milk.", "en", 2L, 1, 10_500L, 0, 0))
    }
}
