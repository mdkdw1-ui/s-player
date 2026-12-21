package com.mdkdw1.splayer

import android.content.Context
import android.net.Uri
import com.mdkdw1.splayer.audio.AudioDecoder
import com.mdkdw1.splayer.audio.AudioPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

object SubtitlePipeline {

    private const val TAG = "SubtitlePipeline"

    /** 첫 청크 크기: 384KB ≈ 16kHz mono 16bit WAV 12초 → 시작 직후 몇 초 안에 첫 자막 표시. */
    const val FIRST_CHUNK_MAX_BYTES = GroqStt.FIRST_CHUNK_MAX_BYTES

    /** 후속 청크 크기: 2MB ≈ 65초. */
    const val STREAM_CHUNK_MAX_BYTES = GroqStt.STREAM_CHUNK_MAX_BYTES

    data class Segment(
        val startMs: Long,
        val endMs: Long,
        val original: String,
        val translated: String,
        /** v0.9.6: 문맥 이어 번역으로 직전 세그먼트를 합쳐 보정한 결과인지(대본/타임라인에서 직전 줄과 교체). */
        val mergedFromPrevious: Boolean = false
    )

    data class Progress(
        val stage: String,
        val percent: Int,
        val message: String = "",
        val engine: String? = null
    )

    suspend fun run(
        context: Context,
        sourceUri: Uri,
        model: WhisperModel,
        sourceLang: String = "auto",
        targetLang: String = "ko",
        onProgress: (Progress) -> Unit,
        onSegment: (Segment) -> Unit,
        onLanguageDetected: (String) -> Unit = {}
    ): File? = withContext(Dispatchers.IO) {
        LogBus.log(TAG, "=== 로컬 START (model=${model.id})")
        onProgress(Progress("copy", 0, "파일 복사 중..."))
        val inputFile = copyToCache(context, sourceUri)
        if (inputFile == null) { onProgress(Progress("error", 0, "복사 실패")); return@withContext null }
        onProgress(Progress("copy", 100, "복사 완료"))

        onProgress(Progress("decode", 0, "오디오 디코딩 중..."))
        val wavFile = AudioPaths.tempWav(context, "test")
        if (wavFile.exists()) wavFile.delete()
        val ok = try { AudioDecoder.decodeToWav(inputFile, wavFile) }
        catch (e: Exception) { LogBus.log(TAG, "디코딩 예외: ${e.message}"); false }
        if (!ok || !wavFile.exists()) { onProgress(Progress("error", 0, "디코딩 실패")); return@withContext null }
        onProgress(Progress("decode", 100, "디코딩 완료"))

        runSttAndTranslate(context, wavFile, model, sourceLang, targetLang, onProgress, onSegment, null, onLanguageDetected)
    }

