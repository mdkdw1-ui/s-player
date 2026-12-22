package com.mdkdw1.splayer

/**
 * v0.9.9: ML Kit 온디바이스 번역 정책 — 순수 Kotlin(JVM 단위 테스트 대상).
 *
 * - 언어 모델이 이미 기기에 있을 때만 빠른 동기 경로로 번역한다(allowDownload=false 기본).
 * - 모델 미설치면 절대 블로킹 다운로드로 멈추지 않고 null 을 돌려준 뒤 백그라운드 1회 다운로드만 트리거한다.
 * - auto 는 거부하고, SenseVoice / Groq / 사용자 지정 sourceLang 이 확정한 언어(ja/zh/en 등)일 때만 동작한다.
 */
object LocalTranslatePolicy {

    /** 로컬 번역 한 건의 최대 대기(ms) — 실시간 자막을 붙잡지 않도록 짧게. */
    const val TRANSLATE_TIMEOUT_MS = 1_200L

    /** 기기에 모델이 있는지 확인하는 최대 대기(ms). */
    const val CHECK_TIMEOUT_MS = 500L

    /** 모델 준비 여부 캐시 TTL(ms). */
    const val READY_TTL_MS = 10_000L

    /** 백그라운드 모델 다운로드 최대 대기(ms) — 이 경로는 번역을 막지 않는다. */
    const val DOWNLOAD_TIMEOUT_MS = 25_000L

    const val AUTO = "auto"

    /** ML Kit 번역이 받는 2글자 코드(주요 언어). 목록 밖은 auto 로 취급해 로컬 번역을 거부한다. */
    val SUPPORTED_CODES: Set<String> = setOf(
        "ja", "zh", "en", "ko", "es", "fr", "de", "it", "pt", "ru",
        "nl", "pl", "tr", "vi", "th", "id", "hi", "ar"
    )

    private val NAMES = mapOf(
        "ja" to "일본어",
        "zh" to "중국어",
        "en" to "영어",
        "ko" to "한국어",
        "es" to "스페인어",
        "fr" to "프랑스어",
        "de" to "독일어",
        "it" to "이탈리아어",
        "pt" to "포르투갈어",
        "ru" to "러시아어",
        "nl" to "네덜란드어",
        "pl" to "폴란드어",
        "tr" to "튀르키예어",
        "vi" to "베트남어",
        "th" to "태국어",
        "id" to "인도네시아어",
        "hi" to "힌디어",
        "ar" to "아랍어"
    )

    /** 앱 언어 코드 정규화 — auto/빈 값/미지원 언어는 "auto". */
    fun normalizeLang(lang: String): String {
        val t = lang.trim().lowercase()
        if (t.isEmpty() || t == "auto" || t == "unknown" || t == "und" || t == "latin") return AUTO
        val norm = SubtitleTextUtils.normalizeLang(t)
        return if (norm in SUPPORTED_CODES) norm else AUTO
    }

    /** ML Kit TranslateLanguage 태그(2글자). 지원하지 않으면 빈 문자열. */
    fun mlKitTag(lang: String): String =
        normalizeLang(lang).takeIf { it != AUTO && it in SUPPORTED_CODES } ?: ""

    /** 확정된 원문 언어인지 — auto 는 거부. */
    fun isEligibleSource(source: String): Boolean = normalizeLang(source) != AUTO

    /** 이 언어쌍을 로컬로 번역할 수 있는지(둘 다 지원 코드이고 서로 다름). */
    fun canTranslate(source: String, target: String): Boolean {
        val s = normalizeLang(source)
        val t = normalizeLang(target)
        if (s == AUTO || t == AUTO) return false
        if (s == t) return false
        return mlKitTag(s).isNotEmpty() && mlKitTag(t).isNotEmpty()
    }

    /**
     * 다운로드해야 하는 언어 모델 태그.
     * 영어 모델은 SDK 에 내장돼 있어 제외한다.
     */
    fun requiredTags(sourceTag: String, targetTag: String): Set<String> =
        setOf(sourceTag, targetTag).filter { it.isNotEmpty() && it != "en" }.toSet()

    /** 지금 동기 빠른 경로로 번역을 시도할지(모델 준비됨이거나 명시적 allowDownload). */
    fun shouldAttemptSync(eligible: Boolean, ready: Boolean, allowDownload: Boolean): Boolean =
        eligible && (ready || allowDownload)

    /** 모델 미설치 시 백그라운드 다운로드를 한 번만 트리거할지. */
    fun shouldRequestBackgroundDownload(eligible: Boolean, ready: Boolean, alreadyRequested: Boolean): Boolean =
        eligible && !ready && !alreadyRequested

    fun displayName(code: String): String = NAMES[normalizeLang(code)] ?: "지원 안 함"

    /** 설정 패널에 표시할 한 줄 모델 상태 문구. */
    fun statusText(sourceCode: String, targetCode: String, ready: Boolean, downloading: Boolean): String {
        val s = normalizeLang(sourceCode)
        if (s == AUTO) return "ML Kit: 자동 감지는 온라인 번역 사용"
        if (!canTranslate(s, targetCode)) return "ML Kit: ${displayName(s)} 번역 미지원"
        val name = displayName(s)
        return when {
            ready -> "ML Kit $name 모델 준비됨"
            downloading -> "ML Kit $name 모델 받는 중…"
            else -> "ML Kit $name 모델 미설치 · 첫 사용 시 자동 다운로드"
        }
    }
}
