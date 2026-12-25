package com.mdkdw1.splayer

/**
 * v0.9.11: 재생 오류 진단·재시도 정책 — 순수 Kotlin(JVM 단위 테스트 대상).
 *
 * Media3 ExoPlayer 의 [androidx.media3.common.PlaybackException] 은 `errorCodeName` 과
 * 원인 체인의 HTTP 응답 코드([HttpDataSource.InvalidResponseCodeException])를 제공한다.
 * 이 정책은 그 값을 사람이 읽을 수 있는 제목·안내·재시도 가능 여부로 바꿔,
 * 플레이어 위 오류 카드와 🐞 로그가 같은 문구를 쓰도록 한다.
 *
 * - HTTP 401/403: Referer·쿠키 만료 가능성 → 재시도 가능, 자동 재시도 없음
 * - HTTP 404/410: 만료·삭제된 스트림 → 재시도 가능, 자동 재시도 없음
 * - HTTP 408/429/5xx·네트워크·타임아웃: 일시 오류 → 자동 재시도 1회
 * - DRM·cleartext·코덱 문제: 재시도로 해결되지 않음
 */
enum class PlaybackErrorCategory(val label: String) {
    HTTP_AUTH("접근 거부"),
    HTTP_NOT_FOUND("스트림 없음"),
    HTTP_LIMIT("요청 한도"),
    HTTP_SERVER("서버 오류"),
    HTTP_CLIENT("요청 거부"),
    TIMEOUT("시간 초과"),
    NETWORK("네트워크"),
    DRM("DRM 보호"),
    CLEARTEXT("보안 차단"),
    PERMISSION("권한"),
    DECODER("코덱"),
    FORMAT("형식"),
    UNKNOWN("알 수 없음")
}

data class PlaybackDiagnosis(
    val category: PlaybackErrorCategory,
    val title: String,
    val hint: String,
    /** 사용자가 [다시 시도] 버튼으로 재시도할 가치가 있는지. */
    val retryable: Boolean,
    /** 네트워크/일시 오류라 자동 재시도 1회를 예약할지. */
    val autoRetry: Boolean,
    /** 카드·로그에 표시할 짧은 배지(예: "HTTP 403", "NETWORK"). */
    val badge: String
)

object PlaybackDiagnostics {

    /** 같은 오류에서 자동으로 다시 연결해 보는 최대 횟수. */
    const val MAX_AUTO_RETRIES = 1

    /** 자동 재시도 전 대기(ms) — 서버·네트워크가 회복할 짧은 틈. */
    const val AUTO_RETRY_DELAY_MS = 1_400L