    // ================== URL ==================
    suspend fun runFromUrl(
        context: Context,
        url: String,
        model: WhisperModel,
        sourceLang: String = "auto",
        targetLang: String = "ko",
        onProgress: (Progress) -> Unit,
        onSegment: (Segment) -> Unit,
        onStreamInfo: (StreamResult) -> Unit = {},
        onLanguageDetected: (String) -> Unit = {}
    ): File? = withContext(Dispatchers.IO) {
        LogBus.log(TAG, "=== URL START (model=${model.id})")

        if (SubtitleCache.exists(context, url, targetLang)) {
            LogBus.log(TAG, "캐시 히트!")
            onProgress(Progress("cache", 100, "캐시된 자막 로드", "cache"))
            val srt = SubtitleCache.read(context, url, targetLang)
            if (srt != null) {
                SubtitleCache.readMeta(context, url, targetLang)?.let { onStreamInfo(it) }
                SubtitleCache.parseSrt(srt).forEach { onSegment(it) }
                return@withContext SubtitleCache.srtFile(context, url, targetLang)
            }
        }

        onProgress(Progress("extract", 0, "영상 정보 추출 중..."))
        // 직접 미디어 URL(.m3u8/.mp4 등) 이면 NewPipe 추출 없이 그대로 사용한다.
        val info = if (MediaUrlUtils.isMediaStreamUrl(url)) {
            MediaUrlUtils.directStreamResult(url)
        } else {
            StreamExtractor.extract(url).getOrNull()
        }
        if (info == null) { onProgress(Progress("error", 0, "스트림 추출 실패")); return@withContext null }
        onStreamInfo(info)
        onProgress(Progress("extract", 100, "${info.title} (${info.durationSec}s)"))

        val audioUrl = info.audioUrl ?: info.videoUrl
        if (audioUrl == null) { onProgress(Progress("error", 0, "오디오 스트림 없음")); return@withContext null }
        val ext = guessExt(info.audioMimeType ?: info.videoMimeType)

        onProgress(Progress("download", 0, "다운로드 시작..."))
        val audioFile = downloadMedia(context, audioUrl, ext, "url_input") { p ->
            onProgress(Progress("download", (p * 100).toInt(), "다운로드 ${(p * 100).toInt()}%"))
        }
        if (audioFile == null) { onProgress(Progress("error", 0, "다운로드 실패")); return@withContext null }
        onProgress(Progress("download", 100, "다운로드 완료"))

        onProgress(Progress("decode", 0, "오디오 디코딩 중..."))
        val wavFile = AudioPaths.tempWav(context, "test")
        if (wavFile.exists()) wavFile.delete()
        val decodeOk = try { AudioDecoder.decodeToWav(audioFile, wavFile) }
        catch (e: Exception) { LogBus.log(TAG, "디코딩 예외: ${e.message}"); false }
        if (!decodeOk || !wavFile.exists()) { onProgress(Progress("error", 0, "디코딩 실패")); return@withContext null }
        onProgress(Progress("decode", 100, "디코딩 완료"))

        val result = runSttAndTranslate(context, wavFile, model, sourceLang, targetLang, onProgress, onSegment, url, onLanguageDetected)
        if (result != null) SubtitleCache.writeMeta(context, url, targetLang, info)
        result
    }

