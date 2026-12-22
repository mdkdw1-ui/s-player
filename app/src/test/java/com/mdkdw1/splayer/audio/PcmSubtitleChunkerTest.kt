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
    fun speechThen100msSilence_flushesQuickly() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(concat(tone(1200), silence(300)))
        assertEquals(1, chunks.size)
        val c = chunks[0]
        // 1200ms 말 + 100ms 묵음(20ms 프레임 5개)에서 최소 500ms 조건을 넘겨 즉시 전송
        assertEquals(1300L, c.durationMs)
        assertEquals(1200L, c.speechMs)
        assertEquals(0, c.overlapSamples)
        assertEquals(PcmSubtitlePolicy.msToSamples(1300, rate), c.samples.size)
        // 남은 200ms 묵음은 새 청크를 시작하지 않는다
        assertFalse(chunker.isChunking)
    }

    @Test
    fun shortSpeech_waitsForMinChunk500msEvenWithSilence() {
        val chunker = PcmSubtitleChunker()
        // 0.3초 말 + 긴 묵음: 0.3초 말 직후엔 최소 0.5초 미달 → 묵음이 이어져 0.5초에서 전송
        val chunks = chunker.feed(concat(tone(300), silence(3000)))
        assertEquals(1, chunks.size)
        assertEquals(PcmSubtitlePolicy.MIN_CHUNK_MS, chunks[0].durationMs)
        assertEquals(500L, chunks[0].durationMs)
        assertEquals(300L, chunks[0].speechMs)
    }

    @Test
    fun continuousSpeech_splitsAtMax1300ms_with160msOverlap() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(tone(9200))
        // 1300ms × 7 = 9100ms 에서 7개, 남은 100ms 는 아직 최소 길이 미달
        assertEquals(7, chunks.size)

        val first = chunks[0]
        assertEquals(1300L, first.durationMs)
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS, first.durationMs)
        assertEquals(PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.MAX_CHUNK_MS, rate), first.samples.size)
        assertEquals(0, first.overlapSamples)

        val second = chunks[1]
        // counted(오버랩 제외)가 1300ms에서 잘리고, 앞머리 160ms 오버랩이 붙어 전체 길이는 1460ms
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS + PcmSubtitlePolicy.OVERLAP_MS, second.durationMs)
        assertEquals(1460L, second.durationMs)
        assertEquals(PcmSubtitlePolicy.msToSamples(1460, rate), second.samples.size)
        assertEquals(PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.OVERLAP_MS, rate), second.overlapSamples)
        // 앞 0.16초 오버랩은 직전 청크의 마지막 0.16초와 정확히 같아야 한다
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
        // 빠른 청킹: 첫 청크가 2.0초를 넘지 않는다
        assertTrue(chunks[0].durationMs <= 2000L)
    }

    @Test
    fun onsetAfterSilence_includes160msPreroll() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(concat(silence(500), tone(1200), silence(300)))
        assertEquals(1, chunks.size)
        val c = chunks[0]
        // 프리롤 160ms + 말 1200ms + 묵음 100ms
        assertEquals(1460L, c.durationMs)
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
        // 1500ms 말 → 최대 1300ms 에서 한 청크가 나가고 남은 200ms 가 쌓인다
        chunker.feed(tone(1500))
        assertTrue(chunker.isChunking)
        assertEquals(200L, chunker.pendingMs)
        chunker.reset()
        assertFalse(chunker.isChunking)
        assertEquals(0L, chunker.pendingMs)

        // reset 후에는 이전 히스토리가 없으므로 첫 청크의 오버랩이 0 이어야 한다
        val chunks = chunker.feed(concat(tone(1200), silence(300)))
        assertEquals(1, chunks.size)
        assertEquals(0, chunks[0].overlapSamples)
    }

    @Test
    fun policyConstants_matchLatencyRequirements() {
        assertEquals(500L, PcmSubtitlePolicy.MIN_CHUNK_MS)
        assertEquals(1300L, PcmSubtitlePolicy.MAX_CHUNK_MS)
        assertEquals(100L, PcmSubtitlePolicy.SILENCE_FLUSH_MS)
        assertEquals(160L, PcmSubtitlePolicy.OVERLAP_MS)
        assertEquals(2, PcmSubtitlePolicy.QUEUE_CAPACITY)
        assertEquals(3000L, PcmSubtitlePolicy.MAX_QUEUE_AGE_MS)
        assertEquals(4500L, PcmSubtitlePolicy.HIDE_AFTER_IDLE_MS)
        assertEquals(320, PcmSubtitlePolicy.frameSamples())
        assertEquals(16000, PcmSubtitlePolicy.SAMPLE_RATE)
        // v0.9.4 값(1000/2200/180)보다 더 짧아 첫 자막·묵음 플러시가 빨라진다
        assertTrue(PcmSubtitlePolicy.MIN_CHUNK_MS < 1000L)
        assertTrue(PcmSubtitlePolicy.MAX_CHUNK_MS < 2200L)
        assertTrue(PcmSubtitlePolicy.SILENCE_FLUSH_MS < 180L)
        assertEquals(3200L, PcmSubtitlePolicy.TRANSLATION_TIMEOUT_MS)
    }

    @Test
    fun queue_skipsChunksOlderThan3000ms_andCapsAtTwo() {
        var now = 0L
        val q = BoundedUtteranceQueue<String>(PcmSubtitlePolicy.QUEUE_CAPACITY) { now }
        q.offer("old")           // t = 0
        now = 1000L
        q.offer("fresh")         // t = 1000
        now = 3000L              // old 대기 3000ms (경계값 → 아직 신선), fresh 2000ms
        assertEquals("old", q.takeNext(PcmSubtitlePolicy.MAX_QUEUE_AGE_MS))
        assertEquals(0L, q.staleDroppedCount)

        now = 5000L
        val q2 = BoundedUtteranceQueue<String>(PcmSubtitlePolicy.QUEUE_CAPACITY) { now }
        q2.offer("stale1")       // t = 5000
        now = 6000L
        q2.offer("stale2")       // t = 6000
        now = 9000L              // stale1 4000ms(>3000) 스킵, stale2 3000ms(경계 → 신선)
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

    // ===== v0.9.5: VAD 기반 말 끊김 방지 (소프트 경계 · Silero 힌트 · 적응형 판정) =====

    @Test
    fun softBoundarySplit_cutsAtPauseInsteadOfMidWord_andCarriesRemainderWithoutLoss() {
        val chunker = PcmSubtitleChunker()
        // 1.0초 말 + 0.06초 쉼(100ms 미만이라 플러시 안 됨) + 1.4초 말 = 2.46초
        // 1.3초 최대 길이에 닿으면 직전의 0.06초 쉼(1.0~1.06초) 직후에서 자르고 나머지를 다음 청크로 이어 간다.
        val first = tone(1000)
        val pause = silence(60)
        val rest = tone(1400)
        val input = concat(first, pause, rest)
        val chunks = chunker.feed(input)

        assertEquals(2, chunks.size)
        val c1 = chunks[0]
        // 1.0초 말 + 0.06초 쉼 = 1.06초에서 잘림 (1.3초 지점의 말 중간을 자르지 않음)
        assertEquals(1060L, c1.durationMs)
        assertEquals(1000L, c1.speechMs)
        assertEquals(0, c1.overlapSamples)
        assertEquals(PcmSubtitlePolicy.msToSamples(1060, rate), c1.samples.size)
        // 첫 청크는 원본의 0~1.06초와 정확히 같아야 한다
        val firstLen = PcmSubtitlePolicy.msToSamples(1060, rate)
        for (i in 0 until firstLen) assertEquals("c1[$i]", input[i], c1.samples[i], 0f)

        val c2 = chunks[1]
        // 다음 청크: 앞 청크 꼬리 160ms 오버랩 + 이어받은 카운트 1.3초 = 1.46초
        assertEquals(PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.OVERLAP_MS, rate), c2.overlapSamples)
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS + PcmSubtitlePolicy.OVERLAP_MS, c2.durationMs)
        assertEquals(1460L, c2.durationMs)
        assertEquals(PcmSubtitlePolicy.msToSamples(1460, rate), c2.samples.size)
        // 오버랩을 뺀 나머지는 원본의 1.06초~2.36초와 정확히 같아야 한다(샘플 손실/중복 없음)
        val counted2 = PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.MAX_CHUNK_MS, rate)
        assertEquals(counted2, c2.samples.size - c2.overlapSamples)
        for (i in 0 until counted2) {
            assertEquals("c2[$i]", input[firstLen + i], c2.samples[c2.overlapSamples + i], 0f)
        }
        // 오버랩 앞머리는 첫 청크 마지막 160ms 와 같다
        for (i in 0 until c2.overlapSamples) {
            assertEquals(c1.samples[c1.samples.size - c2.overlapSamples + i], c2.samples[i], 0f)
        }
    }

    @Test
    fun softBoundarySplit_prefersLatestPauseAfterMinChunk() {
        val chunker = PcmSubtitleChunker()
        // 1.0초 말 + 40ms 쉼 + 1.16초 말 → 최대 길이(2.2초) 시점에 최신 쉼(1.0~1.04초) 직후에서 자름
        val input = concat(tone(1000), silence(40), tone(1160))
        val chunks = chunker.feed(input)
        assertEquals(1, chunks.size)
        assertEquals(1040L, chunks[0].durationMs)
        assertEquals(1000L, chunks[0].speechMs)
        // 잘린 끝 40ms 는 묵음 프레임이다
        val tailStart = chunks[0].samples.size - PcmSubtitlePolicy.msToSamples(40, rate)
        for (i in tailStart until chunks[0].samples.size) assertEquals(0f, chunks[0].samples[i], 0f)
        // 남은 말(1.16초)은 아직 최소 길이 미달이므로 청커가 이어서 쌓고 있다
        assertTrue(chunker.isChunking)
    }

    @Test
    fun continuousSpeechWithNoPause_stillCutsAtExactMax() {
        val chunker = PcmSubtitleChunker()
        val chunks = chunker.feed(tone(2300))
        assertEquals(1, chunks.size)
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS, chunks[0].durationMs)
        assertEquals(
            PcmSubtitlePolicy.msToSamples(PcmSubtitlePolicy.MAX_CHUNK_MS, rate),
            chunks[0].samples.size
        )
    }

    @Test
    fun dynamicMaxChunkProvider_isRespected() {
        val chunker = PcmSubtitleChunker(maxChunkMsProvider = { 1500L })
        val chunks = chunker.feed(tone(5000))
        assertTrue(chunks.size >= 3)
        assertEquals(1500L, chunks[0].durationMs)
        for (c in chunks) {
            val countedMs = c.durationMs - PcmSubtitlePolicy.samplesToMs(c.overlapSamples, rate)
            assertTrue("countedMs=$countedMs", countedMs in 1000L..1500L)
        }
    }

    @Test
    fun speechHintOverride_trueOnSilence_startsAndEmitsChunk() {
        // Silero VAD 가 발화로 판단한 경우: 에너지가 0 인 묵음이어도 발화로 처리한다.
        val alwaysSpeech = object : SpeechHint {
            override fun onFrame(frame: FloatArray, length: Int, sampleRate: Int): Boolean = true
            override fun reset() {}
        }
        val chunker = PcmSubtitleChunker(speechHint = alwaysSpeech)
        val chunks = chunker.feed(FloatArray(PcmSubtitlePolicy.msToSamples(2300, rate)))
        assertEquals(1, chunks.size)
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS, chunks[0].durationMs)
        assertEquals(PcmSubtitlePolicy.MAX_CHUNK_MS, chunks[0].speechMs)
    }

    @Test
    fun speechHintOverride_falseOnTone_suppressesChunk() {
        val neverSpeech = object : SpeechHint {
            override fun onFrame(frame: FloatArray, length: Int, sampleRate: Int): Boolean = false
            override fun reset() {}
        }
        val chunker = PcmSubtitleChunker(speechHint = neverSpeech)
        val chunks = chunker.feed(tone(4000))
        assertTrue(chunks.isEmpty())
        assertFalse(chunker.isChunking)
    }

    @Test
    fun speechHintNull_returningHint_fallsBackToEnergyVad() {
        val noHint = object : SpeechHint {
            override fun onFrame(frame: FloatArray, length: Int, sampleRate: Int): Boolean? = null
            override fun reset() {}
        }
        val chunker = PcmSubtitleChunker(speechHint = noHint)
        val chunks = chunker.feed(concat(tone(1200), silence(300)))
        assertEquals(1, chunks.size)
        // 에너지 VAD 폴백: 1200ms 말 + 100ms 묵음 플러시 = 1300ms
        assertEquals(1300L, chunks[0].durationMs)
    }

    @Test
    fun reset_resetsSpeechHint() {
        var resets = 0
        val hint = object : SpeechHint {
            override fun onFrame(frame: FloatArray, length: Int, sampleRate: Int): Boolean? = null
            override fun reset() { resets++ }
        }
        val chunker = PcmSubtitleChunker(speechHint = hint)
        chunker.feed(tone(500))
        chunker.reset()
        assertTrue(resets >= 1)
    }

    @Test
    fun highZcrDigitalBuzz_isNotTreatedAsSpeech() {
        val chunker = PcmSubtitleChunker()
        // 교번 ±0.02 (RMS 0.02, ZCR 1.0) — 임계값을 살짝 넘지만 발화로 보지 않는다
        val n = PcmSubtitlePolicy.msToSamples(3000, rate)
        val buzz = FloatArray(n) { i -> if (i % 2 == 0) 0.02f else -0.02f }
        val chunks = chunker.feed(buzz)
        assertTrue(chunks.isEmpty())
        assertFalse(chunker.isChunking)
    }

    @Test
    fun policyConstants_v095VadValues() {
        assertEquals(2.5f, PcmSubtitlePolicy.NOISE_FLOOR_RATIO, 0f)
        assertEquals(0.55f, PcmSubtitlePolicy.HOLD_THRESHOLD_RATIO, 0f)
        // v0.9.7: 말끝 hangover 2→1 프레임(40→20ms), Silero minSilence 0.15→0.10초
        assertEquals(1, PcmSubtitlePolicy.HANGOVER_FRAMES)
        assertEquals(0.10f, PcmSubtitlePolicy.SILERO_MIN_SILENCE_SEC, 0f)
        assertEquals(0.85f, PcmSubtitlePolicy.ZCR_MAX_SPEECH, 0f)
        assertEquals(0.03f, PcmSubtitlePolicy.MAX_ADAPTIVE_RMS_THRESHOLD, 0f)
        assertEquals(0.5f, PcmSubtitlePolicy.SILERO_VAD_THRESHOLD, 0f)
        assertEquals(512, PcmSubtitlePolicy.SILERO_WINDOW_SIZE)
    }
}
