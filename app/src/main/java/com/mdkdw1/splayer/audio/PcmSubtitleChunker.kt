package com.mdkdw1.splayer.audio

/**
 * v0.8.9: 16kHz 모노 PCM 스트림을 에너지(RMS) 기반 VAD 로 청크로 나눈다.
 * v0.9.4: 기본 정책이 최소 1.0초 ~ 최대 2.2초·묵음 180ms 플러시·오버랩 0.25초로 짧아져
 *   연속 발화에서도 2.2초 안에 청크가 전송된다.
 *
 * - 20ms 프레임마다 RMS 를 계산해 말소리/묵음을 판정한다.
 * - 말소리가 시작되면 직전 [overlapMs] 구간(history ring)을 앞머리에 붙여(오버랩/프리롤)
 *   말머리가 잘리지 않게 하고, 절대 길이가 [minChunkMs]~[maxChunkMs] 사이일 때
 *   - 묵음이 [silenceFlushMs] 이상 이어지면 즉시 전송
 *   - 말이 계속되면 [maxChunkMs] 에서 전송
 * - 말소리가 [minSpeechMs] 도 없는 청크는 전송하지 않는다(무음 환각 방지).
 * - 내부 버퍼는 재사용하고, 청크가 완성될 때만 결과 배열을 새로 만든다(할당 최소화).
 *
 * 순수 Kotlin (JVM 단위 테스트 가능).
 */
