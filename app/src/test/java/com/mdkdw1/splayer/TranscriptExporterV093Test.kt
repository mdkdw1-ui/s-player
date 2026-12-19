package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * v0.9.3 대본(실시간 자막 타임라인) 세션 및 .srt/.txt 내보내기 순수 로직 테스트.
 */
class TranscriptExporterV093Test {

    private fun e(start: Long, end: Long, orig: String, trans: String) =
        TranscriptEntry(start, end, orig, trans)

    @Test
    fun renderSrt_formatsNumberedBlocksWithTimestamps() {
        val entries = listOf(
            e(1_000L, 3_500L, "Hello", "안녕하세요"),
            e(4_000L, 6_000L, "World", "세계")
        )
        val srt = TranscriptExporter.renderSrt(entries, dual = true)
        val expected = buildString {
            append("1\n")
            append("00:00:01,000 --> 00:00:03,500\n")
            append("Hello\n안녕하세요\n\n")
            append("2\n")
            append("00:00:04,000 --> 00:00:06,000\n")
            append("World\n세계\n")
        }
        assertEquals(expected, srt)
    }

    @Test
    fun renderSrt_singleLanguageUsesTranslatedThenOriginal() {
        val entries = listOf(
            e(0L, 1_000L, "Hello", "안녕"),
            e(1_000L, 2_000L, "Only original", ""),
            e(2_000L, 3_000L, "Same", "Same")
        )
        val srt = TranscriptExporter.renderSrt(entries, dual = false)
        assertTrue(srt.contains("안녕\n"))
        assertTrue(srt.contains("Only original\n"))
        assertTrue(srt.contains("Same\n"))
        assertFalse(srt.contains("Hello"))
        assertFalse(srt.contains("Hello\n안녕"))
    }

    @Test
    fun renderSrt_dualSkipsDuplicateIdenticalLine() {
        val srt = TranscriptExporter.renderSrt(listOf(e(0L, 1_000L, "Same", "Same")), dual = true)
        assertEquals("1\n00:00:00,000 --> 00:00:01,000\nSame\n", srt)
    }

    @Test
    fun renderSrt_emptyOrBlankEntriesReturnEmpty() {
        assertEquals("", TranscriptExporter.renderSrt(emptyList()))
        assertEquals("", TranscriptExporter.renderSrt(listOf(e(0L, 1000L, "  ", ""))))
        assertEquals("", TranscriptExporter.renderTxt(emptyList()))
    }

    @Test
    fun sanitize_sortsFiltersAndFixesBadEndTimes() {
        val out = TranscriptExporter.sanitize(
            listOf(
                e(5_000L, 5_000L, "B", ""),
                e(-100L, 500L, "A", ""),
                e(300L, 100L, "  ", " ")
            )
        )
        assertEquals(2, out.size)
        assertEquals("A", out[0].original)
        assertEquals(0L, out[0].startMs)
        assertEquals("B", out[1].original)
        assertEquals(5_001L, out[1].endMs)
    }

    @Test
    fun renderTxt_includesTimestampsAndJoinsBilingual() {
        val entries = listOf(
            e(12_000L, 14_000L, "Hello", "안녕"),
            e(65_000L, 67_000L, "Bye", "잘가")
        )
        val txt = TranscriptExporter.renderTxt(entries, dual = true, withTimestamps = true)
        assertEquals("[0:12] Hello / 안녕\n[1:05] Bye / 잘가\n", txt)

        val plain = TranscriptExporter.renderTxt(entries, dual = false, withTimestamps = false)
        assertEquals("안녕\n잘가\n", plain)
    }

    @Test
    fun sanitizeBaseName_stripsUnsafeCharacters() {
        assertEquals("my_video_1", TranscriptExporter.sanitizeBaseName("  my/video:1  "))
        assertEquals("splayer_script", TranscriptExporter.sanitizeBaseName("///..."))
        assertTrue(TranscriptExporter.sanitizeBaseName("a".repeat(100)).length <= 48)
    }

    @Test
    fun suggestFileName_usesGivenTimezoneAndTimestamp() {
        // 2026-12-20 02:15:00 UTC → UTC / 서울(+9) 은 11:15:00
        val t = 1797732900000L // 2026-12-20T02:15:00Z
        assertEquals(
            "splayer_script_20261220_021500.srt",
            TranscriptExporter.suggestFileName("splayer_script", "srt", t, TimeZone.getTimeZone("UTC"))
        )
        assertEquals(
            "splayer_script_20261220_111500.txt",
            TranscriptExporter.suggestFileName("splayer_script", "txt", t, TimeZone.getTimeZone("Asia/Seoul"))
        )
    }

