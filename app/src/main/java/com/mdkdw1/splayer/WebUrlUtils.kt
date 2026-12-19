package com.mdkdw1.splayer

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 앱 내 WebView 탐색용 순수 Kotlin URL 유틸 (Android 의존성 없음 → JVM 단위 테스트 대상).
 *
 * - 주소창 입력 정규화: 도메인/URL 이면 https:// 보정, 일반 검색어면 Google 검색 URL 로 변환
 * - 스킴 안전 처리: http/https 외 스킴(intent://, market://, tel:, mailto: 등)을 안전하게 걸러
 *   ERR_UNKNOWN_URL_SCHEME 로 화면이 깨지지 않게 한다. intent:// 는 browser_fallback_url 을 꺼내 이동.
 * - 모바일/데스크톱 Chrome User-Agent 문자열과 자주 가는 사이트 바로가기.
 */
object WebUrlUtils {

    const val GOOGLE_SEARCH_PREFIX = "https://www.google.com/search?q="

    /** 최신 Chrome Android User-Agent (모바일 모드). */
    const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Mobile Safari/537.36"

    /** 최신 Desktop Chrome User-Agent (데스크톱 모드). */
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"

    /** 데스크톱 Linux Chrome User-Agent (참고용 상수). */
    const val DESKTOP_LINUX_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.0.0 Safari/537.36"

    data class Shortcut(val label: String, val url: String)

    /** 웹 탐색 바의 원탭 바로가기 칩. */
    val SHORTCUTS: List<Shortcut> = listOf(
        Shortcut("CNN", "https://edition.cnn.com/"),
        Shortcut("BBC", "https://www.bbc.com/news"),
        Shortcut("YouTube", "https://m.youtube.com/"),
        Shortcut("Google", "https://www.google.com/"),
        Shortcut("Naver", "https://m.naver.com/")
    )

    fun userAgent(desktop: Boolean): String =
        if (desktop) DESKTOP_USER_AGENT else MOBILE_USER_AGENT

    fun isHttpUrl(url: String): Boolean {
        val l = url.trim().lowercase()
        return l.startsWith("http://") || l.startsWith("https://")
    }

    /** WebView 내부에서 그대로 로드해도 되는 URL (about:blank, data:, blob: 등). */
    fun isInternalUrl(url: String): Boolean {
        val l = url.trim().lowercase()
        return l.startsWith("about:") || l.startsWith("data:") || l.startsWith("blob:")
    }

    /** Google 검색 URL 생성 (UTF-8 URL 인코딩). */
    fun searchUrl(query: String): String =
        GOOGLE_SEARCH_PREFIX + URLEncoder.encode(query.trim(), "UTF-8")

    /** `scheme://` 형태 또는 알려진 앱 스킴(`tel:`, `mailto:` 등)의 스킴을 소문자로 꺼낸다. 없으면 null. */
    fun schemeOf(url: String): String? {
        val u = url.trim()
        SCHEME_WITH_SLASHES.find(u)?.let { return it.groupValues[1].lowercase() }
        KNOWN_APP_SCHEME.find(u)?.let { return it.groupValues[1].lowercase() }
        return null
    }

    /**
     * 주소창 입력을 실제로 이동할 URL 로 정규화한다.
     * - 빈 입력 → ""
     * - http/https → 그대로
     * - intent:// · market:// · tel: · mailto: 등 앱 스킴 → 그대로 (shouldOverrideUrlLoading 스킴 필터가 처리)
     * - 공백 포함 · 점 없는 단어 · 숫자 소수("3.5") · 이메일 등 → Google 검색
     * - 도메인/URL 처럼 보이면 → `https://` 보정
     */
    fun normalizeAddressInput(raw: String): String {
        val input = raw.trim()
        if (input.isEmpty()) return ""
        if (isHttpUrl(input)) return input
        if (schemeOf(input) != null) return input
        if (looksLikeSearchQuery(input)) return searchUrl(input)
        return "https://$input"
    }

    /** 입력이 URL 이 아니라 검색어인지 판별한다. */
    fun looksLikeSearchQuery(input: String): Boolean {
        val s = input.trim()
        if (s.isEmpty()) return false
        if (s.any { it.isWhitespace() }) return true
        if (s.startsWith("/") || s.startsWith("?")) return true
        if (s.contains("@")) return true
        if (s.startsWith(".") || s.endsWith(".")) return true

        val authority = s.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return true
        val hostOnly = authority.substringBefore(':')
        if (hostOnly.isEmpty()) return true
        if (hostOnly.equals("localhost", ignoreCase = true)) return false
        if (isIpv4(hostOnly)) return false
        if (!hostOnly.contains('.')) return true

        val labels = hostOnly.split('.')
        if (labels.any { it.isEmpty() || !it.all { c -> c.isLetterOrDigit() || c == '-' } }) return true
        val tld = labels.last()
        // TLD 는 2글자 이상 + 최소한 영문자(유니코드 문자 포함) 하나. "3.5" 같은 숫자 소수는 검색어로 보낸다.
        return !(tld.length >= 2 && tld.any { it.isLetter() } && tld.all { it.isLetterOrDigit() || it == '-' })
    }

    /**
     * shouldOverrideUrlLoading 에서 WebView 에 실제로 로드할 URL 을 결정한다.
     * 반환값이 null 이면 로드를 차단(ERR_UNKNOWN_URL_SCHEME 방지).
     * - http/https → 그대로
     * - about:/data:/blob: → 그대로 (내부 URL)
     * - intent:// → browser_fallback_url 이 http/https 이면 그 URL, 아니면 null
     * - market://, tel:, mailto:, javascript:, file:, content:// 등 → null (차단)
     */
    fun resolveNavigationUrl(url: String?): String? {
        val u = url?.trim().orEmpty()
        if (u.isEmpty()) return null
        if (isHttpUrl(u)) return u
        if (isInternalUrl(u)) return u
        if (u.lowercase().startsWith("intent:")) return extractIntentFallbackUrl(u)
        return null
    }

    /**
     * `intent://...#Intent;...;S.browser_fallback_url=<encoded>;end` 또는
     * `intent://...?browser_fallback_url=<encoded>` 에서 http/https 대체 URL 을 꺼낸다.
     */
    fun extractIntentFallbackUrl(intentUrl: String): String? {
        val u = intentUrl.trim()
        if (!u.lowercase().startsWith("intent:")) return null

        // 1) 쿼리 파라미터: ?browser_fallback_url=...
        val query = u.substringAfter('?', "").substringBefore('#')
        if (query.isNotEmpty()) {
            for (pair in query.split('&')) {
                val key = pair.substringBefore('=')
                if (key == "browser_fallback_url") {
                    decodeHttpUrl(pair.substringAfter('=', ""))?.let { return it }
                }
            }
        }

        // 2) #Intent;...;S.browser_fallback_url=<encoded>;end
        val fragment = u.substringAfter('#', "")
        if (fragment.isNotEmpty()) {
            for (part in fragment.split(';')) {
                val p = part.trim()
                val value = when {
                    p.startsWith("S.browser_fallback_url=") -> p.substringAfter('=')
                    p.startsWith("browser_fallback_url=") -> p.substringAfter('=')
                    else -> null
                }
                if (value != null) decodeHttpUrl(value)?.let { return it }
            }
        }
        return null
    }

    private fun decodeHttpUrl(value: String): String? {
        val raw = value.trim()
        if (raw.isEmpty()) return null
        // URLDecoder 는 '+' 를 공백으로 바꾸므로 퍼센트 인코딩만 해제한다.
        val decoded = try {
            URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            raw
        }
        return decoded.trim().takeIf { isHttpUrl(it) }
    }

    private fun isIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && p.toInt() in 0..255
        }
    }

    private val SCHEME_WITH_SLASHES = Regex("^([a-zA-Z][a-zA-Z0-9+.\\-]*)://")
    private val KNOWN_APP_SCHEME = Regex(
        "^(tel|mailto|sms|smsto|mms|geo|magnet|market|intent|javascript|file|content|whatsapp|tg|kakaolink|line):",
        RegexOption.IGNORE_CASE
    )
}