class PcmSubtitleChunker(
    private val sampleRate: Int = PcmSubtitlePolicy.SAMPLE_RATE,
    private val minChunkMs: Long = PcmSubtitlePolicy.MIN_CHUNK_MS,
    private val maxChunkMs: Long = PcmSubtitlePolicy.MAX_CHUNK_MS,
    private val silenceFlushMs: Long = PcmSubtitlePolicy.SILENCE_FLUSH_MS,
    private val overlapMs: Long = PcmSubtitlePolicy.OVERLAP_MS,
    private val frameMs: Long = PcmSubtitlePolicy.VAD_FRAME_MS,
    private val speechRmsThreshold: Float = PcmSubtitlePolicy.SPEECH_RMS_THRESHOLD,
    private val minSpeechMs: Long = PcmSubtitlePolicy.MIN_SPEECH_MS
) {

    data class Chunk(
        /** 16k 모노 샘플 (앞머리 오버랩/프리롤 포함). */
        val samples: FloatArray,
        /** 전체 길이(ms). */
        val durationMs: Long,
        /** 말소리로 판정된 프레임의 합(ms). */
        val speechMs: Long,
        /** 앞머리에 붙은 오버랩/프리롤 샘플 수. */
        val overlapSamples: Int
    )

    private val frameSize = PcmSubtitlePolicy.frameSamples(sampleRate, frameMs)
    private val overlapSamples = PcmSubtitlePolicy.msToSamples(overlapMs, sampleRate)
    private val minChunkSamples = PcmSubtitlePolicy.msToSamples(minChunkMs, sampleRate)
    private val maxChunkSamples = PcmSubtitlePolicy.msToSamples(maxChunkMs, sampleRate)
    private val silenceFlushSamples = PcmSubtitlePolicy.msToSamples(silenceFlushMs, sampleRate)
    private val minSpeechSamples = PcmSubtitlePolicy.msToSamples(minSpeechMs, sampleRate)

    private val frameBuf = FloatArray(frameSize)
    private var framePos = 0

    // 마지막 overlapMs 구간을 들고 있는 링 버퍼 (프리롤 + 다음 청크의 앞머리 오버랩)
    private val historyRing = FloatArray(overlapSamples)
    private var historyWrite = 0
    private var historyCount = 0

    private var chunkBuf = FloatArray(16_384)
    private var chunkLen = 0
    private var countedSamples = 0      // 오버랩/프리롤을 제외한 실제 경과 샘플
    private var speechSamples = 0
    private var silenceSamples = 0
    private var overlapAtStart = 0
    private var started = false

    /** 현재 쌓이고 있는 청크의 경과 시간(ms). */
    val pendingMs: Long
        get() = PcmSubtitlePolicy.samplesToMs(countedSamples, sampleRate)

    val isChunking: Boolean
        get() = started

    /**
     * 16kHz 모노 샘플 [samples] 의 앞 [length] 개를 넣는다.
     * 이번 호출로 완성된 청크만 담은 리스트를 반환한다(보통 비어 있음).
     */
    fun feed(samples: FloatArray, length: Int = samples.size): List<Chunk> {
        val n = length.coerceAtMost(samples.size)
        if (n <= 0) return emptyList()
        var chunks: MutableList<Chunk>? = null
        var off = 0
        while (off < n) {
            val take = minOf(frameSize - framePos, n - off)
            System.arraycopy(samples, off, frameBuf, framePos, take)
            framePos += take
            off += take
            if (framePos == frameSize) {
                val chunk = processFrame()
                framePos = 0
                if (chunk != null) {
                    if (chunks == null) chunks = ArrayList(1)
                    chunks.add(chunk)
                }
            }
        }
        return chunks ?: emptyList()
    }

    fun reset() {
        framePos = 0
        historyWrite = 0
        historyCount = 0
        resetChunkState()
    }

    private fun resetChunkState() {
        chunkLen = 0
        countedSamples = 0
        speechSamples = 0
        silenceSamples = 0
        overlapAtStart = 0
        started = false
    }

    private fun processFrame(): Chunk? {
        val rms = PcmSubtitlePolicy.rms(frameBuf, 0, frameSize)
        val speech = rms >= speechRmsThreshold

        if (!started) {
            if (!speech) {
                pushHistory()
                return null
            }
            // 말소리 시작: 직전 history(프리롤)를 앞머리에 붙이고 현재 프레임부터 센다.
            started = true
            chunkLen = 0
            countedSamples = 0
            speechSamples = 0
            silenceSamples = 0
            overlapAtStart = appendHistoryToChunk()
            appendFrame()
            countedSamples += frameSize
            speechSamples += frameSize
            pushHistory()
            return maybeFlush()
        }

        appendFrame()
        countedSamples += frameSize
        if (speech) {
            speechSamples += frameSize
            silenceSamples = 0
        } else {
            silenceSamples += frameSize
        }
        pushHistory()
        return maybeFlush()
    }

    private fun maybeFlush(): Chunk? {
        val minOk = countedSamples >= minChunkSamples
        val silenceOk = silenceSamples >= silenceFlushSamples
        val maxOk = countedSamples >= maxChunkSamples
        if (!((minOk && silenceOk) || maxOk)) return null

        val hasSpeech = speechSamples >= minSpeechSamples
        val chunk = if (hasSpeech) {
            Chunk(
                samples = chunkBuf.copyOf(chunkLen),
                durationMs = PcmSubtitlePolicy.samplesToMs(chunkLen, sampleRate),
                speechMs = PcmSubtitlePolicy.samplesToMs(speechSamples, sampleRate),
                overlapSamples = overlapAtStart
            )
        } else null
        resetChunkState()
        return chunk
    }

    private fun appendFrame() {
        ensureChunkCapacity(chunkLen + frameSize)
        System.arraycopy(frameBuf, 0, chunkBuf, chunkLen, frameSize)
        chunkLen += frameSize
    }

    private fun ensureChunkCapacity(needed: Int) {
        if (needed <= chunkBuf.size) return
        var cap = chunkBuf.size
        while (cap < needed) cap *= 2
        chunkBuf = chunkBuf.copyOf(cap)
    }

    private fun pushHistory() {
        if (overlapSamples <= 0) return
        for (i in 0 until frameSize) {
            historyRing[historyWrite] = frameBuf[i]
            historyWrite++
            if (historyWrite >= overlapSamples) historyWrite = 0
        }
        historyCount = minOf(overlapSamples, historyCount + frameSize)
    }

    /** history ring 을 시간순으로 chunkBuf 앞에 복사하고 복사한 샘플 수를 반환. */
    private fun appendHistoryToChunk(): Int {
        if (overlapSamples <= 0 || historyCount <= 0) return 0
        ensureChunkCapacity(chunkLen + historyCount)
        val start = (historyWrite - historyCount + overlapSamples) % overlapSamples
        val first = minOf(historyCount, overlapSamples - start)
        System.arraycopy(historyRing, start, chunkBuf, chunkLen, first)
        if (first < historyCount) {
            System.arraycopy(historyRing, 0, chunkBuf, chunkLen + first, historyCount - first)
        }
        chunkLen += historyCount
        return historyCount
    }
}
