package com.mdkdw1.splayer.audio

import com.mdkdw1.splayer.BoundedUtteranceQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PcmSubtitleChunkerTest {

    private val rate = PcmSubtitlePolicy.SAMPLE_RATE

    private fun tone(ms: Int, freq: Double = 1000.0, amp: Double = 0.2): FloatArray {
        val n = PcmSubtitlePolicy.msToSamples(ms.toLong(), rate)
        return FloatArray(n) { i -> (sin(2.0 * PI * freq * i / rate) * amp).toFloat() }
    }

    private fun silence(ms: Int): FloatArray = FloatArray(PcmSubtitlePolicy.msToSamples(ms.toLong(), rate))

    private fun concat(vararg parts: FloatArray): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var off = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, off, p.size)
            off += p.size
        }
        return out
    }

    @Test
    fun silenceOnly_producesNoChunks() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(FloatArray(rate * 6))
        assertTrue(chunks.isEmpty())
        assertFalse(chunker.isChunking)
        assertEquals(0L, chunker.pendingMs)
    }

    @Test
    fun lowLevelNoise_belowRmsThreshold_isNotSpeech() {
        val chunker = PcmSubtitleChunker()
        // 0.005 진폭 사인 → RMS ≈ 0.0035 < 0.012
        val chunks = chunker.feed(tone(6000, amp = 0.005))
        assertTrue(chunks.isEmpty())
        assertFalse(chunker.isChunking)
    }

    @Test
    fun speechThen180msSilence_flushesQuickly() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(concat(tone(1200), silence(300)))
        assertEquals(1, chunks.size)
        val c = chunks[0]
        // 1200ms 말 + 180ms 묵음(20ms 프레임 9개)에서 최소 1000ms 조건을 넘겨 즉시 전송
        assertEquals(1380L, c.durationMs)
        assertEquals(1200L, c.speechMs)
        assertEquals(0, c.overlapSamples)
        assertEquals(PcmSubtitlePolicy.msToSamples(1380, rate), c.samples.size)
        // 남은 120ms 묵음은 새 청크를 시작하지 않는다
        assertFalse(chunker.isChunking)
    }

    @Test
    fun shortSpeech_waitsForMin1SecondEvenWithSilence() {
        val chunker = PcmSubtitleChunker()
        // 0.5초 말 + 긴 묵음: 묵음 180ms 시점(0.68s)에는 아직 최소 1.0초 미달 → 1.0초에서 전송
        val chunks = chunker.feed(concat(tone(500), silence(3000)))
        assertEquals(1, chunks.size)
        assertEquals(PcmSubtitlePolicy.MIN_CHUNK_MS, chunks[0].durationMs)
        assertEquals(1000L, chunks[0].durationMs)
        assertEquals(500L, chunks[0].speechMs)
    }

    @Test
    fun continuousSpeech_splitsAtMax2200ms_with250msOverlap() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(tone(9200))
        // 2200ms × 4 = 8800ms 에서 4개, 남은 400ms 는 아직 최소 길이 미달
        assertEquals(4, chunks.size)

        val first = chunks[0]
        assertEquals(2200L, first.durationMs)
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS, first.durationMs)
        assertEquals(PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.MAX_CHUNK_MS, rate), first.samples.size)
        assertEquals(0, first.overlapSamples)

        val second = chunks[1]
        // counted(오버랩 제외)가 2200ms에서 잘리고, 앞머리 250ms 오버랩이 붙어 전체 길이는 2450ms
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS + PcmSubtitlePolicy.OVERLAP_MS, second.durationMs)
        assertEquals(2450L, second.durationMs)
        assertEquals(PcmSubtitlePolicy.msToSamples(2450, rate), second.samples.size)
        assertEquals(PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.OVERLAP_MS, rate), second.overlapSamples)
        // 앞 0.25초 오버랩은 직전 청크의 마지막 0.25초와 정확히 같아야 한다
        val ov = second.overlapSamples
        val prevTailStart = first.samples.size - ov
        for (i in 0 until ov) {
            assertEquals("idx $i", first.samples[prevTailStart + i], second.samples[i], 0f)
        }
    }

    @Test
    fun fastChunking_everyChunkIsWithin1To2_2Seconds() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(tone(11_000))
        assertTrue(chunks.size >= 4)
        for (c in chunks) {
            val countedMs = c.durationMs - PcmSubtitlePolicy.samplesToMs(c.overlapSamples, rate)
            assertTrue("countedMs=$countedMs", countedMs in PcmSubtitlePolicy.MIN_CHUNK_MS..PcmSubtitlePolicy.MAX_CHUNK_MS)
            assertTrue("durationMs=${c.durationMs}", c.durationMs <= PcmSubtitlePolicy.MAX_CHUNK_MS + PcmSubtitlePolicy.OVERLAP_MS)
        }
        // 빠른 청킹: 첫 청크가 2.2초를 넘지 않는다
        assertTrue(chunks[0].durationMs <= 2200L)
    }

    @Test
    fun onsetAfterSilence_includes250msPreroll() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(concat(silence(500), tone(1200), silence(300)))
        assertEquals(1, chunks.size)
        val c = chunks[0]
        // 프리롤 250ms + 말 1200ms + 묵음 180ms
        assertEquals(1630L, c.durationMs)
        assertEquals(1200L, c.speechMs)
        assertEquals(PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.OVERLAP_MS, rate), c.overlapSamples)
    }

    @Test
    fun tinyBlip_underMinSpeech_isDropped() {
        val chunker = PcmSubtitleChunker()
        // 100ms 말 + 4.6초 묵음 → 2.2초 최대 길이에서 잘리지만 말소리가 200ms 미만이라 전송하지 않는다
        val chunks = chunker.feed(concat(tone(100), silence(4600)))
        assertTrue(chunks.isEmpty())
    }

    @Test
    fun chunkedFeeding_matchesSingleFeed() {
        val input = concat(tone(1200), silence(300))
        val oneShot = PcmSubtitleChunker().feed(input)
        val chunker = PcmSubtitleChunker()
        val small = ArrayList<PcmSubtitleChunker.Chunk>()
        var off = 0
        while (off < input.size) {
            val n = minOf(333, input.size - off)
            small.addAll(chunker.feed(input.copyOfRange(off, off + n)))
            off += n
        }
        assertEquals(oneShot.size, small.size)
        assertEquals(oneShot[0].durationMs, small[0].durationMs)
        assertEquals(oneShot[0].samples.size, small[0].samples.size)
        for (i in oneShot[0].samples.indices) {
            assertTrue(abs(oneShot[0].samples[i] - small[0].samples[i]) < 1e-6f)
        }
    }

    @Test
    fun reset_clearsPendingStateAndHistory() {
        val chunker = PcmSubtitleChunker()
        chunker.feed(tone(1500))
        assertTrue(chunker.isChunking)
        assertEquals(1500L, chunker.pendingMs)
        chunker.reset()
        assertFalse(chunker.isChunking)
        assertEquals(0L, chunker.pendingMs)

        // reset 후에는 이전 히스토리가 없으므로 첫 청크의 오버랩이 0 이어야 한다
        val chunks = chunker.feed(concat(tone(1200), silence(300)))
        assertEquals(1, chunks.size)
        assertEquals(0, chunks[0].overlapSamples)
    }

    @Test
    fun policyConstants_matchV094LatencyRequirements() {
        assertEquals(1000L, PcmSubtitlePolicy.MIN_CHUNK_MS)
        assertEquals(2200L, PcmSubtitlePolicy.MAX_CHUNK_MS)
        assertEquals(180L, PcmSubtitlePolicy.SILENCE_FLUSH_MS)
        assertEquals(250L, PcmSubtitlePolicy.OVERLAP_MS)
        assertEquals(2, PcmSubtitlePolicy.QUEUE_CAPACITY)
        assertEquals(4500L, PcmSubtitlePolicy.MAX_QUEUE_AGE_MS)
        assertEquals(320, PcmSubtitlePolicy.frameSamples())
        assertEquals(16000, PcmSubtitlePolicy.SAMPLE_RATE)
    }

    @Test
    fun queue_skipsChunksOlderThan4500ms_andCapsAtTwo() {
        var now = 0L
        val q = BoundedUtteranceQueue<String>(PcmSubtitlePolicy.QUEUE_CAPACITY) { now }
        q.offer("old")           // t = 0
        now = 1000L
        q.offer("fresh")         // t = 1000
        now = 4500L              // old 대기 4500ms (경계값 → 아직 신선), fresh 3500ms
        assertEquals("old", q.takeNext(PcmSubtitlePolicy.MAX_QUEUE_AGE_MS))
        assertEquals(0L, q.staleDroppedCount)

        now = 5000L
        val q2 = BoundedUtteranceQueue<String>(PcmSubtitlePolicy.QUEUE_CAPACITY) { now }
        q2.offer("stale1")       // t = 5000
        now = 6000L
        q2.offer("stale2")       // t = 6000
        now = 10_500L            // stale1 5500ms(>4500) 스킵, stale2 4500ms(경계 → 신선)
        assertEquals("stale2", q2.takeNext(PcmSubtitlePolicy.MAX_QUEUE_AGE_MS))
        assertEquals(1L, q2.staleDroppedCount)

        // 용량 2 초과 시 가장 오래된 항목을 버린다
        val q3 = BoundedUtteranceQueue<String>(PcmSubtitlePolicy.QUEUE_CAPACITY) { now }
        assertEquals(0, q3.offer("a"))
        assertEquals(0, q3.offer("b"))
        assertEquals(1, q3.offer("c"))
        assertEquals(2, q3.size)
        assertEquals(1L, q3.droppedCount)
        assertEquals("b", q3.poll())
        assertEquals("c", q3.poll())
    }
}