    // ================== STT + 번역 ==================
    private suspend fun runSttAndTranslate(
        context: Context,
        wavFile: File,
        model: WhisperModel,
        sourceLang: String,
        targetLang: String,
        onProgress: (Progress) -> Unit,
        onSegment: (Segment) -> Unit,
        cacheSourceKey: String?,
        onLanguageDetected: (String) -> Unit
    ): File? {

        val rawTexts = mutableListOf<Triple<Long, Long, String>>()
        var detectedLang: String? = null

        // ---------- STT ----------
        if (model.isCloud) {
            onProgress(Progress("stt", 0, "Groq 처리 중...", "groq"))
            val r = try {
                GroqStt.transcribe(wavFile, sourceLang) { p ->
                    onProgress(Progress("stt", p, "Groq $p%", "groq"))
                }
            } catch (e: Exception) {
                LogBus.log(TAG, "Groq 예외: ${e.message}")
                null
            }
            if (r == null) { onProgress(Progress("error", 0, "Groq 실패")); return null }
            // Grain 감지 언어를 신뢰하지 않음 (버그 있음)
            // 사용자가 명시한 sourceLang 을 그대로 사용
            if (sourceLang != "auto") {
                detectedLang = sourceLang
                LogBus.log(TAG, "Groq 감지=${r.language}, 사용자 지정=$sourceLang → $sourceLang 사용")
            } else {
                detectedLang = r.language
                detectedLang?.let { onLanguageDetected(it) }
            }
            r.segments.forEach { s -> rawTexts.add(Triple(s.startMs, s.endMs, s.text)) }
        } else {
            if (!WhisperModelDownloader.isInstalled(context, model)) {
                onProgress(Progress("error", 0, "모델 미설치")); return null
            }
            val cachedModel = WhisperModelStorage.copyToCache(context, model)
            if (cachedModel == null) { onProgress(Progress("error", 0, "모델 캐시 복사 실패")); return null }
            onProgress(Progress("stt", 0, "음성 인식 중...", "local"))
            val threads = Runtime.getRuntime().availableProcessors().coerceAtMost(8)
            val queue = java.util.concurrent.LinkedBlockingQueue<Triple<Long, Long, String>>()

            val sttOk = try {
                WhisperBridge.transcribe(
                    modelPath = cachedModel.absolutePath,
                    wavPath = wavFile.absolutePath,
                    language = sourceLang,
                    threads = threads,
                    callback = object : WhisperBridge.SegmentCallback {
                        override fun onSegment(startMs: Long, endMs: Long, text: String) {
                            val t = text.trim()
                            if (t.isNotEmpty()) queue.put(Triple(startMs, endMs, t))
                        }
                        override fun onProgress(percent: Int) {
                            if (percent % 5 == 0 || percent >= 99) onProgress(Progress("stt", percent, "인식 $percent%", "local"))
                        }
                        override fun onComplete() {}
                        override fun onLog(msg: String) { LogBus.log("JNI", msg) }
                        override fun onLanguage(langCode: String) {
                            detectedLang = langCode
                            onLanguageDetected(langCode)
                        }
                    }
                )
            } catch (e: Exception) { LogBus.log(TAG, "STT 예외: ${e.message}"); false }

            if (!sttOk) { onProgress(Progress("error", 0, "STT 실패")); return null }
            while (true) {
                val s = queue.poll() ?: break
                rawTexts.add(s)
            }
        }

        LogBus.log(TAG, "STT 완료: ${rawTexts.size} 세그먼트")

        // 감지 언어가 신뢰 불가면 사용자 선택 우선
        val userLang = if (sourceLang != "auto") SubtitleTextUtils.normalizeLang(sourceLang) else "auto"
        val groqLang = detectedLang?.let { SubtitleTextUtils.normalizeLang(it) } ?: "auto"
        val actualSource = SubtitleTextUtils.resolveSourceLang(sourceLang, detectedLang)

        LogBus.log(TAG, "언어 결정: user=$userLang, detected=$groqLang, final=$actualSource")

        val collected = mutableListOf<Segment>()

        // ---------- 번역 ----------
        if (targetLang == actualSource) {
            rawTexts.forEach { (s, e, t) -> collected.add(Segment(s, e, t, t)) }
        } else if (rawTexts.isNotEmpty()) {
            val useTexTra = TexTraTranslator.isConfigured()
            LogBus.log(TAG, if (useTexTra) "★★★ TexTra 병렬 번역 모드 (동시 2개) ★★★" else "★★★ Google 번역 모드 ★★★")
            LogBus.log(TAG, "   총 ${rawTexts.size}개, src=$actualSource → tgt=$targetLang")
            onProgress(Progress("translate", 0, if (useTexTra) "TexTra 병렬 번역 시작..." else "Google 번역 시작...", if (useTexTra) "textra" else "google"))

            val total = rawTexts.size
            val results = arrayOfNulls<String>(total)
            val doneCount = AtomicInteger(0)
            val successCount = AtomicInteger(0)
            val startTime = System.currentTimeMillis()
            val semaphore = Semaphore(if (useTexTra) 2 else 3)

            coroutineScope {
                rawTexts.forEachIndexed { i, triple ->
                    launch(Dispatchers.IO) {
                        semaphore.withPermit {
                            val tr = if (useTexTra) {
                                try {
                                    Translator.translate(triple.third, targetLang, actualSource)
                                } catch (ex: Exception) {
                                    LogBus.log(TAG, "번역 [$i] 예외: ${ex.message}")
                                    ""
                                }
                            } else {
                                Translator.googleTranslate(triple.third, targetLang, actualSource)
                            }
                            results[i] = tr
                            if (tr.isNotBlank()) successCount.incrementAndGet()

                            val done = doneCount.incrementAndGet()
                            val elapsed = System.currentTimeMillis() - startTime
                            val eta = if (done > 0) (elapsed * (total - done) / done) / 1000 else 0
                            val engineLabel = if (useTexTra) "TexTra" else "Google"
                            onProgress(
                                Progress(
                                    "translate",
                                    done * 100 / total,
                                    "$engineLabel $done/$total (성공 ${successCount.get()}, 남은 ${eta}초)",
                                    if (useTexTra) "textra" else "google"
                                )
                            )
                            if (done % 5 == 0 || done == total) {
                                LogBus.log(TAG, "  [$done/$total] ${triple.third.take(20)} → ${tr.take(20)}")
                            }
                        }
                    }
                }
            }

            // 결과 순서대로 수집
            rawTexts.forEachIndexed { i, (s, e, t) ->
                collected.add(Segment(s, e, t, results[i] ?: ""))
            }
            val elapsedTotal = (System.currentTimeMillis() - startTime) / 1000.0
            LogBus.log(TAG, "★★★ 번역 완료: ${successCount.get()}/$total 성공 (%.1f초) ★★★".format(elapsedTotal))
        }

        // ---------- 병합 ----------
        val merged = mergeSegments(collected).sortedBy { it.startMs }
        LogBus.log(TAG, "병합 후: ${merged.size} 세그먼트")

        merged.forEach { onSegment(it) }

        val srtFile = File(AudioPaths.subtitleDir(context), "test_${targetLang}.srt")
        writeSrt(srtFile, merged)
        LogBus.log(TAG, "SRT: ${srtFile.absolutePath}")

        if (cacheSourceKey != null) {
            SubtitleCache.write(context, cacheSourceKey, targetLang, srtFile.readText())
        }

        val finalEngine = if (TexTraTranslator.isConfigured()) "textra" else "google"
        onProgress(Progress("done", 100, "완료: ${merged.size} 세그먼트 ($finalEngine)", finalEngine))
        return srtFile
    }

