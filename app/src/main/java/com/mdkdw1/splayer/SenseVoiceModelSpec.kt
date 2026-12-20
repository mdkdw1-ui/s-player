package com.mdkdw1.splayer

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * v0.9.5: sherpa-onnx SenseVoice(오프라인 STT) + Silero VAD 모델 사양·검증·다운로드 재개·
 * 아카이브 압축 해제 순수 정책.
 *
 * 모델은 APK assets 에 절대 넣지 않고, 사용자가 앱 UI 에서 원할 때 공식 GitHub Release
 * (`k2-fsa/sherpa-onnx` asr-models) 에서 `filesDir/sensevoice/` 로 내려받는다.
 *
 * - SenseVoice int8 아카이브: `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2`
 *   (163,002,883 bytes, SHA-256 검증)
 * - Silero VAD: `silero_vad.onnx` (643,854 bytes, SHA-256 검증)
 *
 * 순수 Kotlin/Java (Android 프레임워크 없음 → JVM 단위 테스트 가능).
 */
object SenseVoiceModelSpec {

    const val MODEL_RELEASE = "int8-2024-07-17"
    const val ARCHIVE_TOP_DIR = "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17"

    const val FILE_MODEL = "model.int8.onnx"
    const val FILE_TOKENS = "tokens.txt"
    const val FILE_VAD = "silero_vad.onnx"

    const val ARCHIVE_PART_NAME = "sensevoice-int8-2024-07-17.tar.bz2.part"
    const val VAD_PART_NAME = "silero_vad.onnx.part"

    const val ARCHIVE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
            "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2"
    const val SILERO_VAD_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"

    /** 공식 릴리스 자산의 정확한 바이트 크기 (GitHub Releases API 로 확인). */
    const val ARCHIVE_BYTES = 163_002_883L
    const val MODEL_BYTES = 239_233_841L
    const val TOKENS_BYTES = 315_894L
    const val VAD_BYTES = 643_854L

    /** 공식 릴리스 자산의 SHA-256 (GitHub Releases API digest 로 확인, 다운로드 원본과 대조 완료). */
    const val ARCHIVE_SHA256 = "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e"
    const val MODEL_SHA256 = "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"
    const val TOKENS_SHA256 = "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"
    const val VAD_SHA256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"

    /** 다운로드 총 용량(압축 아카이브 + VAD) — 약 156MB. */
    const val TOTAL_DOWNLOAD_BYTES = ARCHIVE_BYTES + VAD_BYTES

    const val APPROX_DOWNLOAD_MB = 156
    const val APPROX_EXTRACTED_MB = 229

    /** 다운로드(163MB) + 압축 해제 중 임시 파일(239MB) 피크를 위한 최소 여유 공간. */
    const val MIN_FREE_SPACE_BYTES = 430L * 1024L * 1024L

    // 빠른 설치 확인용 최소 크기 (정확한 크기·해시는 verify/추출 단계에서 검증).
    const val MIN_MODEL_BYTES = 230_000_000L
    const val MIN_TOKENS_BYTES = 300_000L
    const val MIN_VAD_BYTES = 600_000L

    enum class EntryAction { EXTRACT_MODEL, EXTRACT_TOKENS, SKIP, REJECT }

    data class EntryDecision(
        val action: EntryAction,
        val normalizedName: String = "",
        val targetFileName: String = ""
    )

