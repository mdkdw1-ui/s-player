package com.mdkdw1.splayer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object GroqStt {

    private const val TAG = "GroqStt"
    private const val ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
    private const val MODEL = "whisper-large-v3-turbo"
    private const val MAX_CHUNK_BYTES = 20 * 1024 * 1024
    private const val CONCURRENCY = 2
    private const val MAX_ATTEMPTS = 8

    /** 첫 청크 크기: 384KB ≈ 16kHz mono 16bit WAV 12초 분량 → 첫 자막을 몇 초 만에 띄운다. */
    const val FIRST_CHUNK_MAX_BYTES = 384 * 1024

    /** 후속 청크 크기: 2MB ≈ 65초 분량. */
    const val STREAM_CHUNK_MAX_BYTES = 2 * 1024 * 1024

    data class Segment(val startMs: Long, val endMs: Long, val text: String)
    data class Result(val text: String, val language: String?, val segments: List<Segment>)

    /** 재시도해도 소용없는 4xx 응답(400/401/403/404/413 등)을 즉시 중단시키기 위한 예외. */
    private class NonRetryableHttpException(val code: Int, val bodySnippet: String) :
        Exception("HTTP $code")

    private fun freshClient(): OkHttpClient = HttpClient.newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    suspend fun transcribe(
        wavFile: File,
        language: String = "auto",
        firstChunkMaxBytes: Int = FIRST_CHUNK_MAX_BYTES,   // 첫 청크 384KB (16kHz WAV 약 12초)
        chunkMaxBytes: Int = STREAM_CHUNK_MAX_BYTES,       // 이후 청크 2MB (약 65초)
        onChunkComplete: (suspend (segments: List<Segment>, chunkIndex: Int, totalChunks: Int) -> Unit)? = null,
        onLanguageDetected: (String) -> Unit = {},
        onProgress: (Int) -> Unit = {}
    ): Result? = withContext(Dispatchers.IO) {
        val apiKey = BuildConfig.GROQ_API_KEY
        if (apiKey.isBlank()) {
            LogBus.log(TAG, "API 키 없음")
            return@withContext null
        }

        validateWav(wavFile)?.let { info ->
            LogBus.log(TAG, "WAV: ${info.sampleRate}Hz ${info.channels}ch ${info.bitsPerSample}bit, ${wavFile.length() / 1024}KB")
        } ?: run {
            LogBus.log(TAG, "유효하지 않은 WAV 파일: ${wavFile.name}")
            return@withContext null
        }

        // 첫 청크 안에 통째로 들어오는 짧은 오디오만 단일 파일로 처리한다.
        // (첫 청크를 작게 잡았으므로 대부분은 첫 청크 우선 처리 + 나머지 병렬 경로로 간다 → 첫 자막 빠름)
        val firstMax = firstChunkMaxBytes.coerceIn(4096, MAX_CHUNK_BYTES)
        val restMax = chunkMaxBytes.coerceIn(4096, MAX_CHUNK_BYTES)
        if (wavFile.length() <= firstMax) {
            LogBus.log(TAG, "단일 파일 (${wavFile.length() / 1024}KB ≤ ${firstMax / 1024}KB)")
            val result = try {
                transcribeSingle(wavFile, language, 0L, onProgress)
            } catch (e: NonRetryableHttpException) {
                LogBus.log(TAG, "재시도 불가(HTTP ${e.code}): ${e.bodySnippet}")
                null
            }
            if (result != null) {
                result.language?.takeIf { it.isNotBlank() }?.let { onLanguageDetected(it) }
                if (onChunkComplete != null) {
                    try {
                        onChunkComplete(result.segments, 0, 1)
                        LogBus.log(TAG, "★ 단일 파일 콜백: ${result.segments.size}개 세그먼트")
                    } catch (e: Exception) {
                        LogBus.log(TAG, "onChunkComplete 예외: ${e.message}")
                    }
                }
            }
            return@withContext result
        }

        // 청크 병렬
        LogBus.log(TAG, "★★★ Groq 청크 병렬 모드 ★★★")
        LogBus.log(TAG, "   파일: ${wavFile.length() / 1024 / 1024}MB")

        val chunks = splitWav(wavFile, firstMax, restMax)
        if (chunks.isEmpty()) return@withContext null

        val total = chunks.size
        LogBus.log(TAG, "   청크 ${total}개, 동시 $CONCURRENCY 처리")

        val results = arrayOfNulls<Result>(total)
        val semaphore = Semaphore(CONCURRENCY)
        val doneCount = java.util.concurrent.atomic.AtomicInteger(0)
        val startTime = System.currentTimeMillis()
        val languageAnnounced = AtomicBoolean(false)
        val announceLanguage: (String?) -> Unit = { lang ->
            if (!lang.isNullOrBlank() && languageAnnounced.compareAndSet(false, true)) {
                try { onLanguageDetected(lang) } catch (_: Exception) {}
            }
        }

        // ===== 첫 청크 즉시 처리 (재생 시작용) =====
        try {
            val (firstFile, firstOffset) = chunks[0]
            LogBus.log(TAG, "  [첫 청크] 우선 처리 시작")
            var firstResult: Result? = null
            var attempt = 0
            while (attempt < MAX_ATTEMPTS && firstResult == null) {
                try {
                    firstResult = transcribeSingle(firstFile, language, firstOffset) {}
                    if (firstResult == null) {
                        attempt++
                        if (attempt < MAX_ATTEMPTS) {
                            val waitMs = retryWaitMs(attempt)
                            LogBus.log(TAG, "  [첫 청크] 재시도 $attempt (대기 ${waitMs / 1000}초)")
                            delay(waitMs)
                        }
                    }
                } catch (e: NonRetryableHttpException) {
                    LogBus.log(TAG, "  [첫 청크] 재시도 불가(HTTP ${e.code}): ${e.bodySnippet}")
                    break
                } catch (e: Exception) {
                    attempt++
                    if (attempt < MAX_ATTEMPTS) {
                        val waitMs = retryWaitMs(attempt)
                        delay(waitMs)
                    }
                }
            }
            firstFile.delete()
            results[0] = firstResult
            val done = doneCount.incrementAndGet()
            onProgress(done * 100 / total)
            LogBus.log(TAG, "  [첫 청크] 완료 (성공=${firstResult != null})")

            if (firstResult != null) {
                announceLanguage(firstResult.language)
                if (onChunkComplete != null) {
                    try {
                        onChunkComplete(firstResult.segments, 0, total)
                    } catch (e: Exception) {
                        LogBus.log(TAG, "onChunkComplete 예외: ${e.message}")
                    }
                }
            }
        } catch (e: Exception) {
            LogBus.log(TAG, "첫 청크 예외: ${e.message}")
        }

        // ===== 나머지 청크 병렬 =====
        try {
            coroutineScope {
                chunks.drop(1).forEachIndexed { idx, (chunkFile, offsetMs) ->
                    val i = idx + 1
                    launch(Dispatchers.IO) {
                        semaphore.withPermit {
                            val chunkMb = chunkFile.length() / 1024 / 1024
                            LogBus.log(TAG, "  [청크 ${i + 1}/$total] 시작 (offset=${offsetMs}ms, ${chunkMb}MB)")

                            var result: Result? = null
                            var attempt = 0
                            while (attempt < MAX_ATTEMPTS && result == null) {
                                try {
                                    result = transcribeSingle(chunkFile, language, offsetMs) {}
                                    if (result == null) {
                                        attempt++
                                        if (attempt < MAX_ATTEMPTS) {
                                            val waitMs = retryWaitMs(attempt)
                                            LogBus.log(TAG, "  [청크 ${i + 1}] 재시도 $attempt (대기 ${waitMs / 1000}초)")
                                            delay(waitMs)
                                        }
                                    }
                                } catch (e: NonRetryableHttpException) {
                                    LogBus.log(TAG, "  [청크 ${i + 1}] 재시도 불가(HTTP ${e.code}): ${e.bodySnippet}")
                                    break
                                } catch (e: Exception) {
                                    attempt++
                                    if (attempt < MAX_ATTEMPTS) {
                                        val waitMs = retryWaitMs(attempt)
                                        delay(waitMs)
                                    }
                                }
                            }

                            chunkFile.delete()
                            results[i] = result

                            if (result != null) {
                                announceLanguage(result.language)
                                if (onChunkComplete != null) {
                                    try {
                                        onChunkComplete(result.segments, i, total)
                                    } catch (e: Exception) {
                                        LogBus.log(TAG, "onChunkComplete 예외: ${e.message}")
                                    }
                                }
                            }

                            val done = doneCount.incrementAndGet()
                            val elapsed = System.currentTimeMillis() - startTime
                            val eta = if (done > 0) (elapsed * (total - done) / done) / 1000 else 0

                            onProgress(done * 100 / total)
                            LogBus.log(TAG, "  [청크 $done/$total] 완료 (성공=${result != null}, 남은 ${eta}초)")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            LogBus.log(TAG, "병렬 예외: ${e.message}")
        }

        val allSegments = mutableListOf<Segment>()
        var detectedLang: String? = null
        val fullText = StringBuilder()
        var success = 0

        results.forEachIndexed { i, r ->
            if (r != null) {
                success++
                allSegments.addAll(r.segments)
                if (detectedLang == null) detectedLang = r.language
                fullText.append(r.text).append(" ")
            } else {
                LogBus.log(TAG, "  청크 ${i + 1} 최종 실패")
            }
        }

        val elapsedTotal = (System.currentTimeMillis() - startTime) / 1000.0
        LogBus.log(TAG, "★★★ Groq 완료: $success/$total 청크 (%.1f초) ★★★".format(elapsedTotal))
        onProgress(100)

        if (allSegments.isEmpty()) return@withContext null

        Result(fullText.toString().trim(), detectedLang, allSegments.sortedBy { it.startMs })
    }

    private fun retryWaitMs(attempt: Int): Long = minOf(30000L, 3000L * attempt)

    private suspend fun transcribeSingle(
        wavFile: File,
        language: String,
        offsetMs: Long,
        onProgress: (Int) -> Unit
    ): Result? = withContext(Dispatchers.IO) {
        val apiKey = BuildConfig.GROQ_API_KEY
        var attemptClient: OkHttpClient? = null
        try {
            onProgress(5)
            val bodyBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", wavFile.name, wavFile.asRequestBody("audio/wav".toMediaType()))
                .addFormDataPart("model", MODEL)
                .addFormDataPart("response_format", "verbose_json")
                .addFormDataPart("timestamp_granularities[]", "segment")
                .addFormDataPart("timestamp_granularities[]", "word")   // ★ word-level 추가
                .addFormDataPart("temperature", "0")
                .addFormDataPart("prompt", "")

            if (language != "auto") bodyBuilder.addFormDataPart("language", language)

            val request = Request.Builder()
                .url(ENDPOINT)
                .header("Authorization", "Bearer $apiKey")
                .post(bodyBuilder.build())
                .build()

            onProgress(20)
            // 요청마다 새 클라이언트(Android DNS 캐시 초기화 목적). 응답 후 반드시 releaseClient 로 정리한다.
            val client = freshClient()
            attemptClient = client
            client.newCall(request).execute().use { resp ->
                onProgress(80)
                val bodyStr = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    LogBus.log(TAG, "HTTP ${resp.code}: ${bodyStr.take(200)}")
                    if (resp.code in 400..499 && resp.code != 408 && resp.code != 429) {
                        throw NonRetryableHttpException(resp.code, bodyStr.take(160))
                    }
                    return@withContext null
                }

                val json = JSONObject(bodyStr)
                val text = json.optString("text", "")
                val detectedLang: String? = if (json.has("language") && !json.isNull("language"))
                    json.getString("language") else null

                // ===== 환각 필터 + Word-based 재구성 =====
                val segments = mutableListOf<Segment>()

                // 1) 원본 세그먼트에서 환각 필터
                val filteredSegments = mutableListOf<Pair<Double, Double>>()  // (start, end) 신뢰 구간
                val segsArr = json.optJSONArray("segments")
                if (segsArr != null) {
                    for (i in 0 until segsArr.length()) {
                        val s = segsArr.getJSONObject(i)
                        val noSpeech = s.optDouble("no_speech_prob", 0.0)
                        val avgLogprob = s.optDouble("avg_logprob", 0.0)
                        val compression = s.optDouble("compression_ratio", 0.0)
                        val start = s.optDouble("start", 0.0)
                        val end = s.optDouble("end", 0.0)
                        val segText = s.optString("text", "").trim()

                        val isHallucination =
                            noSpeech > 0.9 ||                          // 무음 확률 극히 높음만
                            avgLogprob < -2.5 ||                       // 신뢰도 극히 낮음만
                            compression > 3.0 ||                       // 반복 극심
                            (end - start) < 0.3 ||                     // 0.3초 미만
                            segText.length < 2 ||                      // 1글자 이하
                            segText.matches(Regex("^(ん|음|♪|\\.+|。+|、+)+$"))  // 노이즈만

                        if (!isHallucination) {
                            filteredSegments.add(start to end)
                        } else {
                            LogBus.log(TAG, "  [필터] 환각 제거: '$segText' (noSpeech=$noSpeech, logprob=$avgLogprob)")
                        }
                    }
                }

                // 2) Word-level 데이터로 세그먼트 재구성 (더 정확)
                val wordsArr = json.optJSONArray("words")
                var wordsUsed = false
                if (wordsArr != null && wordsArr.length() > 0) {
                    val words = mutableListOf<GroqParser.TimedWord>()
                    for (i in 0 until wordsArr.length()) {
                        val w = wordsArr.getJSONObject(i)
                        val ws = w.optDouble("start", 0.0)
                        val we = w.optDouble("end", 0.0)
                        val wt = w.optString("word", "")
                        if (wt.isNotBlank() && we > ws) {
                            words.add(GroqParser.TimedWord(ws, we, wt))
                        }
                    }
                    if (words.isNotEmpty()) {
                        // 세그먼트 배열이 있으면 환각 필터를 통과한 구간의 단어만 사용한다.
                        val allowed = if (segsArr != null) filteredSegments else null
                        val grouped = GroqParser.groupWords(words, offsetMs, allowed)
                        grouped.forEach { segments.add(Segment(it.startMs, it.endMs, it.text)) }
                        LogBus.log(TAG, "  Word-based 재구성: ${words.size}단어 → ${segments.size}세그먼트")
                        wordsUsed = true
                    }
                }
                if (!wordsUsed) {
                    if (filteredSegments.isNotEmpty()) {
                        // Word 데이터 없으면 세그먼트 기반 (필터만 적용)
                        val segsArr2 = json.optJSONArray("segments")
                        if (segsArr2 != null) {
                            for (i in 0 until segsArr2.length()) {
                                val s = segsArr2.getJSONObject(i)
                                val start = s.optDouble("start", 0.0)
                                val end = s.optDouble("end", 0.0)
                                val t = s.optString("text", "").trim()
                                val passed = filteredSegments.any { kotlin.math.abs(it.first - start) < 1e-6 }
                                if (t.isNotEmpty() && passed) {
                                    segments.add(Segment(
                                        (start * 1000).toLong() + offsetMs,
                                        (end * 1000).toLong() + offsetMs,
                                        t
                                    ))
                                }
                            }
                        }
                    } else if (segsArr == null && text.isNotBlank()) {
                        segments.add(Segment(offsetMs, offsetMs, text))
                    }
                }

                onProgress(100)
                Result(text, detectedLang, segments)
            }
        } catch (e: NonRetryableHttpException) {
            throw e
        } catch (e: Exception) {
            LogBus.log(TAG, "예외: ${e.message}")
            null
        } finally {
            attemptClient?.let { HttpClient.releaseClient(it) }
        }
    }

    private fun validateWav(input: File): WavHeader.Info? = try {
        RandomAccessFile(input, "r").use { raf ->
            WavHeader.parse(raf.length()) { pos, buf, off, len ->
                raf.seek(pos)
                raf.read(buf, off, len)
            }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * WAV 파일을 스트리밍 방식으로 청크 분할.
     * - RandomAccessFile 사용 → 메모리 절약 (수 GB 파일도 OK)
     * - 첫 청크는 작게 (빠른 재생 시작용)
     * - RIFF 청크를 실제로 순회해 data 오프셋을 찾는다 (44바이트 고정 가정 제거).
     */
    private fun splitWav(
        input: File,
        firstMaxBytes: Int,
        restMaxBytes: Int
    ): List<Pair<File, Long>> {
        val out = mutableListOf<Pair<File, Long>>()
        val fileSize = input.length()
        if (fileSize < 44) return emptyList()

        RandomAccessFile(input, "r").use { raf ->
            val info = WavHeader.parse(fileSize) { pos, buf, off, len ->
                raf.seek(pos)
                raf.read(buf, off, len)
            }
            if (info == null) {
                LogBus.log(TAG, "WAV 헤더 파싱 실패")
                return emptyList()
            }
            val sampleRate = info.sampleRate
            val channels = info.channels
            val bitsPerSample = info.bitsPerSample
            val bytesPerSecond = info.bytesPerSecond
            if (bytesPerSecond <= 0) {
                LogBus.log(TAG, "WAV 헤더 이상: sr=$sampleRate, ch=$channels, bps=$bitsPerSample")
                return emptyList()
            }

            val dataStart = info.dataOffset
            val dataEnd = info.dataOffset + info.dataSize
            var dataOffset = dataStart
            var chunkIdx = 0
            val buf = ByteArray(256 * 1024)  // 256KB 버퍼

            while (dataOffset < dataEnd) {
                val maxBytes = if (chunkIdx == 0) firstMaxBytes else restMaxBytes
                val chunkDataMax = (maxBytes - 44).toLong()
                if (chunkDataMax <= 0) break
                val actualSize = minOf(chunkDataMax, dataEnd - dataOffset).toInt()
                if (actualSize <= 0) break

                val outFile = File(input.parentFile, "${input.nameWithoutExtension}_chunk$chunkIdx.wav")

                outFile.outputStream().use { os ->
                    // 새 WAV 헤더 생성
                    os.write(buildWavHeader(actualSize, sampleRate, channels, bitsPerSample))

                    // 원본에서 청크 데이터만 스트리밍 복사
                    raf.seek(dataOffset)
                    var remaining = actualSize
                    while (remaining > 0) {
                        val toRead = minOf(buf.size, remaining)
                        val n = raf.read(buf, 0, toRead)
                        if (n <= 0) break
                        os.write(buf, 0, n)
                        remaining -= n
                    }
                }

                val offsetMs = ((dataOffset - dataStart) * 1000L) / bytesPerSecond
                out.add(outFile to offsetMs)

                dataOffset += actualSize
                chunkIdx++

                LogBus.log(TAG, "  청크 $chunkIdx: ${actualSize / 1024}KB, offset=${offsetMs}ms")
            }
        }

        LogBus.log(TAG, "★★★ 청크 분할 완료: 총 ${out.size}개 (스트리밍) ★★★")
        return out
    }

    private fun buildWavHeader(dataSize: Int, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val totalSize = 36 + dataSize
        val header = ByteArray(44)
        System.arraycopy("RIFF".toByteArray(), 0, header, 0, 4)
        writeIntLE(header, 4, totalSize)
        System.arraycopy("WAVE".toByteArray(), 0, header, 8, 4)
        System.arraycopy("fmt ".toByteArray(), 0, header, 12, 4)
        writeIntLE(header, 16, 16)
        writeShortLE(header, 20, 1)
        writeShortLE(header, 22, channels)
        writeIntLE(header, 24, sampleRate)
        writeIntLE(header, 28, byteRate)
        writeShortLE(header, 32, blockAlign)
        writeShortLE(header, 34, bitsPerSample)
        System.arraycopy("data".toByteArray(), 0, header, 36, 4)
        writeIntLE(header, 40, dataSize)
        return header
    }

    private fun writeIntLE(arr: ByteArray, offset: Int, v: Int) {
        arr[offset] = (v and 0xFF).toByte()
        arr[offset + 1] = ((v ushr 8) and 0xFF).toByte()
        arr[offset + 2] = ((v ushr 16) and 0xFF).toByte()
        arr[offset + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(arr: ByteArray, offset: Int, v: Int) {
        arr[offset] = (v and 0xFF).toByte()
        arr[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }
}
