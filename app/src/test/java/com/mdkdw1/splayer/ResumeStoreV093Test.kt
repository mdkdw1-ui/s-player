package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.3 최근 시청 영상 / 이어보기 순수 정책 테스트.
 */
class ResumeStoreV093Test {

    private fun entry(
        url: String = "https://example.com/video.mp4",
        title: String = "영상",
        pos: Long = 30_000L,
        dur: Long = 60_000L,
        at: Long = 1_000L
    ) = WatchEntry(url, title, pos, dur, at)

    @Test
    fun progressFraction_clampsAndHandlesUnknownDuration() {
        assertEquals(0f, ResumePolicy.progressFraction(1000L, 0L), 0.0001f)
        assertEquals(0f, ResumePolicy.progressFraction(-500L, 1000L), 0.0001f)
        assertEquals(1f, ResumePolicy.progressFraction(5000L, 1000L), 0.0001f)
        assertEquals(0.5f, ResumePolicy.progressFraction(30_000L, 60_000L), 0.0001f)
    }

    @Test
    fun shouldResume_rejectsShortNearEndOrTooLittleRemaining() {
        assertFalse(ResumePolicy.shouldResume(4_999L, 100_000L))
        assertTrue(ResumePolicy.shouldResume(5_000L, 100_000L))
        // 95% 이상
        assertFalse(ResumePolicy.shouldResume(95_000L, 100_000L))
        assertFalse(ResumePolicy.shouldResume(99_000L, 100_000L))
        // 남은 시간 10초 미만 (길이 36초, 90% 지점 32.4초 → 남은 3.6초)
        assertFalse(ResumePolicy.shouldResume(32_000L, 36_000L))
        // 길이를 모르면 5초 이상이면 이어보기 가능
        assertTrue(ResumePolicy.shouldResume(10_000L, 0L))
        assertFalse(ResumePolicy.shouldResume(2_000L, 0L))
        // 위치가 길이보다 큼
        assertFalse(ResumePolicy.shouldResume(120_000L, 100_000L))
    }

    @Test
    fun resumePosition_returnsZeroWhenNotWorthResuming() {
        assertEquals(0L, ResumePolicy.resumePosition(3_000L, 60_000L))
        assertEquals(0L, ResumePolicy.resumePosition(59_000L, 60_000L))
        assertEquals(30_000L, ResumePolicy.resumePosition(30_000L, 60_000L))
    }

    @Test
    fun shouldSave_filtersStartAndNearEnd() {
        assertFalse(ResumePolicy.shouldSave(2_999L, 100_000L))
        assertTrue(ResumePolicy.shouldSave(3_000L, 100_000L))
        assertFalse(ResumePolicy.shouldSave(95_000L, 100_000L))
        assertTrue(ResumePolicy.shouldSave(94_000L, 100_000L))
        assertTrue(ResumePolicy.shouldSave(5_000L, 0L))
    }

    @Test
    fun formatClock_formatsMinutesAndHours() {
        assertEquals("0:00", ResumePolicy.formatClock(0L))
        assertEquals("0:05", ResumePolicy.formatClock(5_000L))
        assertEquals("12:34", ResumePolicy.formatClock(754_000L))
        assertEquals("1:02:03", ResumePolicy.formatClock(3_723_000L))
        assertEquals("0:00", ResumePolicy.formatClock(-1000L))
    }

    @Test
    fun displayName_extractsFileNameAndIgnoresQuery() {
        assertEquals("video.mp4", ResumePolicy.displayName("https://cdn.example.com/a/b/video.mp4?token=xyz#t=3"))
        assertEquals("stream", ResumePolicy.displayName("https://cdn.example.com/stream"))
        assertEquals("미디어", ResumePolicy.displayName("  "))
    }

    @Test
    fun isValidUrl_acceptsPlayableSchemes() {
        assertTrue(ResumePolicy.isValidUrl("https://a.com/x.m3u8"))
        assertTrue(ResumePolicy.isValidUrl("http://a.com/x.mp4"))
        assertTrue(ResumePolicy.isValidUrl("content://media/1"))
        assertTrue(ResumePolicy.isValidUrl("file:///sdcard/a.mp4"))
        assertFalse(ResumePolicy.isValidUrl(""))
        assertFalse(ResumePolicy.isValidUrl("javascript:alert(1)"))
        assertFalse(ResumePolicy.isValidUrl("ftp://a.com/x"))
    }

