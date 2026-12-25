package com.mdkdw1.splayer

import java.util.Locale
import kotlin.math.roundToInt

/**
 * v0.9.11: SenseVoice 오프라인 STT 모델 다운로드 상태·오류 안내 정책 — 순수 Kotlin(JVM 단위 테스트 대상).
 *
 * - [classifyError]: WorkManager/모델 매니저가 남긴 오류 문자열을 사람이 읽는 원인·해결 안내로 바꾼다.
 * - [transferSummary]: 진행률·받은 바이트·속도·남은 시간을 한 줄로 정리한다.
 * - [retryButtonLabel]: 부분 파일이 있으면 "이어받기 재시도", 없으면 새 다운로드 문구.
 */
enum class ModelDownloadErrorKind(val label: String) {
    NO_SPACE("저장 공간 부족"),
    INTEGRITY("무결성 검증 실패"),
    HTTP_CLIENT("서버 거부"),
    HTTP_SERVER("서버 일시 오류"),
    NETWORK("네트워크 오류"),
    FILE("파일 접근 오류"),
    UNKNOWN("다운로드 실패")
}

data class ModelDownloadGuidance(
    val kind: ModelDownloadErrorKind,
    val title: String,
    val hint: String,
    val retryable: Boolean
)

object DownloadUxPolicy {

    private val HTTP_STATUS_REGEX = Regex("HTTP\\s*([0-9]{3})", RegexOption.IGNORE_CASE)

