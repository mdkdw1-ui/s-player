package com.mdkdw1.splayer.audio

/**
 * v0.8.9: 16kHz 모노 PCM 스트림을 에너지(RMS) 기반 VAD 로 청크로 나눈다.
 * v0.9.4: 기본 정책이 최소 1.0초 ~ 최대 2.2초·묵음 180ms 플러시·오버랩 0.25초로 짧아져
 *   연속 발화에서도 2.2초 안에 청크가 전송된다.
 * v0.9.7: 기본 정책이 최소 0.8초 ~ 최대 2.0초·묵음 120ms 플러시로 더 짧아져
 *   짧은 발화·긴 연속 발화 모두 자막이 빨리 뜬다(오버랩 0.25초 유지).
 * v0.9.5: VAD 기반 끝점 감지 개선.
 *   - [AdaptiveVadClassifier] 로 노이즈 플로어 적응 + 히스테리시스(말끝 유지) + ZCR 잡음 배제.
 *   - [SpeechHint] (Silero VAD 모델이 있을 때) 가 프레임별 발화 여부를 알려주면 기본 판정보다 우선한다.
 *   - 최대 길이(MAX_CHUNK_MS 등)에 닿으면 곧바로 자르지 않고, 청크 안(최소 길이 이후 구간)의 가장 최근
 *     묵음(비발화) 프레임 뒤에서 자른 뒤 나머지 프레임을 다음 청크로 이어 간다.
 *     → 말 중간(단어 안)에서 잘리는 현상을 줄이고, 남은 프레임을 버리지 않는다.
 *
 * - 20ms 프레임마다 RMS/ZCR 을 계산해 말소리/묵음을 판정한다.
 * - 말소리가 시작되면 직전 [overlapMs] 구간(history ring)을 앞머리에 붙여(오버랩/프리롤)
 *   말머리가 잘리지 않게 하고, 절대 길이가 [minChunkMs]~[maxChunkMs] 사이일 때
 *   - 묵음이 [silenceFlushMs] 이상 이어지면 즉시 전송
 *   - 말이 계속되면 [maxChunkMs] 부근의 묵음 경계(없으면 정확히 최대 길이)에서 전송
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
    private val minSpeechMs: Long = PcmSubtitlePolicy.MIN_SPEECH_MS,
    /** v0.9.5: Silero VAD 등 외부 프레임 힌트(없으면 기본 적응형 에너지/ZCR 판정만). */
    private val speechHint: SpeechHint? = null,
    /** v0.9.5: 배속 등으로 최대 청크 길이가 런타임에 바뀔 때 공급자(없으면 [maxChunkMs]). */
    private val maxChunkMsProvider: (() -> Long)? = null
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
    private val minChunkFrames = ((minChunkSamples + frameSize - 1) / frameSize).coerceAtLeast(1)

    private val classifier = AdaptiveVadClassifier(baseThreshold = speechRmsThreshold)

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

    // 청크 안의 카운트된 프레임별 RMS/발화 여부 (소프트 경계 탐색용)
    private var countedFrames = 0
    private var frameRms = FloatArray(512)
    private var frameSpeech = BooleanArray(512)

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
        classifier.reset()
        try {
            speechHint?.reset()
        } catch (_: Throwable) {
        }
        resetChunkState()
    }

    private fun resetChunkState() {
        chunkLen = 0
        countedSamples = 0
        speechSamples = 0
        silenceSamples = 0
        overlapAtStart = 0
        started = false
        countedFrames = 0
    }

    private fun processFrame(): Chunk? {
        val rms = PcmSubtitlePolicy.rms(frameBuf, 0, frameSize)
        val adaptiveSpeech = classifier.isSpeech(frameBuf, frameSize, rms)
        val hintSpeech = try {
            speechHint?.onFrame(frameBuf, frameSize, sampleRate)
        } catch (_: Throwable) {
            null
        }
        val speech = hintSpeech ?: adaptiveSpeech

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
            countedFrames = 0
            overlapAtStart = appendHistoryToChunk()
            recordFrame(rms, speech)
            pushHistory()
            return maybeFlush()
        }

        recordFrame(rms, speech)
        pushHistory()
        return maybeFlush()
    }

    private fun recordFrame(rms: Float, speech: Boolean) {
        appendFrame()
        ensureFrameMetaCapacity(countedFrames + 1)
        frameRms[countedFrames] = rms
        frameSpeech[countedFrames] = speech
        countedFrames++
        countedSamples += frameSize
        if (speech) {
            speechSamples += frameSize
            silenceSamples = 0
        } else {
            silenceSamples += frameSize
        }
    }

    private fun ensureFrameMetaCapacity(needed: Int) {
        if (needed <= frameRms.size) return
        var cap = frameRms.size
        while (cap < needed) cap *= 2
        frameRms = frameRms.copyOf(cap)
        frameSpeech = frameSpeech.copyOf(cap)
    }

    private fun effectiveMaxSamples(): Int {
        val provider = maxChunkMsProvider ?: return maxChunkSamples
        val ms = try {
            provider()
        } catch (_: Throwable) {
            maxChunkMs
        }
        if (ms <= 0L) return maxChunkSamples
        return PcmSubtitlePolicy.msToSamples(ms, sampleRate)
    }

    private fun maybeFlush(): Chunk? {
        val maxNow = effectiveMaxSamples()
        val minOk = countedSamples >= minChunkSamples
        val silenceOk = silenceSamples >= silenceFlushSamples
        val maxOk = countedSamples >= maxNow
        if (!((minOk && silenceOk) || maxOk)) return null

        if (maxOk && !(minOk && silenceOk)) {
            // 최대 길이 도달: 직전 구간의 묵음 경계에서 자를 수 있으면 단어 잘림을 피한다.
            val soft = trySoftBoundarySplit()
            if (soft != null) return soft
        }
        return emitWholeChunk()
    }

    /**
     * v0.9.5: 최대 길이에 닿았을 때 청크 안(최소 길이 이후 구간)의 가장 최신 비발화(묵음) 프레임 뒤에서
     * 자르고, 그 뒤의 프레임들은 앞 청크 꼬리 [overlapMs] 와 함께 다음 청크로 이어 간다.
     * 묵음 경계가 없으면(연속 발화) null → 호출부가 정확히 최대 길이에서 자른다.
     */
    private fun trySoftBoundarySplit(): Chunk? {
        if (countedFrames < 2) return null
        if (speechSamples < minSpeechSamples) return null
        val from = minChunkFrames - 1
        var splitIdx = -1
        for (j in countedFrames - 1 downTo from) {
            if (!frameSpeech[j]) {
                splitIdx = j
                break
            }
        }
        if (splitIdx < 0) return null
        val boundaryFrames = splitIdx + 1
        if (boundaryFrames >= countedFrames) return null   // 현재 프레임 끝 = 정확히 최대 길이와 동일

        val emittedSamples = overlapAtStart + boundaryFrames * frameSize
        if (emittedSamples <= 0 || emittedSamples > chunkLen) return null

        var emittedSpeechFrames = 0
        for (i in 0 until boundaryFrames) if (frameSpeech[i]) emittedSpeechFrames++
        val emittedSpeechSamples = emittedSpeechFrames * frameSize
        val chunk = if (emittedSpeechSamples >= minSpeechSamples) {
            Chunk(
                samples = chunkBuf.copyOf(emittedSamples),
                durationMs = PcmSubtitlePolicy.samplesToMs(emittedSamples, sampleRate),
                speechMs = PcmSubtitlePolicy.samplesToMs(emittedSpeechSamples, sampleRate),
                overlapSamples = overlapAtStart
            )
        } else null

        // 남은 프레임(다음 청크로 이어 갈 부분) 백업
        val remFrames = countedFrames - boundaryFrames
        val remLen = remFrames * frameSize
        val remSamples = FloatArray(remLen)
        System.arraycopy(chunkBuf, emittedSamples, remSamples, 0, remLen)
        val remRms = FloatArray(remFrames) { frameRms[boundaryFrames + it] }
        val remSpeech = BooleanArray(remFrames) { frameSpeech[boundaryFrames + it] }

        // 다음 청크 앞머리 오버랩 = 방금 내보낸 청크의 마지막 overlapMs
        val ovLen = if (overlapSamples > 0) minOf(overlapSamples, emittedSamples) else 0
        val ovTail = if (ovLen > 0) chunkBuf.copyOfRange(emittedSamples - ovLen, emittedSamples) else null

        resetChunkState()
        started = true
        if (ovLen > 0 && ovTail != null) {
            ensureChunkCapacity(ovLen + remLen)
            System.arraycopy(ovTail, 0, chunkBuf, 0, ovLen)
            overlapAtStart = ovLen
            chunkLen = ovLen
        }
        ensureChunkCapacity(chunkLen + remLen)
        System.arraycopy(remSamples, 0, chunkBuf, chunkLen, remLen)
        chunkLen += remLen

        ensureFrameMetaCapacity(remFrames)
        for (i in 0 until remFrames) {
            frameRms[i] = remRms[i]
            frameSpeech[i] = remSpeech[i]
        }
        countedFrames = remFrames
        countedSamples = remFrames * frameSize
        speechSamples = 0
        for (i in 0 until remFrames) if (remSpeech[i]) speechSamples += frameSize
        silenceSamples = 0
        for (i in remFrames - 1 downTo 0) {
            if (!remSpeech[i]) silenceSamples += frameSize else break
        }
        return chunk
    }

    private fun emitWholeChunk(): Chunk? {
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