    @Test
    fun upsert_addsNewestFirstAndMergesDuplicates() {
        val a = entry(url = "https://a.com/1.mp4", title = "A", at = 100L)
        val b = entry(url = "https://b.com/2.mp4", title = "B", at = 200L)
        var list = ResumePolicy.upsert(emptyList(), a)
        list = ResumePolicy.upsert(list, b)
        assertEquals(2, list.size)
        assertEquals("B", list[0].title)
        assertEquals("A", list[1].title)

        // 같은 URL 다시 시청 → 중복 없이 맨 앞으로, 빈 제목이면 기존 제목 유지
        val a2 = entry(url = " https://a.com/1.mp4 ", title = "", pos = 50_000L, at = 300L)
        list = ResumePolicy.upsert(list, a2)
        assertEquals(2, list.size)
        assertEquals("A", list[0].title)
        assertEquals(50_000L, list[0].positionMs)
        assertEquals("https://a.com/1.mp4", list[0].url)
    }

    @Test
    fun upsert_ignoresInvalidUrlAndClampsNegativeTimes() {
        val before = listOf(entry())
        assertEquals(before, ResumePolicy.upsert(before, entry(url = "javascript:bad")))
        val fixed = ResumePolicy.upsert(emptyList(), entry(pos = -100L, dur = -50L))[0]
        assertEquals(0L, fixed.positionMs)
        assertEquals(0L, fixed.durationMs)
    }

    @Test
    fun upsert_respectsCapacityAndKeepsNewest() {
        var list = emptyList<WatchEntry>()
        for (i in 1..40) {
            list = ResumePolicy.upsert(list, entry(url = "https://x.com/$i.mp4", title = "V$i", at = i.toLong()))
        }
        assertEquals(ResumePolicy.MAX_ENTRIES, list.size)
        assertEquals("V40", list.first().title)
        assertEquals("V11", list.last().title)
    }

    @Test
    fun removeAndFind_normalizeUrl() {
        val list = listOf(entry(url = "https://a.com/1.mp4"), entry(url = "https://b.com/2.mp4"))
        assertEquals(1, ResumePolicy.remove(list, " https://a.com/1.mp4 ").size)
        assertTrue(ResumePolicy.find(list, "https://b.com/2.mp4") != null)
        assertTrue(ResumePolicy.find(list, "https://c.com/3.mp4") == null)
        assertTrue(ResumePolicy.find(list, "") == null)
    }

    @Test
    fun upsert_manyRepeatsStayBoundedAndConsistent() {
        var list = emptyList<WatchEntry>()
        for (i in 0 until 500) {
            val url = "https://cdn.example.com/video_${i % 10}.mp4"
            list = ResumePolicy.upsert(list, entry(url = url, title = "T${i % 10}", pos = i * 1000L, dur = 600_000L, at = i.toLong()))
        }
        assertEquals(10, list.size)
        // 최신 updatedAt 순 정렬 유지
        for (i in 1 until list.size) assertTrue(list[i - 1].updatedAt >= list[i].updatedAt)
        // 중복 URL 없음
        assertEquals(list.size, list.map { it.url }.toSet().size)
    }

    @Test
    fun resumable_filtersOnlyWorthwhile() {
        val list = listOf(
            entry(url = "https://a.com/1", pos = 30_000L, dur = 60_000L),
            entry(url = "https://a.com/2", pos = 1_000L, dur = 60_000L),
            entry(url = "https://a.com/3", pos = 59_500L, dur = 60_000L)
        )
        val r = ResumePolicy.resumable(list)
        assertEquals(1, r.size)
        assertEquals("https://a.com/1", r[0].url)
    }

    @Test
    fun watchEntry_labels() {
        val e = entry(pos = 754_000L, dur = 2_694_000L)
        assertEquals("이어보기 12:34 / 44:54 · 28%", e.summaryLabel())
        assertEquals("12:34", e.positionLabel())
        assertEquals("44:54", e.durationLabel())
        assertEquals(28, e.progressPercent())
        val noDur = entry(pos = 65_000L, dur = 0L)
        assertEquals("이어보기 1:05", noDur.summaryLabel())
        assertEquals("영상", e.displayTitle())
        assertEquals("video.mp4", entry(title = " ").displayTitle())
    }
}
