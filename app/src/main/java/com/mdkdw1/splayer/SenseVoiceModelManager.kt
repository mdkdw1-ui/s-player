package com.mdkdw1.splayer

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * v0.9.5: SenseVoice(오프라인 STT) + Silero VAD 모델의 앱 내 다운로드·재개·압축 해제·검증·삭제 관리자.
 *
 * 저장 위치(모두 앱 전용 `filesDir/sensevoice/`, APK assets 에는 모델을 넣지 않는다):
 * - `model.int8.onnx` (239MB) · `tokens.txt` (316KB) — SenseVoice int8 아카이브에서 추출
 * - `silero_vad.onnx` (644KB) — Silero VAD
 * - download 폴더의 `.part` 파일 — 중단·취소 시 남겨 다음 다운로드에서 HTTP Range 로 이어받기
 *
 * 다운로드한 아카이브는 SHA-256 까지 검증(실패 시 손상 파일 삭제)한 뒤 스트리밍 압축 해제하며,
 * 추출 파일은 정확한 크기 검증 후 `.tmp` → 최종 파일로 교체한다.
 */
object SenseVoiceModelManager {

    private const val TAG = "SenseVoiceModel"

    private val client: OkHttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** 다운로드/검증/삭제 직렬화(동시 실행으로 부분 파일이 깨지지 않게). */
    private val mutex = Mutex()

    data class ModelState(
        val modelBytes: Long = 0L,
        val tokensBytes: Long = 0L,
        val vadBytes: Long = 0L,
        val partialArchiveBytes: Long = 0L,
        val partialVadBytes: Long = 0L
    ) {
        val modelReady: Boolean get() = SenseVoiceModelSpec.isModelReady(modelBytes, tokensBytes)
        val vadReady: Boolean get() = SenseVoiceModelSpec.isVadFileValid(vadBytes)
        val installed: Boolean get() = SenseVoiceModelSpec.isInstalled(modelBytes, tokensBytes, vadBytes)
        val totalInstalledBytes: Long get() = modelBytes + tokensBytes + vadBytes
        val partialBytes: Long get() = partialArchiveBytes + partialVadBytes
    }

    enum class Stage { VAD, MODEL, VERIFYING, EXTRACTING, DONE }

    data class Progress(
        val stage: Stage,
        val downloadedBytes: Long,
        val totalBytes: Long = SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES,
        val fraction: Float,
        val message: String
    )

    /** v0.9.10: [retryable] 은 네트워크/일시 오류 등 WorkManager 재시도가 의미 있는 실패인지 표시. */
    data class DownloadResult(
        val success: Boolean,
        val cancelled: Boolean = false,
        val error: String? = null,
        val retryable: Boolean = false
    )

    data class VerifyResult(val valid: Boolean, val issues: List<String>, val checkedBytes: Long = 0L)

    // ===== 경로 =====
    fun baseDir(context: Context): File = File(context.filesDir, "sensevoice")
    fun downloadDir(context: Context): File = File(baseDir(context), "download")
    fun modelFile(context: Context): File = File(baseDir(context), SenseVoiceModelSpec.FILE_MODEL)
    fun tokensFile(context: Context): File = File(baseDir(context), SenseVoiceModelSpec.FILE_TOKENS)
    fun vadFile(context: Context): File = File(baseDir(context), SenseVoiceModelSpec.FILE_VAD)
    fun partialArchiveFile(context: Context): File = File(downloadDir(context), SenseVoiceModelSpec.ARCHIVE_PART_NAME)
    fun partialVadFile(context: Context): File = File(downloadDir(context), SenseVoiceModelSpec.VAD_PART_NAME)

    fun state(context: Context): ModelState = ModelState(
        modelBytes = modelFile(context).safeLength(),
        tokensBytes = tokensFile(context).safeLength(),
        vadBytes = vadFile(context).safeLength(),
        partialArchiveBytes = partialArchiveFile(context).safeLength(),
        partialVadBytes = partialVadFile(context).safeLength()
    )