    /**
     * tar 엔트리 이름을 분류한다.
     * - 상위 디렉터리([ARCHIVE_TOP_DIR]) 밖 경로, 절대 경로, `..` 포함, NUL 포함 → REJECT (zip-slip 차단)
     * - `model.int8.onnx` · `tokens.txt` → 추출 대상
     * - `test_wavs/` 아래 파일 · README · LICENSE 등 나머지 → SKIP (저장 공간 절약)
     */
    fun classifyArchiveEntry(rawName: String): EntryDecision {
        val unified = rawName.replace('\\', '/').trim()
        if (unified.isEmpty()) return EntryDecision(EntryAction.REJECT)
        if (unified.startsWith("/") || unified.contains('\u0000')) return EntryDecision(EntryAction.REJECT)
        if (unified == "." || unified == "./") return EntryDecision(EntryAction.SKIP)
        val parts = unified.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) return EntryDecision(EntryAction.REJECT)
        if (parts.isEmpty()) return EntryDecision(EntryAction.REJECT)
        if (parts[0] != ARCHIVE_TOP_DIR) return EntryDecision(EntryAction.REJECT)
        if (parts.size == 1) return EntryDecision(EntryAction.SKIP, ARCHIVE_TOP_DIR)
        val rel = parts.drop(1).joinToString("/")
        val normalized = "$ARCHIVE_TOP_DIR/$rel"
        return when (rel) {
            FILE_MODEL -> EntryDecision(EntryAction.EXTRACT_MODEL, normalized, FILE_MODEL)
            FILE_TOKENS -> EntryDecision(EntryAction.EXTRACT_TOKENS, normalized, FILE_TOKENS)
            else -> EntryDecision(EntryAction.SKIP, normalized)
        }
    }

    /** 파일 이름별 기대 바이트 크기 (없으면 0). */
    fun expectedBytes(fileName: String): Long = when (fileName) {
        FILE_MODEL -> MODEL_BYTES
        FILE_TOKENS -> TOKENS_BYTES
        FILE_VAD -> VAD_BYTES
        else -> 0L
    }

    /** 파일 이름별 기대 SHA-256 (없으면 빈 문자열). */
    fun expectedSha256(fileName: String): String = when (fileName) {
        FILE_MODEL -> MODEL_SHA256
        FILE_TOKENS -> TOKENS_SHA256
        FILE_VAD -> VAD_SHA256
        else -> ""
    }

    fun isModelFileValid(bytes: Long): Boolean = bytes >= MIN_MODEL_BYTES
    fun isTokensFileValid(bytes: Long): Boolean = bytes >= MIN_TOKENS_BYTES
    fun isVadFileValid(bytes: Long): Boolean = bytes >= MIN_VAD_BYTES

    /** 정확한 크기까지 일치하는지 (압축 해제 직후 / 무결성 검증용). */
    fun isExactSize(fileName: String, bytes: Long): Boolean {
        val expected = expectedBytes(fileName)
        return expected <= 0L || bytes == expected
    }

    fun isModelReady(modelBytes: Long, tokensBytes: Long): Boolean =
        isModelFileValid(modelBytes) && isTokensFileValid(tokensBytes)

    fun isInstalled(modelBytes: Long, tokensBytes: Long, vadBytes: Long): Boolean =
        isModelReady(modelBytes, tokensBytes) && isVadFileValid(vadBytes)

    /** 현재 파일 크기 목록으로 파악한 문제 목록(빠른 점검). 문제 없으면 빈 목록. */
    fun quickIssues(modelBytes: Long, tokensBytes: Long, vadBytes: Long): List<String> {
        val issues = ArrayList<String>()
        if (modelBytes <= 0L) issues.add("$FILE_MODEL 없음")
        else if (!isModelFileValid(modelBytes)) issues.add("$FILE_MODEL 손상(${formatMb(modelBytes)})")
        if (tokensBytes <= 0L) issues.add("$FILE_TOKENS 없음")
        else if (!isTokensFileValid(tokensBytes)) issues.add("$FILE_TOKENS 손상(${formatMb(tokensBytes)})")
        if (vadBytes <= 0L) issues.add("$FILE_VAD 없음")
        else if (!isVadFileValid(vadBytes)) issues.add("$FILE_VAD 손상(${formatMb(vadBytes)})")
        return issues
    }

    // ===== 다운로드 재개/검증 정책 =====

    data class ResumePlan(val startOffset: Long, val requestRange: Boolean)

    /**
     * 부분 파일 크기([existingPartialBytes])에서 이어받기 시작 위치를 정한다.
     * 이미 끝까지 받았거나(>= expected) 크기가 비정상이면 0부터 다시 받는다.
     */
    fun planResume(existingPartialBytes: Long, expectedTotalBytes: Long): ResumePlan {
        if (expectedTotalBytes <= 0L) return ResumePlan(0L, false)
        return if (existingPartialBytes in 1L until expectedTotalBytes) {
            ResumePlan(existingPartialBytes, true)
        } else {
            ResumePlan(0L, false)
        }
    }

    /** Content-Range 헤더("bytes 100-199/200")에서 시작 바이트를 파싱한다. */
    fun parseContentRangeStart(header: String?): Long? {
        val t = header?.trim() ?: return null
        if (!t.startsWith("bytes", ignoreCase = true)) return null
        val range = t.substring(5).trim().substringBefore('/').trim()
        val start = range.substringBefore('-').trim().toLongOrNull() ?: return null
        return start.takeIf { it >= 0L }
    }

    /** Range 요청에 대해 서버가 실제로 이어받기(206 + 같은 시작 위치)를 수락했는지. */
    fun acceptsPartialResponse(requestedOffset: Long, responseCode: Int, contentRangeStart: Long?): Boolean =
        requestedOffset > 0L && responseCode == 206 && contentRangeStart == requestedOffset

    /** VAD(먼저 받음)와 아카이브 진행 바이트를 합친 전체 진행률(0..1). */
    fun combinedProgress(vadDoneBytes: Long, archiveBytes: Long): Float {
        val d = vadDoneBytes.coerceIn(0L, VAD_BYTES) + archiveBytes.coerceIn(0L, ARCHIVE_BYTES)
        return (d.toDouble() / TOTAL_DOWNLOAD_BYTES.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    fun formatMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return when {
            mb >= 100.0 -> String.format(Locale.US, "%.0fMB", mb)
            mb >= 10.0 -> String.format(Locale.US, "%.1fMB", mb)
            else -> String.format(Locale.US, "%.2fMB", mb)
        }
    }
}