    /** errorCodeName·HTTP 코드·메시지로 오류를 분류한다. HTTP 코드가 있으면 가장 우선한다. */
    fun diagnose(errorCodeName: String?, httpCode: Int?, message: String? = null): PlaybackDiagnosis {
        val code = errorCodeName?.trim()?.uppercase().orEmpty()
        val msg = message?.trim().orEmpty()
        if (httpCode != null && httpCode > 0) {
            val badge = "HTTP $httpCode"
            return when {
                httpCode == 401 || httpCode == 403 -> PlaybackDiagnosis(
                    category = PlaybackErrorCategory.HTTP_AUTH,
                    title = "HTTP $httpCode · 스트림 접근 거부",
                    hint = "Referer·쿠키가 만료됐거나 보호된 링크예요. 웹 화면에서 다시 재생해 새 스트림을 잡거나, 잠시 후 다시 시도해 보세요.",
                    retryable = true,
                    autoRetry = false,
                    badge = badge
                )
                httpCode == 404 || httpCode == 410 -> PlaybackDiagnosis(
                    category = PlaybackErrorCategory.HTTP_NOT_FOUND,
                    title = "HTTP $httpCode · 스트림을 찾을 수 없음",
                    hint = "주소가 만료됐거나 삭제된 영상이에요. 웹 화면에서 다시 재생을 눌러 새 주소를 잡아 보세요.",
                    retryable = true,
                    autoRetry = false,
                    badge = badge
                )
                httpCode == 408 || httpCode == 429 -> PlaybackDiagnosis(
                    category = PlaybackErrorCategory.HTTP_LIMIT,
                    title = "HTTP $httpCode · 잠시 후 재연결",
                    hint = "요청이 몰렸어요. 잠시 뒤 자동으로 다시 연결합니다.",
                    retryable = true,
                    autoRetry = true,
                    badge = badge
                )
                httpCode in 500..599 -> PlaybackDiagnosis(
                    category = PlaybackErrorCategory.HTTP_SERVER,
                    title = "HTTP $httpCode · 서버 일시 오류",
                    hint = "스트림 서버가 잠시 응답하지 않아요. 잠시 뒤 자동으로 다시 시도합니다.",
                    retryable = true,
                    autoRetry = true,
                    badge = badge
                )
                httpCode in 400..499 -> PlaybackDiagnosis(
                    category = PlaybackErrorCategory.HTTP_CLIENT,
                    title = "HTTP $httpCode · 요청이 거부됨",
                    hint = "링크가 만료됐을 수 있어요. 웹 화면에서 다시 재생해 보세요.",
                    retryable = true,
                    autoRetry = false,
                    badge = badge
                )
                else -> PlaybackDiagnosis(
                    category = PlaybackErrorCategory.HTTP_CLIENT,
                    title = "HTTP $httpCode · 응답 오류",
                    hint = "스트림 주소를 다시 잡아 보세요.",
                    retryable = true,
                    autoRetry = false,
                    badge = badge
                )
            }
        }
        val badge = badgeText(null, code)
        return when {
            code.contains("DRM") -> PlaybackDiagnosis(
                PlaybackErrorCategory.DRM,
                "DRM 보호 영상은 재생할 수 없어요",
                "유료 OTT 등 DRM(저작권 보호) 영상은 앱 내 재생이 지원되지 않아요. 브라우저에서 재생하고 외부 실시간 자막을 사용하세요.",
                retryable = false,
                autoRetry = false,
                badge = badge
            )
            code.contains("TIMEOUT") -> PlaybackDiagnosis(
                PlaybackErrorCategory.TIMEOUT,
                "연결 시간 초과",
                "네트워크가 느리거나 끊겼어요. 잠시 뒤 자동으로 다시 연결합니다.",
                retryable = true,
                autoRetry = true,
                badge = badge
            )
            code.contains("CLEARTEXT") -> PlaybackDiagnosis(
                PlaybackErrorCategory.CLEARTEXT,
                "HTTP(비암호화) 주소는 차단돼요",
                "보안 정책상 http:// 주소는 재생할 수 없어요. https 스트림으로 다시 잡아 주세요.",
                retryable = false,
                autoRetry = false,
                badge = badge
            )
            code.contains("NETWORK") || code.contains("CONNECTION") -> PlaybackDiagnosis(
                PlaybackErrorCategory.NETWORK,
                "네트워크 연결에 실패했어요",
                "Wi‑Fi·모바일 데이터를 확인해 주세요. 잠시 뒤 자동으로 다시 연결합니다.",
                retryable = true,
                autoRetry = true,
                badge = badge
            )
            code.contains("NO_PERMISSION") || code.contains("FILE_NOT_FOUND") || code.contains("NOT_FOUND") -> PlaybackDiagnosis(
                PlaybackErrorCategory.PERMISSION,
                "스트림에 접근할 수 없어요",
                "주소가 만료됐거나 접근 권한이 없어요. 웹 화면에서 다시 재생해 새 주소를 잡아 보세요.",
                retryable = true,
                autoRetry = false,
                badge = badge
            )
            code.contains("INVALID_HTTP_CONTENT_TYPE") || code.contains("PARSING") || code.contains("MALFORMED") ||
                code.contains("UNSUPPORTED") || code.contains("CONTAINER") -> PlaybackDiagnosis(
                PlaybackErrorCategory.FORMAT,
                "스트림 형식을 해석할 수 없어요",
                "주소가 영상 파일이 아니거나 형식이 지원되지 않아요. 웹 화면에서 다른 재생 버튼을 눌러 보세요.",
                retryable = true,
                autoRetry = false,
                badge = badge
            )
            code.contains("DECODING") || code.contains("DECODER") || code.contains("AUDIO_TRACK_INIT") ||
                code.contains("AUDIO_SINK") -> PlaybackDiagnosis(
                PlaybackErrorCategory.DECODER,
                "코덱/디코더 오류",
                "이 기기에서 지원하지 않는 코덱일 수 있어요. 다른 재생 경로를 시도해 보세요.",
                retryable = true,
                autoRetry = false,
                badge = badge
            )
            msg.contains("timeout", ignoreCase = true) || msg.contains("timed out", ignoreCase = true) -> PlaybackDiagnosis(
                PlaybackErrorCategory.TIMEOUT,
                "연결 시간 초과",
                "네트워크가 느리거나 끊겼어요. 잠시 뒤 자동으로 다시 연결합니다.",
                retryable = true,
                autoRetry = true,
                badge = badge
            )
            else -> PlaybackDiagnosis(
                PlaybackErrorCategory.UNKNOWN,
                "재생 오류가 발생했어요",
                "일시적인 오류일 수 있어요. 다시 시도하거나 🐞 로그에서 자세한 원인을 확인하세요.",
                retryable = true,
                autoRetry = false,
                badge = badge
            )
        }
    }

