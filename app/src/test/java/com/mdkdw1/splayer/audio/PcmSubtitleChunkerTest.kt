package com.mdkdw1.splayer.audio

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
    fun speechThen250msSilence_flushesAtMinChunk() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(concat(tone(2200), silence(400)))
        assertEquals(1, chunks.size)
        val c = chunks[0]
        // 2200ms 말 + 260ms 묵음(20ms 프레임 13개)에서 최소 2000ms 조건을 넘겨 즉시 전송
        assertEquals(2460L, c.durationMs)
        assertEquals(2200L, c.speechMs)
        assertEquals(0, c.overlapSamples)
        assertEquals(PcmSubtitlePolicy.msToSamples(2460, rate), c.samples.size)
        // 남은 140ms 묵음은 새 청크를 시작하지 않는다
        assertFalse(chunker.isChunking)
    }

    @Test
    fun shortSpeech_waitsForMin2SecondsEvenWithSilence() {
        val chunker = PcmSubtitleChunker()
        // 0.5초 말 + 긴 묵음: 묵음 250ms 시점(0.76s)에는 아직 최소 2.0초 미달 → 2.0초에서 전송
        val chunks = chunker.feed(concat(tone(500), silence(3000)))
        assertEquals(1, chunks.size)
        assertEquals(PcmSubtitlePolicy.MIN_CHUNK_MS, chunks[0].durationMs)
        assertEquals(500L, chunks[0].speechMs)
    }

    @Test
    fun continuousSpeech_splitsAtMax4500ms_with300msOverlap() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(tone(9200))
        assertEquals(2, chunks.size)

        val first = chunks[0]
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS, first.durationMs)
        assertEquals(PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.MAX_CHUNK_MS, rate), first.samples.size)
        assertEquals(0, first.overlapSamples)

        val second = chunks[1]
        // counted(오버랩 제외)가 4500ms에서 잘리고, 앞머리 300ms 오버랩이 붙어 전체 길이는 4800ms
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS + PcmSubtitlePolicy.OVERLAP_MS, second.durationMs)
        assertEquals(PcmSubtitlePolicy.msToSamples(4800, rate), second.samples.size)
        assertEquals(PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.OVERLAP_MS, rate), second.overlapSamples)
        // 앞 0.3초 오버랩은 직전 청크의 마지막 0.3초와 정확히 같아야 한다
        val ov = second.overlapSamples
        val prevTailStart = first.samples.size - ov
        for (i in 0 until ov) {
            assertEquals("idx $i", first.samples[prevTailStart + i], second.samples[i], 0f)
        }
    }

    @Test
    fun onsetAfterSilence_includes300msPreroll() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(concat(silence(500), tone(2300), silence(300)))
        assertEquals(1, chunks.size)
        val c = chunks[0]
        // 프리롤 300ms + 말 2300ms + 묵음 260ms
        assertEquals(2860L, c.durationMs)
        assertEquals(2300L, c.speechMs)
        assertEquals(PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.OVERLAP_MS, rate), c.overlapSamples)
    }

    @Test
    fun tinyBlip_underMinSpeech_isDropped() {
        val chunker = PcmSubtitleChunker()
        // 100ms 말 + 4.6초 묵음 → 4.5초에서 잘리지만 말소리가 200ms 미만이라 전송하지 않는다
        val chunks = chunker.feed(concat(tone(100), silence(4600)))
        assertTrue(chunks.isEmpty())
    }

    @Test
    fun chunkedFeeding_matchesSingleFeed() {
        val input = concat(tone(2300), silence(400))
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
        val chunks = chunker.feed(concat(tone(2300), silence(300)))
        assertEquals(1, chunks.size)
        assertEquals(0, chunks[0].overlapSamples)
    }

    @Test
    fun policyConstants_matchSteeringRequirements() {
        assertEquals(2000L, PcmSubtitlePolicy.MIN_CHUNK_MS)
        assertEquals(4500L, PcmSubtitlePolicy.MAX_CHUNK_MS)
        assertEquals(250L, PcmSubtitlePolicy.SILENCE_FLUSH_MS)
        assertEquals(300L, PcmSubtitlePolicy.OVERLAP_MS)
        assertEquals(320, PcmSubtitlePolicy.frameSamples())
        assertEquals(16000, PcmSubtitlePolicy.SAMPLE_RATE)
    }
}
