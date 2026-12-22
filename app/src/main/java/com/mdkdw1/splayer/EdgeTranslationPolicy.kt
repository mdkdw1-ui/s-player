package com.mdkdw1.splayer

/**
 * v0.9.9: Microsoft Edge 무료 번역(키 없음) 정책 — 순수 Kotlin(JVM 단위 테스트 대상).
 *
 * 실시간 자막용이므로 타임아웃은 짧게(connect 2.5s / read 3.5s / call 4.5s) 잡고,
 * 연속 2회 실패(429/5xx/타임아웃/네트워크 오류) 시 180~300초 쿨다운으로
 * 즉시 GoogleTranslator 로 직행한다.
 */
object EdgeTranslationPolicy {

    const val CONNECT_TIMEOUT_MS = 2_500L
    const val READ_TIMEOUT_MS = 3_500L
    const val WRITE_TIMEOUT_MS = 3_000L
    const val CALL_TIMEOUT_MS = 4_500L

    /** 연속 실패 횟수 임계값 — 연속 2회 실패면 쿨다운 시작. */
    const val FAILURE_THRESHOLD = 2

    /** 쿨다운 허용 범위(180초 ~ 300초)와 기본값(240초). */
    const val COOLDOWN_MIN_MS = 180_000L
    const val COOLDOWN_MAX_MS = 300_000L
    const val DEFAULT_COOLDOWN_MS = 240_000L

    /** Edge 번역이 받는 언어 코드(정규화 2글자). 목록 밖은 auto 로 취급한다. */
    private val SUPPORTED_CODES = setOf(
        "ja", "ko", "en", "zh", "es", "fr", "de", "it", "pt", "ru",
        "vi", "th", "id", "ar", "hi", "tr", "nl", "pl"
    )

    /** 앱 언어 코드 정규화 — 빈 값/auto/알 수 없는 코드는 "auto". */
    fun normalizeLang(lang: String): String {
        val t = lang.trim().lowercase()
        if (t.isEmpty() || t == "auto" || t == "unknown" || t == "und" || t == "latin") return "auto"
        val norm = SubtitleTextUtils.normalizeLang(t)
        return if (norm in SUPPORTED_CODES) norm else "auto"
    }

    /**
     * 앱 언어 코드 → Edge 언어 코드.
     * 중국어(간체)는 Edge 에서 `zh-Hans`, 자동이면 빈 문자열(요청에서 `from` 생략).
     */
    fun code(lang: String): String = when (val norm = normalizeLang(lang)) {
        "auto" -> ""
        "zh" -> "zh-Hans"
        else -> norm
    }

    /** 요청 `from` 파라미터 값. auto 면 빈 문자열(파라미터 생략). */
    fun fromParam(source: String): String = code(source)

    /** 요청 `to` 파라미터 값. 비어 있으면 한국어. */
    fun toParam(target: String): String = code(target).ifBlank { "ko" }

    /**
     * Edge 로 보낼 수 있는 언어쌍인지.
     * auto 원문은 Edge 대신 GoogleTranslator 로 넘긴다(정책: auto → Google).
     */
    fun canUseEdge(source: String, target: String): Boolean {
        val s = normalizeLang(source)
        if (s == "auto") return false
        val t = normalizeLang(target.ifBlank { "ko" })
        if (t == "auto") return false
        if (s == t) return false
        return code(s).isNotEmpty() && code(t).isNotEmpty()
    }

    /** 실패로 기록할 HTTP 상태인지 — 408/429/5xx. */
    fun isFailureStatus(status: Int): Boolean = status == 408 || status == 429 || status >= 500

    /** 응답 번역문이 쓸 만한지(빈 값·HTML 차단 페이지·오류 JSON 거부). */
    fun isValidTranslation(text: String?): Boolean {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) return false
        if (t.startsWith("<")) return false
        if (t.length > MAX_TRANSLATION_CHARS) return false
        if (t.contains("\"translations\"")) return false
        return true
    }

    /** 한 건 번역 결과로 받아들이는 최대 길이(비정상 거대 응답 방어). */
    const val MAX_TRANSLATION_CHARS = 5_000
}