    /** 아직 자동 재시도 횟수가 남았고 일시 오류인지. */
    fun shouldAutoRetry(
        diagnosis: PlaybackDiagnosis,
        autoRetriesDone: Int,
        maxAutoRetries: Int = MAX_AUTO_RETRIES
    ): Boolean = diagnosis.autoRetry && autoRetriesDone < maxAutoRetries.coerceAtLeast(0)

    /** 다시 시도 버튼 문구. attempt 는 지금까지 사용자가 누른 재시도 횟수(0부터). */
    fun retryButtonLabel(attempt: Int): String =
        if (attempt <= 0) "↻ 다시 시도" else "↻ 다시 시도 (${attempt + 1}회차)"

    /** 재시도 중일 때 카드 아래에 보여줄 상태 한 줄. 재시도 중이 아니면 null. */
    fun retryingLabel(autoRetriesDone: Int): String =
        if (autoRetriesDone <= 0) "↻ 다시 연결 중…" else "↻ 자동 재시도 중… (${autoRetriesDone}/${MAX_AUTO_RETRIES})"

    /** 오류 카드 상단 배지 — HTTP 코드가 있으면 HTTP 우선, 없으면 errorCodeName. */
    fun badgeText(httpCode: Int?, errorCodeName: String?): String {
        if (httpCode != null && httpCode > 0) return "HTTP $httpCode"
        val code = errorCodeName?.trim().orEmpty()
        return if (code.isBlank()) "PLAYBACK" else code.removePrefix("ERROR_CODE_")
    }

    /** 진단 로그 한 줄: `[분류] 제목 (errorCodeName, HTTP 403): 메시지…` */
    fun logLine(
        diagnosis: PlaybackDiagnosis,
        errorCodeName: String?,
        httpCode: Int?,
        message: String? = null
    ): String {
        val detail = buildString {
            append(diagnosis.category.label)
            append(" · ")
            append(diagnosis.title)
            append(" (")
            append(errorCodeName?.takeIf { it.isNotBlank() } ?: "-")
            if (httpCode != null) append(", HTTP $httpCode")
            append(")")
            val msg = message?.trim().orEmpty()
            if (msg.isNotEmpty()) append(": ${msg.take(140)}")
        }
        return detail
    }
}