    // ===== 다운로드 =====
    suspend fun download(
        context: Context,
        onProgress: (Progress) -> Unit = {}
    ): DownloadResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            downloadLocked(context, onProgress)
        }
    }

    private sealed class FileOutcome {
        object Complete : FileOutcome()
        object Cancelled : FileOutcome()
        data class Failed(
            val message: String,
            val restart: Boolean = false,
            val retryable: Boolean = true
        ) : FileOutcome()
    }

    private suspend fun downloadLocked(
        context: Context,
        onProgress: (Progress) -> Unit
    ): DownloadResult {
        val coroutine = currentCoroutineContext()
        val shouldCancel = { !coroutine.isActive }
        val base = baseDir(context)
        val dl = downloadDir(context)
        if (!base.exists() && !base.mkdirs()) return DownloadResult(false, error = "모델 폴더를 만들 수 없습니다")
        if (!dl.exists() && !dl.mkdirs()) return DownloadResult(false, error = "다운로드 폴더를 만들 수 없습니다")

        // 이미 설치+무결성 확인된 상태면 즉시 완료
        if (state(context).installed && finalFilesHashValid(context, onProgress = { _, _ -> }, shouldCancel = shouldCancel)) {
            onProgress(Progress(Stage.DONE, SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES, fraction = 1f, message = "이미 설치됨"))
            return DownloadResult(true)
        }

        // 여유 공간 확인(이미 받아 둔 부분 파일 용량은 제외)
        val partialNow = state(context).partialBytes
        val requiredExtra = (SenseVoiceModelSpec.MIN_FREE_SPACE_BYTES - partialNow).coerceAtLeast(120L * 1024L * 1024L)
        val usable = try {
            base.usableSpace
        } catch (_: Throwable) {
            Long.MAX_VALUE
        }
        if (usable in 0 until requiredExtra) {
            return DownloadResult(
                false,
                error = "저장 공간 부족 (약 ${SenseVoiceModelSpec.formatMb(requiredExtra)} 필요, 여유 ${SenseVoiceModelSpec.formatMb(usable)})"
            )
        }

        // 1) Silero VAD (644KB)
        val vadFinal = vadFile(context)
        val vadOk = vadFinal.exists() &&
            vadFinal.length() == SenseVoiceModelSpec.VAD_BYTES &&
            Sha256.ofFile(vadFinal).equals(SenseVoiceModelSpec.VAD_SHA256, ignoreCase = true)
        if (!vadOk) {
            deleteQuietly(vadFinal)
            val vadPart = partialVadFile(context)
            onProgress(
                Progress(
                    Stage.VAD, 0L, fraction = SenseVoiceModelSpec.combinedProgress(0L, 0L),
                    message = "Silero VAD 다운로드 준비 중..."
                )
            )
            val outcome = downloadFileResumable(
                url = SenseVoiceModelSpec.SILERO_VAD_URL,
                partFile = vadPart,
                expectedTotal = SenseVoiceModelSpec.VAD_BYTES,
                expectedSha256 = SenseVoiceModelSpec.VAD_SHA256,
                onBytes = { b ->
                    onProgress(
                        Progress(
                            Stage.VAD,
                            downloadedBytes = b,
                            fraction = SenseVoiceModelSpec.combinedProgress(b, 0L),
                            message = "Silero VAD 다운로드 ${SenseVoiceModelSpec.formatMb(b)} / ${SenseVoiceModelSpec.formatMb(SenseVoiceModelSpec.VAD_BYTES)}"
                        )
                    )
                },
                onVerify = { _, _ ->
                    onProgress(
                        Progress(
                            Stage.VERIFYING, SenseVoiceModelSpec.VAD_BYTES,
                            fraction = SenseVoiceModelSpec.combinedProgress(SenseVoiceModelSpec.VAD_BYTES, 0L),
                            message = "Silero VAD 무결성 검증 중..."
                        )
                    )
                },
                shouldCancel = shouldCancel
            )
            when (outcome) {
                is FileOutcome.Cancelled -> return DownloadResult(false, cancelled = true)
                is FileOutcome.Failed -> return DownloadResult(
                    false,
                    error = "Silero VAD: ${outcome.message}",
                    retryable = outcome.retryable
                )
                is FileOutcome.Complete -> {
                    if (!moveReplacing(vadPart, vadFinal)) {
                        return DownloadResult(false, error = "Silero VAD 저장 실패")
                    }
                }
            }
        }
        if (shouldCancel()) return DownloadResult(false, cancelled = true)

        // 2) 이전에 모델만 추출을 마친 상태면 아카이브 재다운로드 생략
        val modelFinal = modelFile(context)
        val tokensFinal = tokensFile(context)
        if (modelFinal.exists() && tokensFinal.exists() && finalModelTokensHashValid(context, { _, _ -> }, shouldCancel)) {
            deleteQuietly(partialArchiveFile(context))
            onProgress(Progress(Stage.DONE, SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES, fraction = 1f, message = "이미 설치됨"))
            return DownloadResult(true)
        }
        deleteQuietly(modelFinal)
        deleteQuietly(tokensFinal)

        // 3) SenseVoice int8 아카이브 (163MB, 이어받기 지원)
        val archivePart = partialArchiveFile(context)
        onProgress(
            Progress(
                Stage.MODEL,
                downloadedBytes = archivePart.safeLength(),
                fraction = SenseVoiceModelSpec.combinedProgress(SenseVoiceModelSpec.VAD_BYTES, archivePart.safeLength()),
                message = if (archivePart.safeLength() > 0) "SenseVoice 모델 이어받기 준비 중..." else "SenseVoice 모델 다운로드 준비 중..."
            )
        )
        val archiveOutcome = downloadFileResumable(
            url = SenseVoiceModelSpec.ARCHIVE_URL,
            partFile = archivePart,
            expectedTotal = SenseVoiceModelSpec.ARCHIVE_BYTES,
            expectedSha256 = SenseVoiceModelSpec.ARCHIVE_SHA256,
            onBytes = { b ->
                onProgress(
                    Progress(
                        Stage.MODEL,
                        downloadedBytes = SenseVoiceModelSpec.VAD_BYTES + b,
                        fraction = SenseVoiceModelSpec.combinedProgress(SenseVoiceModelSpec.VAD_BYTES, b),
                        message = "SenseVoice 모델 다운로드 ${SenseVoiceModelSpec.formatMb(b)} / ${SenseVoiceModelSpec.formatMb(SenseVoiceModelSpec.ARCHIVE_BYTES)} (${(b * 100 / SenseVoiceModelSpec.ARCHIVE_BYTES)}%)"
                    )
                )
            },
            onVerify = { read, total ->
                onProgress(
                    Progress(
                        Stage.VERIFYING,
                        downloadedBytes = SenseVoiceModelSpec.VAD_BYTES + SenseVoiceModelSpec.ARCHIVE_BYTES,
                        fraction = SenseVoiceModelSpec.combinedProgress(SenseVoiceModelSpec.VAD_BYTES, SenseVoiceModelSpec.ARCHIVE_BYTES),
                        message = "다운로드 파일 무결성 검증 중... ${SenseVoiceModelSpec.formatMb(read)} / ${SenseVoiceModelSpec.formatMb(total)}"
                    )
                )
            },
            shouldCancel = shouldCancel
        )
        when (archiveOutcome) {
            is FileOutcome.Cancelled -> return DownloadResult(false, cancelled = true)
            is FileOutcome.Failed -> return DownloadResult(
                false,
                error = "SenseVoice 모델: ${archiveOutcome.message}",
                retryable = archiveOutcome.retryable
            )
            is FileOutcome.Complete -> Unit
        }

        // 4) 스트리밍 압축 해제 (tar.bz2 → model.int8.onnx + tokens.txt)
        onProgress(
            Progress(
                Stage.EXTRACTING, SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES, fraction = 1f,
                message = "압축 해제 준비 중..."
            )
        )
        val extract = SenseVoiceArchive.extract(
            archiveFile = archivePart,
            targetDir = base,
            onEntry = { name ->
                onProgress(
                    Progress(
                        Stage.EXTRACTING, SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES, fraction = 1f,
                        message = "압축 해제 중: $name"
                    )
                )
            },
            shouldCancel = shouldCancel
        )
        if (extract.cancelled) return DownloadResult(false, cancelled = true)
        if (!extract.success) {
            return DownloadResult(false, error = extract.error ?: "압축 해제 실패")
        }
        // 성공: 163MB 임시 아카이브 삭제(공간 회수)
        deleteQuietly(archivePart)
        val st = state(context)
        if (!st.installed) {
            return DownloadResult(false, error = "설치 파일 검증 실패: ${SenseVoiceModelSpec.quickIssues(st.modelBytes, st.tokensBytes, st.vadBytes).joinToString(", ")}")
        }
        LogBus.log(
            TAG,
            "SenseVoice 모델 설치 완료: model=${SenseVoiceModelSpec.formatMb(st.modelBytes)}, tokens=${SenseVoiceModelSpec.formatMb(st.tokensBytes)}, vad=${SenseVoiceModelSpec.formatMb(st.vadBytes)}"
        )
        onProgress(Progress(Stage.DONE, SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES, fraction = 1f, message = "설치 완료"))
        return DownloadResult(true)
    }

    /**
     * 이어받기(HTTP Range) 지원 다운로드.
     * - 부분 파일이 있으면 `Range: bytes=N-` 로 요청한다.
     * - 서버가 206 + 동일 시작 위치로 응답하면 이어 쓰고, 200 으로 응답하면 처음부터 다시 쓴다.
     * - 완료 시 정확한 크기 + SHA-256 을 검증한다. 해시 불일치면 손상 파일을 삭제한다.
     */
    private suspend fun downloadFileResumable(
        url: String,
        partFile: File,
        expectedTotal: Long,
        expectedSha256: String,
        onBytes: (Long) -> Unit,
        onVerify: (Long, Long) -> Unit,
        shouldCancel: () -> Boolean
    ): FileOutcome {
        try {
            partFile.parentFile?.mkdirs()
        } catch (_: Throwable) {
        }
        val existing = partFile.safeLength()
        if (existing >= expectedTotal) {
            if (existing == expectedTotal && expectedSha256.isNotEmpty()) {
                onVerify(existing, existing)
                val sha = Sha256.ofFileWithProgress(partFile, shouldCancel = shouldCancel)
                if (sha != null && sha.equals(expectedSha256, ignoreCase = true)) {
                    onBytes(expectedTotal)
                    return FileOutcome.Complete
                }
            }
            deleteQuietly(partFile)
        }
        var canRestart = true
        while (true) {
            if (shouldCancel()) return FileOutcome.Cancelled
            val plan = SenseVoiceModelSpec.planResume(partFile.safeLength(), expectedTotal)
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "SPlayer/0.9.5")
                .header("Accept-Encoding", "identity")
                .apply { if (plan.requestRange) header("Range", "bytes=${plan.startOffset}-") }
                .build()
            val call = client.newCall(req)
            val job = currentCoroutineContext()[Job]
            val handle = job?.invokeOnCompletion { cause ->
                if (cause != null) {
                    try {
                        call.cancel()
                    } catch (_: Throwable) {
                    }
                }
            }
            val outcome: FileOutcome = try {
                call.execute().use { resp ->
                    val code = resp.code
                    when {
                        code == 416 -> {
                            // Range 시작 위치가 서버 파일 범위를 벗어남 → 부분 파일 삭제 후 한 번만 처음부터
                            deleteQuietly(partFile)
                            if (canRestart) FileOutcome.Failed("이어받기 위치 오류 · 처음부터 다시 시도", restart = true)
                            else FileOutcome.Failed("HTTP 416", retryable = false)
                        }
                        !resp.isSuccessful -> FileOutcome.Failed(
                            "HTTP $code",
                            retryable = SenseVoiceDownloadPolicy.isRetryableHttpCode(code)
                        )
                        else -> {
                            val append = SenseVoiceModelSpec.acceptsPartialResponse(
                                plan.startOffset, code, SenseVoiceModelSpec.parseContentRangeStart(resp.header("Content-Range"))
                            )
                            if (!append && code != 200) {
                                FileOutcome.Failed("예상치 못한 응답 HTTP $code")
                            } else {
                                val body = resp.body
                                if (body == null) {
                                    FileOutcome.Failed("빈 응답")
                                } else {
                                    var written = if (append) plan.startOffset else 0L
                                    if (!append) deleteQuietly(partFile)
                                    var cancelled = false
                                    var readError: String? = null
                                    var overflow = false
                                    try {
                                        FileOutputStream(partFile, append).use { out ->
                                            body.byteStream().use { input ->
                                                val buf = ByteArray(128 * 1024)
                                                while (true) {
                                                    if (shouldCancel()) {
                                                        cancelled = true
                                                        break
                                                    }
                                                    val n = try {
                                                        input.read(buf)
                                                    } catch (e: IOException) {
                                                        readError = e.message ?: e.javaClass.simpleName
                                                        -1
                                                    }
                                                    if (n < 0) break
                                                    if (n == 0) continue
                                                    out.write(buf, 0, n)
                                                    written += n
                                                    if (written > expectedTotal) {
                                                        overflow = true
                                                        break
                                                    }
                                                    onBytes(written)
                                                }
                                            }
                                            out.flush()
                                        }
                                    } catch (e: IOException) {
                                        readError = e.message ?: e.javaClass.simpleName
                                    }
                                    val lowSpace = readError?.contains("space", ignoreCase = true) == true
                                    when {
                                        cancelled -> FileOutcome.Cancelled
                                        overflow -> {
                                            deleteQuietly(partFile)
                                            FileOutcome.Failed(
                                                "파일 크기가 예상보다 큽니다 (${SenseVoiceModelSpec.formatMb(written)})",
                                                retryable = false
                                            )
                                        }
                                        lowSpace -> FileOutcome.Failed(
                                            "저장 공간 부족 — 불필요한 파일을 정리한 뒤 다시 시도하세요",
                                            retryable = false
                                        )
                                        readError != null -> FileOutcome.Failed("연결 끊김 (${SenseVoiceModelSpec.formatMb(partFile.safeLength())} / ${SenseVoiceModelSpec.formatMb(expectedTotal)}) — 다시 누르면 이어받기")
                                        written < expectedTotal -> FileOutcome.Failed("다운로드 중단 (${SenseVoiceModelSpec.formatMb(written)} / ${SenseVoiceModelSpec.formatMb(expectedTotal)}) — 다시 누르면 이어받기")
                                        else -> {
                                            if (shouldCancel()) FileOutcome.Cancelled
                                            else {
                                                onBytes(expectedTotal)
                                                onVerify(expectedTotal, expectedTotal)
                                                val sha = Sha256.ofFileWithProgress(
                                                    partFile,
                                                    onProgress = { read, total -> onVerify(read, total) },
                                                    shouldCancel = shouldCancel
                                                )
                                                when {
                                                    sha == null -> FileOutcome.Cancelled
                                                    !sha.equals(expectedSha256, ignoreCase = true) -> {
                                                        deleteQuietly(partFile)
                                                        FileOutcome.Failed(
                                                            "무결성(SHA-256) 검증 실패 — 손상된 다운로드 파일을 삭제했습니다. 다시 시도하세요",
                                                            retryable = false
                                                        )
                                                    }
                                                    else -> FileOutcome.Complete
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: IOException) {
                if (shouldCancel()) FileOutcome.Cancelled
                else FileOutcome.Failed("네트워크 오류: ${e.message ?: e.javaClass.simpleName} — 다시 누르면 이어받기")
            } catch (e: Throwable) {
                if (shouldCancel()) FileOutcome.Cancelled
                else FileOutcome.Failed("다운로드 오류: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                try {
                    handle?.dispose()
                } catch (_: Throwable) {
                }
            }
            if (outcome is FileOutcome.Failed && outcome.restart && canRestart) {
                canRestart = false
                continue
            }
            return outcome
        }
    }

    // ===== 무결성 검증 =====
    suspend fun verify(
        context: Context,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): VerifyResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val coroutine = currentCoroutineContext()
            val issues = ArrayList<String>()
            val totalBytes = SenseVoiceModelSpec.MODEL_BYTES +
                SenseVoiceModelSpec.TOKENS_BYTES + SenseVoiceModelSpec.VAD_BYTES
            var baseChecked = 0L
            val entries = listOf(
                Triple(modelFile(context), SenseVoiceModelSpec.FILE_MODEL, SenseVoiceModelSpec.MODEL_BYTES),
                Triple(tokensFile(context), SenseVoiceModelSpec.FILE_TOKENS, SenseVoiceModelSpec.TOKENS_BYTES),
                Triple(vadFile(context), SenseVoiceModelSpec.FILE_VAD, SenseVoiceModelSpec.VAD_BYTES)
            )
            for ((file, name, expectedSize) in entries) {
                if (!file.exists()) {
                    issues.add("$name 없음")
                    baseChecked += expectedSize
                    continue
                }
                val size = file.length()
                onProgress(
                    (baseChecked.toFloat() / totalBytes).coerceIn(0f, 1f),
                    "무결성 검증 중: $name"
                )
                if (size != expectedSize) {
                    issues.add("$name 크기 불일치 (${SenseVoiceModelSpec.formatMb(size)} / ${SenseVoiceModelSpec.formatMb(expectedSize)})")
                    baseChecked += expectedSize
                    continue
                }
                val start = baseChecked
                val sha = Sha256.ofFileWithProgress(
                    file,
                    onProgress = { read, _ ->
                        onProgress(
                            ((start + read).toFloat() / totalBytes).coerceIn(0f, 1f),
                            "무결성 검증 중: $name ${SenseVoiceModelSpec.formatMb(read)} / ${SenseVoiceModelSpec.formatMb(size)}"
                        )
                    },
                    shouldCancel = { !coroutine.isActive }
                )
                baseChecked += size
                if (sha == null) {
                    issues.add("$name 검증 중단")
                } else if (!sha.equals(SenseVoiceModelSpec.expectedSha256(name), ignoreCase = true)) {
                    issues.add("$name 내용 불일치 (SHA-256)")
                }
            }
            onProgress(1f, if (issues.isEmpty()) "무결성 검증 통과 ✓" else "문제 ${issues.size}건 발견")
            VerifyResult(issues.isEmpty(), issues, baseChecked)
        }
    }

    private suspend fun finalFilesHashValid(
        context: Context,
        onProgress: (Long, Long) -> Unit,
        shouldCancel: () -> Boolean
    ): Boolean {
        if (!finalModelTokensHashValid(context, onProgress, shouldCancel)) return false
        val vad = vadFile(context)
        if (!vad.exists() || vad.length() != SenseVoiceModelSpec.VAD_BYTES) return false
        val sha = Sha256.ofFileWithProgress(vad, shouldCancel = shouldCancel) ?: return false
        return sha.equals(SenseVoiceModelSpec.VAD_SHA256, ignoreCase = true)
    }

    private suspend fun finalModelTokensHashValid(
        context: Context,
        onProgress: (Long, Long) -> Unit,
        shouldCancel: () -> Boolean
    ): Boolean {
        val model = modelFile(context)
        val tokens = tokensFile(context)
        if (!model.exists() || !tokens.exists()) return false
        if (model.length() != SenseVoiceModelSpec.MODEL_BYTES) return false
        if (tokens.length() != SenseVoiceModelSpec.TOKENS_BYTES) return false
        val modelSha = Sha256.ofFileWithProgress(
            model,
            onProgress = onProgress,
            shouldCancel = shouldCancel
        ) ?: return false
        if (!modelSha.equals(SenseVoiceModelSpec.MODEL_SHA256, ignoreCase = true)) return false
        val tokensSha = Sha256.ofFileWithProgress(tokens, shouldCancel = shouldCancel) ?: return false
        return tokensSha.equals(SenseVoiceModelSpec.TOKENS_SHA256, ignoreCase = true)
    }

    /** 설치된 SenseVoice 모델·토큰·VAD 및 다운로드 중간 파일을 모두 삭제한다. */
    suspend fun delete(context: Context): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                SenseVoiceRuntime.release()
            } catch (_: Throwable) {
            }
            val base = baseDir(context)
            val ok = try {
                if (base.exists()) base.deleteRecursively() else true
            } catch (_: Throwable) {
                false
            }
            LogBus.log(TAG, "SenseVoice 모델 삭제 ${if (ok) "완료" else "실패"}: ${base.absolutePath}")
            ok
        }
    }

    // ===== 유틸 =====
    private fun File.safeLength(): Long = try {
        if (exists()) length() else 0L
    } catch (_: Throwable) {
        0L
    }

    private fun deleteQuietly(f: File?) {
        if (f == null) return
        try {
            if (f.exists()) f.delete()
        } catch (_: Throwable) {
        }
    }

    private fun moveReplacing(src: File, dst: File): Boolean {
        if (!src.exists()) return false
        deleteQuietly(dst)
        if (src.renameTo(dst)) return true
        return try {
            src.copyTo(dst, overwrite = true)
            deleteQuietly(src)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
