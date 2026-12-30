package com.mdkdw1.splayer

/**
 * v0.9.14: 자막 대본(타임라인) 검색 순수 로직.
 *
 * 긴 영상의 대본에서 특정 단어(원문·번역 모두)를 찾을 때 쓴다.
 * 검색어가 비어 있으면 목록을 그대로 두고, 있으면 원문 또는 번역에
 * 대소문자 구분 없이 들어 있는 줄만 남긴다. Android 클래스에 의존하지 않는다.
 */
object TranscriptSearch {

    /** 검색어로 거른 대본 줄. 빈 검색어면 원래 목록 그대로. */
    fun filter(entries: List<TranscriptEntry>, query: String): List<TranscriptEntry> {
        val q = query.trim()
        if (q.isEmpty()) return entries
        return entries.filter { it.original.contains(q, ignoreCase = true) || it.translated.contains(q, ignoreCase = true) }
    }

    /** 원문·번역 전체에서 검색어가 나온 횟수(겹치지 않게). 빈 검색어면 0. */
    fun countHits(entries: List<TranscriptEntry>, query: String): Int {
        val q = query.trim()
        if (q.isEmpty()) return 0
        return entries.sumOf { highlightRanges(it.original, q).size + highlightRanges(it.translated, q).size }
    }

    /** 검색 줄 옆 안내: `"환율" 2줄 일치 · 전체 30줄 중` / 결과 없음 안내. 검색어가 비면 "". */
    fun summary(matched: Int, total: Int, query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return ""
        if (matched <= 0) return "\"$q\" 일치하는 줄 없음 · 전체 ${total}줄"
        return "\"$q\" ${matched}줄 일치 · 전체 ${total}줄 중"
    }

    /**
     * 본문에서 검색어가 나오는 구간 목록(0-기반, 끝 포함). 대소문자 무시, 겹치지 않게 앞에서부터.
     * 검색어가 비었거나 없으면 빈 목록.
     */
    fun highlightRanges(text: String, query: String): List<IntRange> {
        val q = query.trim()
        if (q.isEmpty() || text.isEmpty()) return emptyList()
        val out = mutableListOf<IntRange>()
        var from = 0
        while (from <= text.length - q.length) {
            val i = text.indexOf(q, from, ignoreCase = true)
            if (i < 0) break
            out.add(i until i + q.length)
            from = i + q.length
        }
        return out
    }
}