    // ================== 병합 ==================
    private fun mergeSegments(segments: List<Segment>): List<Segment> {
        // 병합 비활성화 (no-op): Word-based 재구성으로 이미 최적화됨
        return segments
    }

    // ================== 유틸 ==================
    /** HLS(.m3u8) 는 세그먼트를 합쳐 받고, 그 외 직접 URL/일반 오디오는 일반 다운로드. */
    private suspend fun downloadMedia(
        context: Context,
        url: String,
        ext: String,
        tag: String,
        onProgress: (Float) -> Unit
    ): File? {
        return if (MediaUrlUtils.isHlsUrl(url)) {
            HlsDownloader.download(context, url, tag, onProgress)
        } else {
            StreamDownloader.download(context, url, tag, ext, onProgress)
        }
    }

    private fun guessExt(mime: String?): String = when {
        mime == null -> "m4a"
        mime.contains("mp4") || mime.contains("m4a") || mime.contains("aac") -> "m4a"
        mime.contains("webm") -> "webm"
        mime.contains("ogg") -> "ogg"
        mime.contains("mpeg") -> "mp3"
        else -> "m4a"
    }

    private fun copyToCache(context: Context, uri: Uri): File? = try {
        val name = queryFileName(context, uri) ?: "input_${System.currentTimeMillis()}"
        val ext = name.substringAfterLast('.', "bin")
        val dest = AudioPaths.tempAudioInput(context, "input", ext)
        if (dest.exists()) dest.delete()

        // ★ 스트리밍 복사 (메모리 절약, 대용량 파일 지원)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output ->
                val buf = ByteArray(256 * 1024)  // 256KB
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    total += n
                    if (total % (10L * 1024 * 1024) < buf.size) {
                        LogBus.log(TAG, "복사 중: ${total / 1024 / 1024}MB")
                    }
                }
            }
        }
        LogBus.log(TAG, "복사 완료: ${dest.length() / 1024 / 1024}MB")
        dest
    } catch (e: Exception) {
        LogBus.log(TAG, "복사 실패: ${e.message}")
        null
    }

    private fun queryFileName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    } catch (e: Exception) { null }

    private fun writeSrt(file: File, segments: List<Segment>) {
        file.parentFile?.mkdirs()
        val sb = StringBuilder()
        segments.forEachIndexed { i, seg ->
            sb.append(i + 1).append('\n')
            sb.append(SrtUtils.formatTime(seg.startMs)).append(" --> ").append(SrtUtils.formatTime(seg.endMs)).append('\n')
            sb.append(if (seg.translated.isNotBlank()) seg.translated else seg.original).append('\n').append('\n')
        }
        file.writeText(sb.toString())
    }

    // ================== URL 스트리밍 (첫 청크 즉시 재생) ==================
    suspend fun runFromUrlStreaming(
        context: Context,
        url: String,
        model: WhisperModel,
        sourceLang: String = "auto",
        targetLang: String = "ko",
        onProgress: (Progress) -> Unit,
        onSegmentReady: (Segment) -> Unit,     // 실시간 자막 추가
        onPlayableReady: () -> Unit,            // 재생 시작 트리거
        onStreamInfo: (StreamResult) -> Unit = {},
        onLanguageDetected: (String) -> Unit = {}
    ): File? = withContext(Dispatchers.IO) {
        LogBus.log(TAG, "=== URL STREAMING START (model=${model.id})")

        // 캐시 히트 → 즉시 재생
        if (SubtitleCache.exists(context, url, targetLang)) {
            LogBus.log(TAG, "캐시 히트! 즉시 로드")
            onProgress(Progress("cache", 100, "캐시된 자막 로드", "cache"))
            val srt = SubtitleCache.read(context, url, targetLang)
            if (srt != null) {
                // 저장된 스트림 정보가 있으면 재생 URL 을 복원한다.
                SubtitleCache.readMeta(context, url, targetLang)?.let { onStreamInfo(it) }
                SubtitleCache.parseSrt(srt).forEach { onSegmentReady(it) }
                onPlayableReady()
                return@withContext SubtitleCache.srtFile(context, url, targetLang)
            }
        }

        // 스트림 추출
        onProgress(Progress("extract", 0, "영상 정보 추출 중..."))
        // 직접 미디어 URL(.m3u8/.mp4 등) 이면 NewPipe 추출 없이 그대로 사용한다.
        val info = if (MediaUrlUtils.isMediaStreamUrl(url)) {
            MediaUrlUtils.directStreamResult(url)
        } else {
            StreamExtractor.extract(url).getOrNull()
        }
        if (info == null) {
            onProgress(Progress("error", 0, "스트림 추출 실패"))
            return@withContext null
        }
        onStreamInfo(info)
        onProgress(Progress("extract", 100, "${info.title} (${info.durationSec}s)"))

        val audioUrl = info.audioUrl ?: info.videoUrl
        if (audioUrl == null) {
            onProgress(Progress("error", 0, "오디오 스트림 없음"))
            return@withContext null
        }
        val ext = guessExt(info.audioMimeType ?: info.videoMimeType)

        // 다운로드
        onProgress(Progress("download", 0, "다운로드 시작..."))
        val audioFile = downloadMedia(context, audioUrl, ext, "url_input") { p ->
            onProgress(Progress("download", (p * 100).toInt(), "다운로드 ${(p * 100).toInt()}%"))
        }
        if (audioFile == null) {
            onProgress(Progress("error", 0, "다운로드 실패"))
            return@withContext null
        }
        onProgress(Progress("download", 100, "다운로드 완료"))

        // 디코딩
        onProgress(Progress("decode", 0, "오디오 디코딩 중..."))
        val wavFile = AudioPaths.tempWav(context, "test_stream")
        if (wavFile.exists()) wavFile.delete()
        val decodeOk = try { AudioDecoder.decodeToWav(audioFile, wavFile) }
        catch (e: Exception) { LogBus.log(TAG, "디코딩 예외: ${e.message}"); false }
        if (!decodeOk || !wavFile.exists()) {
            onProgress(Progress("error", 0, "디코딩 실패"))
            return@withContext null
        }
        onProgress(Progress("decode", 100, "디코딩 완료"))

        // ===== 로컬 Whisper 모델: 스트리밍 대신 전체 처리 (기존에는 조용히 실패했다) =====
        if (!model.isCloud) {
            LogBus.log(TAG, "로컬 모델 → 전체 처리 후 자막 재생")
            if (info.videoUrl != null) onPlayableReady()
            val srt = runWhisperAndSrt_Internal(
                context, wavFile, model, sourceLang, targetLang,
                onProgress, onSegmentReady, url, onLanguageDetected
            )
            if (srt != null) SubtitleCache.writeMeta(context, url, targetLang, info)
            return@withContext srt
        }

        val collected = mutableListOf<Segment>()
        val allSegmentsLock = Object()
        val detectedLangRef = AtomicReference<String?>(null)
        val playableTriggered = AtomicReference(false)

        val langHandler: (String) -> Unit = { lang ->
            detectedLangRef.compareAndSet(null, lang)
            onLanguageDetected(lang)
        }

        GroqStt.transcribe(
            wavFile = wavFile,
            language = sourceLang,
            firstChunkMaxBytes = FIRST_CHUNK_MAX_BYTES,   // 첫 청크 ≈ 12초 (첫 자막 빠름)
            chunkMaxBytes = STREAM_CHUNK_MAX_BYTES,       // 이후 청크 ≈ 65초
            onLanguageDetected = langHandler,
            onChunkComplete = { segments, chunkIdx, total ->
                LogBus.log(TAG, "▶ 청크 ${chunkIdx + 1}/$total 세그먼트 ${segments.size}개 도착")
                val actualSource = SubtitleTextUtils.resolveSourceLang(sourceLang, detectedLangRef.get())

                // 각 세그먼트 번역 + 콜백
                segments.forEach { seg ->
                    val tr = Translator.translate(seg.text, targetLang, actualSource)
                    val finalSeg = Segment(seg.startMs, seg.endMs, seg.text, tr)
                    synchronized(allSegmentsLock) { collected.add(finalSeg) }
                    onSegmentReady(finalSeg)
                }

                // 첫 청크 완료 → 재생 시작
                if (playableTriggered.compareAndSet(false, true) && chunkIdx == 0) {
                    LogBus.log(TAG, "★★★ 첫 청크 준비 완료 → 재생 시작 ★★★")
                    onPlayableReady()
                }
            },
            onProgress = { p ->
                onProgress(Progress("stt", p, "Groq $p%", "groq"))
            }
        )

        // 최종 SRT 저장
        val finalSegments = synchronized(allSegmentsLock) { collected.toList() }.sortedBy { it.startMs }
        val srtFile = File(AudioPaths.subtitleDir(context), "test_${targetLang}.srt")
        writeSrt(srtFile, finalSegments)
        LogBus.log(TAG, "SRT 저장: ${srtFile.absolutePath} (${finalSegments.size}개)")

        SubtitleCache.write(context, url, targetLang, srtFile.readText())
        SubtitleCache.writeMeta(context, url, targetLang, info)

        if (playableTriggered.compareAndSet(false, true)) {
            onPlayableReady()  // 실패한 경우라도 재생은 시작
        }

        onProgress(Progress("done", 100, "완료: ${finalSegments.size} 세그먼트"))
        return@withContext srtFile
    }


    // ================== 로컬 파일 스트리밍 ==================
    /**
     * 로컬 파일 첫 청크 STT → 즉시 재생 → 나머지 백그라운드.
     * @param onPlayableReady 로컬 파일 경로 전달 (재생용)
     */
    suspend fun runLocalStreaming(
        context: Context,
        sourceUri: Uri,
        model: WhisperModel,
        sourceLang: String = "auto",
        targetLang: String = "ko",
        onProgress: (Progress) -> Unit,
        onSegmentReady: (Segment) -> Unit,
        onPlayableReady: (localFilePath: String) -> Unit,
        onLanguageDetected: (String) -> Unit = {}
    ): File? = withContext(Dispatchers.IO) {
        LogBus.log(TAG, "=== 로컬 STREAMING START (model=${model.id})")

        // 1. 파일 복사 (재생용 원본 유지)
        onProgress(Progress("copy", 0, "파일 준비 중..."))
        val inputFile = copyToCache(context, sourceUri)
        if (inputFile == null) {
            onProgress(Progress("error", 0, "파일 복사 실패"))
            return@withContext null
        }
        onProgress(Progress("copy", 100, "복사 완료 (${inputFile.length() / 1024}KB)"))

        // 2. WAV 디코딩 (STT용)
        onProgress(Progress("decode", 0, "오디오 디코딩 중..."))
        val wavFile = AudioPaths.tempWav(context, "local_stream")
        if (wavFile.exists()) wavFile.delete()
        val decodeOk = try { AudioDecoder.decodeToWav(inputFile, wavFile) }
        catch (e: Exception) { LogBus.log(TAG, "디코딩 예외: ${e.message}"); false }
        if (!decodeOk || !wavFile.exists()) {
            onProgress(Progress("error", 0, "디코딩 실패"))
            return@withContext null
        }
        onProgress(Progress("decode", 100, "디코딩 완료 (${wavFile.length() / 1024}KB)"))

        // 3. 모델 분기
        if (!model.isCloud) {
            // 로컬 Whisper → 전체 처리 후 재생
            LogBus.log(TAG, "로컬 Whisper 모델 → 전체 처리")
            onPlayableReady(inputFile.absolutePath)
            return@withContext runWhisperAndSrt_Internal(
                context, wavFile, model, sourceLang, targetLang,
                onProgress, onSegmentReady, null, onLanguageDetected
            )
        }

        // 4. Groq 스트리밍
        val collected = mutableListOf<Segment>()
        val lock = Object()
        val detectedLangRef = AtomicReference<String?>(null)
        val playableTriggered = AtomicReference(false)

        val langHandler: (String) -> Unit = { lang ->
            detectedLangRef.compareAndSet(null, lang)
            onLanguageDetected(lang)
        }

        GroqStt.transcribe(
            wavFile = wavFile,
            language = sourceLang,
            firstChunkMaxBytes = FIRST_CHUNK_MAX_BYTES,
            chunkMaxBytes = STREAM_CHUNK_MAX_BYTES,
            onLanguageDetected = langHandler,
            onChunkComplete = { segments, chunkIdx, total ->
                LogBus.log(TAG, "▶ 로컬 청크 ${chunkIdx + 1}/$total (${segments.size}개)")

                val actualSource = SubtitleTextUtils.resolveSourceLang(sourceLang, detectedLangRef.get())

                segments.forEach { seg ->
                    val tr = Translator.translate(seg.text, targetLang, actualSource)
                    val finalSeg = Segment(seg.startMs, seg.endMs, seg.text, tr)
                    synchronized(lock) { collected.add(finalSeg) }
                    onSegmentReady(finalSeg)
                }

                if (playableTriggered.compareAndSet(false, true) && chunkIdx == 0) {
                    LogBus.log(TAG, "★★★ 첫 청크 준비 → 로컬 재생 시작 ★★★")
                    onPlayableReady(inputFile.absolutePath)
                }
            },
            onProgress = { p ->
                onProgress(Progress("stt", p, "Groq $p%", "groq"))
            }
        )

        val finalSegments = synchronized(lock) { collected.toList() }.sortedBy { it.startMs }
        val srtFile = File(AudioPaths.subtitleDir(context), "local_${targetLang}.srt")
        writeSrt(srtFile, finalSegments)
        LogBus.log(TAG, "SRT: ${srtFile.absolutePath} (${finalSegments.size}개)")

        if (playableTriggered.compareAndSet(false, true)) {
            onPlayableReady(inputFile.absolutePath)
        }

        onProgress(Progress("done", 100, "완료: ${finalSegments.size} 세그먼트", "textra"))
        return@withContext srtFile
    }

    // 로컬 Whisper 전용 전체 처리 (스트리밍 함수에서 호출)
    private suspend fun runWhisperAndSrt_Internal(
        context: Context,
        wavFile: File,
        model: WhisperModel,
        sourceLang: String,
        targetLang: String,
        onProgress: (Progress) -> Unit,
        onSegment: (Segment) -> Unit,
        cacheSourceKey: String?,
        onLanguageDetected: (String) -> Unit
    ): File? {
        if (!WhisperModelDownloader.isInstalled(context, model)) {
            onProgress(Progress("error", 0, "모델 미설치"))
            return null
        }
        val cachedModel = WhisperModelStorage.copyToCache(context, model)
        if (cachedModel == null) {
            onProgress(Progress("error", 0, "모델 캐시 복사 실패"))
            return null
        }

        val rawTexts = mutableListOf<Triple<Long, Long, String>>()
        var detectedLang: String? = null
        val queue = java.util.concurrent.LinkedBlockingQueue<Triple<Long, Long, String>>()

        onProgress(Progress("stt", 0, "음성 인식 중...", "local"))
        val threads = Runtime.getRuntime().availableProcessors().coerceAtMost(8)

        val sttOk = try {
            WhisperBridge.transcribe(
                modelPath = cachedModel.absolutePath,
                wavPath = wavFile.absolutePath,
                language = sourceLang,
                threads = threads,
                callback = object : WhisperBridge.SegmentCallback {
                    override fun onSegment(startMs: Long, endMs: Long, text: String) {
                        val t = text.trim()
                        if (t.isNotEmpty()) queue.put(Triple(startMs, endMs, t))
                    }
                    override fun onProgress(percent: Int) {
                        if (percent % 5 == 0 || percent >= 99)
                            onProgress(Progress("stt", percent, "인식 $percent%", "local"))
                    }
                    override fun onComplete() {}
                    override fun onLog(msg: String) { LogBus.log("JNI", msg) }
                    override fun onLanguage(langCode: String) {
                        detectedLang = langCode
                        onLanguageDetected(langCode)
                    }
                }
            )
        } catch (e: Exception) {
            LogBus.log(TAG, "STT 예외: ${e.message}")
            false
        }

        if (!sttOk) { onProgress(Progress("error", 0, "STT 실패")); return null }
        while (true) {
            val s = queue.poll() ?: break
            rawTexts.add(s)
        }

        // 번역
        val actualSource = SubtitleTextUtils.resolveSourceLang(sourceLang, detectedLang)

        val collected = mutableListOf<Segment>()
        val total = rawTexts.size
        rawTexts.forEachIndexed { i, (s, e, t) ->
            val tr = if (targetLang == actualSource) t else try {
                Translator.translate(t, targetLang, actualSource)
            } catch (ex: Exception) { "" }
            val seg = Segment(s, e, t, tr)
            collected.add(seg)
            onSegment(seg)
            onProgress(Progress("translate", (i + 1) * 100 / total.coerceAtLeast(1), "번역 ${i + 1}/${total}", if (TexTraTranslator.isConfigured()) "textra" else "google"))
        }

        val srtFile = File(AudioPaths.subtitleDir(context), "local_${targetLang}.srt")
        writeSrt(srtFile, collected.sortedBy { it.startMs })
        if (cacheSourceKey != null) {
            SubtitleCache.write(context, cacheSourceKey, targetLang, srtFile.readText())
        }
        onProgress(Progress("done", 100, "완료: ${collected.size} 세그먼트"))
        return srtFile
    }
}