/** SHA-256 계산 (스트리밍). 순수 Java 로 JVM 단위 테스트 가능. */
object Sha256 {
    private val HEX = "0123456789abcdef".toCharArray()

    fun ofBytes(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return toHex(md.digest(bytes))
    }

    fun ofFile(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input -> feed(md, input, file.length()) { false } }
        return toHex(md.digest())
    }

    /**
     * 파일을 청크로 읽으며 해시를 계산한다.
     * [onProgress] 는 (읽은 바이트, 전체 바이트) 를 주기적으로 받는다. [shouldCancel] 이 true 면 중단하고 null.
     */
    fun ofFileWithProgress(
        file: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        shouldCancel: () -> Boolean = { false }
    ): String? {
        val md = MessageDigest.getInstance("SHA-256")
        val total = file.length()
        val ok = FileInputStream(file).use { input -> feed(md, input, total, onProgress, shouldCancel) }
        return if (ok) toHex(md.digest()) else null
    }

    private fun feed(
        md: MessageDigest,
        input: InputStream,
        total: Long,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        shouldCancel: () -> Boolean = { false }
    ): Boolean {
        val buf = ByteArray(256 * 1024)
        var read = 0L
        var lastReport = 0L
        while (true) {
            if (shouldCancel()) return false
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            md.update(buf, 0, n)
            read += n
            if (read - lastReport >= 4L * 1024L * 1024L) {
                lastReport = read
                onProgress(read, total)
            }
        }
        onProgress(read, total)
        return true
    }

    private fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(out)
    }
}

/**
 * SenseVoice tar.bz2 아카이브를 스트리밍으로(메모리 상주 없이) 압축 해제한다.
 * Commons Compress 의 BZip2 + Tar 스트림을 쓰며, 대상 파일은 임시 `.tmp` 로 쓴 뒤
 * 크기 검증 후 원자적으로 교체한다.
 */
object SenseVoiceArchive {

    data class ExtractResult(
        val success: Boolean,
        val cancelled: Boolean = false,
        val modelBytes: Long = 0L,
        val tokensBytes: Long = 0L,
        val skippedEntries: Int = 0,
        val error: String? = null
    )