    /** 오류 문자열이 비어 있으면 null. 값이 있으면 분류된 안내를 돌려준다. */
    fun classifyError(error: String?, partialBytes: Long = 0L): ModelDownloadGuidance? {
        val raw = error?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.US)
        val http = HTTP_STATUS_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val kind = when {
            raw.contains("저장 공간") || lower.contains("no space") || lower.contains("enospc") ->
                ModelDownloadErrorKind.NO_SPACE
            raw.contains("SHA-256") || raw.contains("무결성") || lower.contains("sha-256") || lower.contains("hash") ->
                ModelDownloadErrorKind.INTEGRITY
            http != null && http >= 500 -> ModelDownloadErrorKind.HTTP_SERVER
            http != null && http == 429 -> ModelDownloadErrorKind.HTTP_SERVER
            http != null && http >= 400 -> ModelDownloadErrorKind.HTTP_CLIENT
            lower.contains("timeout") || lower.contains("timed out") || raw.contains("시간 초과") ||
                lower.contains("unknownhost") || lower.contains("connect") || lower.contains("network") ||
                lower.contains("socket") || raw.contains("네트워크") || raw.contains("연결") ->
                ModelDownloadErrorKind.NETWORK
            raw.contains("폴더를 만들 수 없") || raw.contains("저장 실패") || raw.contains("압축 해제 실패") ||
                lower.contains("eacces") || lower.contains("ioexception") ->
                ModelDownloadErrorKind.FILE
            else -> ModelDownloadErrorKind.UNKNOWN
        }
        return when (kind) {
            ModelDownloadErrorKind.NO_SPACE -> ModelDownloadGuidance(
                kind,
                "저장 공간이 부족해요",
                "약 163MB의 여유 공간이 필요해요. 불필요한 파일을 정리한 뒤 다시 시도하세요." +
                    if (partialBytes > 0L) " 받아 둔 ${SenseVoiceModelSpec.formatMb(partialBytes)}는 이어받기로 유지됩니다." else "",
                retryable = true
            )
            ModelDownloadErrorKind.INTEGRITY -> ModelDownloadGuidance(
                kind,
                "받은 파일이 손상됐어요",
                "무결성(SHA-256) 검증에 실패했어요. [다시 다운로드]를 누르면 손상된 파일을 지우고 새로 받습니다.",
                retryable = true
            )
            ModelDownloadErrorKind.HTTP_CLIENT -> ModelDownloadGuidance(
                kind,
                "다운로드 서버가 요청을 거부했어요",
                "HTTP ${http ?: "4xx"} 응답이에요. 링크가 바뀌었을 수 있으니 잠시 뒤 다시 시도하거나 Wi‑Fi/LTE를 바꿔 보세요.",
                retryable = true
            )
            ModelDownloadErrorKind.HTTP_SERVER -> ModelDownloadGuidance(
                kind,
                "다운로드 서버가 일시적으로 불안정해요",
                "HTTP ${http ?: "5xx"} 응답이에요. 잠시 뒤 다시 시도하면 받은 부분부터 이어받습니다.",
                retryable = true
            )
            ModelDownloadErrorKind.NETWORK -> ModelDownloadGuidance(
                kind,
                "네트워크 연결이 끊겼어요",
                if (partialBytes > 0L)
                    "받은 ${SenseVoiceModelSpec.formatMb(partialBytes)}부터 이어받습니다. 연결을 확인한 뒤 다시 시도하세요."
                else "Wi‑Fi나 모바일 데이터를 확인한 뒤 다시 시도하세요.",
                retryable = true
            )
            ModelDownloadErrorKind.FILE -> ModelDownloadGuidance(
                kind,
                "모델 파일을 저장할 수 없어요",
                "기기 저장 공간과 앱 권한을 확인해 주세요. 앱을 다시 열면 다시 시도할 수 있습니다.",
                retryable = true
            )
            ModelDownloadErrorKind.UNKNOWN -> ModelDownloadGuidance(
                kind,
                "모델 다운로드에 실패했어요",
                "잠시 뒤 다시 시도해 주세요. 계속 실패하면 🐞 로그에서 자세한 원인을 확인하세요.",
                retryable = true
            )
        }
    }

    /** 초당 바이트 → "2.4MB/s" / "512KB/s". 0 이하면 빈 문자열. */
    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        val mb = bytesPerSec / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format(Locale.US, "%.1fMB/s", mb)
        else String.format(Locale.US, "%.0fKB/s", bytesPerSec / 1024.0)
    }

    /** 남은 바이트·속도 → "남은 시간 약 1분 20초". 속도 0 이면 빈 문자열, 남은 바이트 0 이면 "거의 다 됐어요". */
    fun formatEta(remainingBytes: Long, bytesPerSec: Long): String {
        if (remainingBytes <= 0L) return "거의 다 됐어요"
        if (bytesPerSec <= 0L) return ""
        val secs = (remainingBytes.toDouble() / bytesPerSec.toDouble()).roundToInt().coerceAtLeast(1)
        return when {
            secs < 60 -> "남은 시간 약 ${secs}초"
            secs < 3600 -> "남은 시간 약 ${secs / 60}분 ${secs % 60}초"
            else -> "남은 시간 약 ${secs / 3600}시간 ${(secs % 3600) / 60}분"
        }
    }

    fun remainingBytes(downloadedBytes: Long, totalBytes: Long): Long =
        (totalBytes - downloadedBytes).coerceAtLeast(0L)

    /** "62% · 96.9MB / 156MB". 바이트 정보가 없으면 "62%". */
    fun progressHeadline(progress: Float, downloadedBytes: Long, totalBytes: Long): String {
        val pct = (progress.coerceIn(0f, 1f) * 100f).roundToInt()
        return if (downloadedBytes > 0L && totalBytes > 0L) {
            "$pct% · ${SenseVoiceModelSpec.formatMb(downloadedBytes)} / ${SenseVoiceModelSpec.formatMb(totalBytes)}"
        } else {
            "$pct%"
        }
    }

    /** 다운로드 중 상태 한 줄: 진행률·바이트에 속도·남은 시간을 덧붙인다. */
    fun transferSummary(
        progress: Float,
        downloadedBytes: Long,
        totalBytes: Long,
        bytesPerSec: Long
    ): String {
        val base = progressHeadline(progress, downloadedBytes, totalBytes)
        if (bytesPerSec <= 0L) return base
        val parts = mutableListOf(base)
        formatSpeed(bytesPerSec).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        formatEta(remainingBytes(downloadedBytes, totalBytes), bytesPerSec).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        return parts.joinToString(" · ")
    }

    /** 부분 파일이 있으면 이어받기, 없으면 처음부터 다운로드 문구. */
    fun retryButtonLabel(partialBytes: Long): String =
        if (partialBytes > 0L) "↻ 이어받기 재시도" else "⬇ 오프라인 STT 모델 다운로드"

    /** WorkManager 자동 재시도 회차 문구(0 이면 빈 문자열). */
    fun attemptLabel(attempt: Int): String =
        if (attempt <= 0) "" else "자동 재시도 ${attempt}회째 (최대 ${(SenseVoiceDownloadPolicy.MAX_ATTEMPTS - 1).coerceAtLeast(1)}회)"
}
