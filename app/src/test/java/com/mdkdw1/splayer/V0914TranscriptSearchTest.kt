package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v0.9.14: 자막 대본 검색(거르기·일치 수·요약·강조 구간) 단위 테스트.
 */
class V0914TranscriptSearchTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/mdkdw1/splayer/$rel"),
            File("app/src/main/java/com/mdkdw1/splayer/$rel")
        )
        return candidates.first { it.isFile }.readText()
    }

    private val entries = listOf(
        TranscriptEntry(1_000, 3_000, "Today's exchange rate is 185 won", "오늘 환율은 185원입니다"),
        TranscriptEntry(4_000, 6_000, "Let's go to the massage shop", "마사지 가게에 갑시다"),
        TranscriptEntry(7_000, 9_000, "The RATE went up again", "환율이 또 올랐어요"),
        TranscriptEntry(10_000, 12_000, "Breakfast is from 7", "조식은 7시부터입니다")
    )

    @Test
    fun blankQueryKeepsAllEntries() {
        assertEquals(entries, TranscriptSearch.filter(entries, ""))
        assertEquals(entries, TranscriptSearch.filter(entries, "   "))
        assertEquals(0, TranscriptSearch.countHits(entries, "  "))
        assertEquals("", TranscriptSearch.summary(4, 4, ""))
    }

    @Test
    fun filtersByOriginalOrTranslatedIgnoringCase() {
        // 번역에서 찾기
        assertEquals(listOf(0, 2), TranscriptSearch.filter(entries, "환율").map { entries.indexOf(it) })
        // 원문에서 찾기 (대소문자 무시)
        assertEquals(listOf(0, 2), TranscriptSearch.filter(entries, "rate").map { entries.indexOf(it) })
        assertEquals(listOf(1), TranscriptSearch.filter(entries, "MASSAGE").map { entries.indexOf(it) })
        assertEquals(listOf(3), TranscriptSearch.filter(entries, " 조식 ").map { entries.indexOf(it) })
        assertTrue(TranscriptSearch.filter(entries, "없는말").isEmpty())
    }

    @Test
    fun countHitsCountsOriginalAndTranslatedOccurrences() {
        // "환율": 0번 번역 1 + 2번 번역 1 = 2
        assertEquals(2, TranscriptSearch.countHits(entries, "환율"))
        // "rate": 0번 원문 1 + 2번 원문(RATE) 1 = 2
        assertEquals(2, TranscriptSearch.countHits(entries, "rate"))
        assertEquals(0, TranscriptSearch.countHits(entries, "없는말"))
        val twice = listOf(TranscriptEntry(0, 1, "rate rate", "환율 환율"))
        assertEquals(2, TranscriptSearch.countHits(twice, "rate"))
        assertEquals(2, TranscriptSearch.countHits(twice, "환율"))
    }

    @Test
    fun summaryTextShowsCountsAndNoResultMessage() {
        assertEquals("\"환율\" 2줄 일치 · 전체 4줄 중", TranscriptSearch.summary(2, 4, "환율"))
        assertEquals("\"환율\" 2줄 일치 · 전체 4줄 중", TranscriptSearch.summary(2, 4, "  환율 "))
        assertEquals("\"없는말\" 일치하는 줄 없음 · 전체 4줄", TranscriptSearch.summary(0, 4, "없는말"))
        assertEquals("", TranscriptSearch.summary(3, 4, " "))
        assertEquals("\"x\" 일치하는 줄 없음 · 전체 0줄", TranscriptSearch.summary(0, 0, "x"))
    }

    @Test
    fun highlightRangesFindNonOverlappingCaseInsensitiveSpans() {
        assertEquals(listOf(0..1, 3..4, 7..8), TranscriptSearch.highlightRanges("환율은환율? 환율아", "환율"))
        assertEquals(listOf(0..3), TranscriptSearch.highlightRanges("RATE went up", "rate"))
        assertEquals(emptyList<IntRange>(), TranscriptSearch.highlightRanges("텍스트", ""))
        assertEquals(emptyList<IntRange>(), TranscriptSearch.highlightRanges("텍스트", "   "))
        assertEquals(emptyList<IntRange>(), TranscriptSearch.highlightRanges("", "환율"))
        assertEquals(emptyList<IntRange>(), TranscriptSearch.highlightRanges("짧다", "아주 긴 검색어"))
        // 겹치지 않게: "aa" in "aaaa" → [0..1], [2..3]
        assertEquals(listOf(0..1, 2..3), TranscriptSearch.highlightRanges("aaaa", "aa"))
    }

    @Test
    fun dialogWiresSearchFieldSummaryAndHighlight() {
        val screen = source("PlayerScreen.kt")
        assertTrue(screen.contains("var transcriptQuery by remember { mutableStateOf(\"\") }"))
        assertTrue(screen.contains("TranscriptSearch.filter(transcriptEntries, tq)"))
        assertTrue(screen.contains("TranscriptSearch.summary(shownTranscript.size, transcriptEntries.size, tq)"))
        assertTrue(screen.contains("\"대본 검색 (원문·번역)\""))
        assertTrue(screen.contains("items(shownTranscript) { e ->"))
        assertTrue(screen.contains("Text(highlightTranscript(e.original, tq)"))
        assertTrue(screen.contains("Text(highlightTranscript(e.translated, tq)"))
        assertTrue(screen.contains("검색 결과가 없습니다 · 다른 검색어를 입력해 보세요"))
        // 내보내기(저장·공유) 버튼은 그대로 남아 있다
        listOf("exportSrtSave", "exportSrtShare", "exportTxtSave", "exportTxtShare").forEach {
            assertTrue("대본 내보내기 누락: $it", screen.contains("$it"))
        }
        // 검색어를 지우면 원래 목록 전체
        assertTrue(screen.contains("if (transcriptEntries.isEmpty()) {"))
    }

    @Test
    fun versionBumpedTo0914AndConstraintsKept() {
        val gradle = listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first { it.isFile }.readText()
        assertTrue(gradle.contains("versionCode = 32"))
        assertTrue(gradle.contains("versionName = \"0.9.14\""))
        // 고정 서명(CN=SPlayer)·Groq 토글 미추가 유지: 화면에 Groq 설정 토글이 새로 생기지 않았다
        val screen = source("PlayerScreen.kt")
        assertFalse(screen.contains("groqEnabled"))
        // 고정 서명 설정은 그대로 (키스토어 파일을 env 로 주입받는 기존 방식)
        assertTrue(gradle.contains("signingConfigs"))
        assertTrue(gradle.contains("storeFile = ksFile"))
    }
}