    /**
     * [archiveFile] 을 [targetDir] 에 풀어 `model.int8.onnx` · `tokens.txt` 를 만든다.
     * 경로 이탈 엔트리가 있으면 즉시 SecurityException 으로 중단하고 임시 파일을 지운다.
     */
    fun extract(
        archiveFile: File,
        targetDir: File,
        onEntry: (String) -> Unit = {},
        shouldCancel: () -> Boolean = { false },
        expectedModelBytes: Long = SenseVoiceModelSpec.MODEL_BYTES,
        expectedTokensBytes: Long = SenseVoiceModelSpec.TOKENS_BYTES
    ): ExtractResult {
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            return ExtractResult(false, error = "모델 폴더를 만들 수 없습니다: ${targetDir.absolutePath}")
        }
        val canonicalTarget = targetDir.canonicalFile
        val modelTmp = File(targetDir, SenseVoiceModelSpec.FILE_MODEL + ".tmp")
        val tokensTmp = File(targetDir, SenseVoiceModelSpec.FILE_TOKENS + ".tmp")
        var skipped = 0
        var wroteModel = false
        var wroteTokens = false
        try {
            BufferedInputStream(FileInputStream(archiveFile), 256 * 1024).use { raw ->
                BZip2CompressorInputStream(raw, true).use { bz ->
                    TarArchiveInputStream(bz).use { tar ->
                        var entry = tar.nextEntry
                        while (entry != null) {
                            if (shouldCancel()) {
                                cleanupTmp(modelTmp, tokensTmp)
                                return ExtractResult(false, cancelled = true, error = "취소됨")
                            }
                            val decision = SenseVoiceModelSpec.classifyArchiveEntry(entry.name)
                            when (decision.action) {
                                SenseVoiceModelSpec.EntryAction.REJECT ->
                                    throw SecurityException("허용되지 않은 아카이브 경로: ${entry.name}")
                                SenseVoiceModelSpec.EntryAction.SKIP -> skipped++
                                SenseVoiceModelSpec.EntryAction.EXTRACT_MODEL,
                                SenseVoiceModelSpec.EntryAction.EXTRACT_TOKENS -> {
                                    if (!entry.isFile) {
                                        skipped++
                                    } else {
                                        val outFile = if (decision.action == SenseVoiceModelSpec.EntryAction.EXTRACT_MODEL) modelTmp else tokensTmp
                                        if (!outFile.canonicalPath.startsWith(canonicalTarget.path + File.separator)) {
                                            throw SecurityException("압축 해제 경로 이탈: ${entry.name}")
                                        }
                                        val written = copyEntry(tar, outFile, shouldCancel)
                                        if (written < 0L) {
                                            cleanupTmp(modelTmp, tokensTmp)
                                            return ExtractResult(false, cancelled = true, error = "취소됨")
                                        }
                                        onEntry(decision.targetFileName)
                                        if (decision.action == SenseVoiceModelSpec.EntryAction.EXTRACT_MODEL) wroteModel = true else wroteTokens = true
                                    }
                                }
                            }
                            entry = tar.nextEntry
                        }
                    }
                }
            }
            deleteQuietly(modelTmp.takeIf { !wroteModel })
            deleteQuietly(tokensTmp.takeIf { !wroteTokens })
            if (!wroteModel || !wroteTokens) {
                cleanupTmp(modelTmp, tokensTmp)
                return ExtractResult(false, error = "아카이브에 model.int8.onnx / tokens.txt 가 없습니다")
            }
            if (modelTmp.length() != expectedModelBytes) {
                cleanupTmp(modelTmp, tokensTmp)
                return ExtractResult(false, error = "model.int8.onnx 크기 불일치(${modelTmp.length()})")
            }
            if (tokensTmp.length() != expectedTokensBytes) {
                cleanupTmp(modelTmp, tokensTmp)
                return ExtractResult(false, error = "tokens.txt 크기 불일치(${tokensTmp.length()})")
            }
            val modelFinal = File(targetDir, SenseVoiceModelSpec.FILE_MODEL)
            val tokensFinal = File(targetDir, SenseVoiceModelSpec.FILE_TOKENS)
            if (!moveReplacing(modelTmp, modelFinal)) {
                cleanupTmp(modelTmp, tokensTmp)
                return ExtractResult(false, error = "model.int8.onnx 저장 실패")
            }
            if (!moveReplacing(tokensTmp, tokensFinal)) {
                cleanupTmp(modelTmp, tokensTmp)
                return ExtractResult(false, error = "tokens.txt 저장 실패")
            }
            return ExtractResult(
                success = true,
                modelBytes = modelFinal.length(),
                tokensBytes = tokensFinal.length(),
                skippedEntries = skipped
            )
        } catch (e: SecurityException) {
            cleanupTmp(modelTmp, tokensTmp)
            return ExtractResult(false, error = e.message ?: "아카이브 경로 오류")
        } catch (e: IOException) {
            cleanupTmp(modelTmp, tokensTmp)
            return ExtractResult(false, error = "압축 해제 실패: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: Throwable) {
            cleanupTmp(modelTmp, tokensTmp)
            return ExtractResult(false, error = "압축 해제 오류: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 엔트리 스트림을 파일로 복사한다. 취소되면 -1 을 반환. */
    private fun copyEntry(tar: TarArchiveInputStream, outFile: File, shouldCancel: () -> Boolean): Long {
        outFile.parentFile?.mkdirs()
        var total = 0L
        val buf = ByteArray(256 * 1024)
        FileOutputStream(outFile, false).use { out ->
            while (true) {
                if (shouldCancel()) return -1L
                val n = tar.read(buf)
                if (n < 0) break
                if (n == 0) continue
                out.write(buf, 0, n)
                total += n
            }
        }
        return total
    }

    private fun moveReplacing(src: File, dst: File): Boolean {
        if (!src.exists()) return false
        if (dst.exists()) deleteQuietly(dst)
        if (src.renameTo(dst)) return true
        return try {
            src.copyTo(dst, overwrite = true)
            deleteQuietly(src)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun cleanupTmp(modelTmp: File, tokensTmp: File) {
        deleteQuietly(modelTmp)
        deleteQuietly(tokensTmp)
    }

    private fun deleteQuietly(f: File?) {
        if (f == null) return
        try {
            if (f.exists()) f.delete()
        } catch (_: Throwable) {
        }
    }
}

/** SenseVoice 결과 텍스트 정리 / 언어 코드 매핑. 순수 Kotlin. */
object SenseVoiceTextUtils {
    private val TAG_REGEX = Regex("<\\|[^|>]*\\|>")
    private val SPACE_REGEX = Regex("\\s+")

    /** `<|ko|><|NEUTRAL|>` 같은 특수 태그를 제거하고 공백을 정리한다. */
    fun sanitize(raw: String?): String =
        (raw ?: "").replace(TAG_REGEX, " ").replace(SPACE_REGEX, " ").trim()

    /** SenseVoice 가 돌려주는 언어 문자열을 번역 파이프라인이 쓰는 ISO 코드로 정규화한다. */
    fun languageCode(raw: String?): String? {
        val t = sanitize(raw).lowercase(Locale.US)
        if (t.isEmpty()) return null
        return when {
            t.startsWith("ko") -> "ko"
            t.startsWith("en") -> "en"
            t.startsWith("ja") -> "ja"
            t.startsWith("zh") -> "zh"
            t.startsWith("yue") -> "yue"
            else -> null
        }
    }

    /** 오프라인 인식에서도 whispers 환각 문구를 걸러낸다. */
    fun isHallucination(text: String): Boolean {
        if (text.trim().length < 2) return true
        val patterns = listOf(
            "ご視聴ありがとうございました",
            "視聴ありがとうございました",
            "Thank you for watching",
            "Thanks for watching",
            "구독과 좋아요",
            "시청해주셔서 감사합니다",
            "MBC 뉴스",
            "Subtitles by"
        )
        if (patterns.any { text.contains(it, ignoreCase = true) }) return true
        return text.matches(Regex("^[.。,、♪\\s]+$"))
    }
}