    // ===== TranscriptSession =====

    @Test
    fun session_addIgnoresBlankAndKeepsOrder() {
        val s = TranscriptSession()
        assertFalse(s.add("  ", "", 0L, 1000L))
        assertTrue(s.add("A", "가", 2000L, 3000L))
        assertTrue(s.add("B", "나", 1000L, 1500L))
        assertEquals(2, s.size)
        val snap = s.snapshot()
        assertEquals("B", snap[0].original)
        assertEquals("A", snap[1].original)
    }

    @Test
    fun session_mergesRepeatedSameTextByExtendingEnd() {
        val s = TranscriptSession(mergeWindowMs = 1000L)
        s.add("Hello", "안녕", 1000L, 2000L)
        s.add("Hello", "안녕", 1800L, 3000L)
        assertEquals(1, s.size)
        assertEquals(1000L, s.snapshot()[0].startMs)
        assertEquals(3000L, s.snapshot()[0].endMs)
    }

    @Test
    fun session_upgradesPartialToFinalAtSamePosition() {
        val s = TranscriptSession()
        s.add("Hello", "", 1000L, 2000L)          // 중간 인식(원문만)
        s.add("Hello", "안녕하세요", 1100L, 2500L)  // 번역 확정
        assertEquals(1, s.size)
        val row = s.snapshot()[0]
        assertEquals("Hello", row.original)
        assertEquals("안녕하세요", row.translated)
        assertEquals(1000L, row.startMs)
        assertEquals(2500L, row.endMs)
    }

    @Test
    fun session_differentTranslationAtSameStartBecomesSeparateRow() {
        val s = TranscriptSession()
        s.add("Hello", "안녕", 1000L, 2000L)
        s.add("Hello", "여보세요", 1050L, 2200L)
        assertEquals(2, s.size)
    }

    @Test
    fun session_capsEntriesAtMaxAndDropsOldest() {
        val s = TranscriptSession(maxEntries = 3)
        for (i in 0 until 5) s.add("line $i", "줄 $i", i * 5000L, i * 5000L + 2000L)
        assertEquals(3, s.size)
        val snap = s.snapshot()
        assertEquals("line 2", snap.first().original)
        assertEquals("line 4", snap.last().original)
    }

    @Test
    fun session_clearEmptiesEverything() {
        val s = TranscriptSession()
        s.add("A", "가", 0L, 1000L)
        s.clear()
        assertTrue(s.isEmpty())
        assertEquals(0, s.size)
        assertTrue(s.snapshot().isEmpty())
    }

    @Test
    fun renderSrt_largeListKeepsSequentialNumbering() {
        val entries = (0 until 300).map { i ->
            e(i * 2000L, i * 2000L + 1500L, "orig $i", "trans $i")
        }
        val srt = TranscriptExporter.renderSrt(entries, dual = false)
        assertTrue(srt.startsWith("1\n00:00:00,000 --> 00:00:01,500\ntrans 0\n"))
        assertTrue(srt.contains("\n300\n00:09:58,000 --> 00:09:59,500\ntrans 299\n"))
        assertEquals(300, srt.split(Regex("\\n\\n")).size)
    }

    @Test
    fun session_repeatedIdenticalChunksCollapseIntoSingleRow() {
        val s = TranscriptSession(mergeWindowMs = 3000L)
        for (i in 0 until 30) {
            s.add("Thank you", "감사합니다", 1000L + i * 300L, 1300L + i * 300L)
        }
        assertEquals(1, s.size)
        assertEquals(1000L, s.snapshot()[0].startMs)
        assertEquals(1300L + 29 * 300L, s.snapshot()[0].endMs)
    }

    @Test
    fun session_concurrentAddsNeverThrowAndRespectCap() {
        val s = TranscriptSession(maxEntries = 50)
        val threads = 8
        val perThread = 120
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(1)
        val done = CountDownLatch(threads)
        for (t in 0 until threads) {
            pool.execute {
                try {
                    latch.await()
                    for (i in 0 until perThread) {
                        s.add("orig $t-$i", "trans $t-$i", (t * 1000 + i) * 10L, (t * 1000 + i) * 10L + 500L)
                        s.snapshot()
                    }
                } catch (_: Throwable) {
                } finally {
                    done.countDown()
                }
            }
        }
        latch.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        pool.shutdownNow()
        assertTrue(s.size in 1..50)
        val snap = s.snapshot()
        assertEquals(snap, snap.sortedBy { it.startMs })
    }
}
