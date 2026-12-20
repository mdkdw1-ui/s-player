package com.mdkdw1.splayer

import java.net.URI
import java.util.Locale

/**
 * v0.9.5: 미디어 스트림 감지 시점의 페이지 정보.
 * - [streamUrl] : 감지된 스트림 URL (이 컨텍스트가 어느 스트림에 대한 것인지 매칭용)
 * - [pageUrl]   : 스트림을 요청한 원본 페이지 URL (Referer/Origin 계산용)
 * - [userAgent] : 감지 당시 WebView 의 User-Agent
 */
data class StreamRequestContext(
    val streamUrl: String? = null,
    val pageUrl: String? = null,
    val userAgent: String? = null
)

/**
 * v0.9.5: ExoPlayer(DefaultHttpDataSource) 로 HLS/MP4 스트림을 요청할 때 WebView 와 같은
 * `Referer` · `Origin` · `User-Agent` · `Cookie` 헤더를 붙이기 위한 순수 Kotlin 유틸.
 *
 * `c.surrit.com` 같은 스트림 CDN 은 Referer/UA 가 없으면 403(ERROR_CODE_IO_BAD_HTTP_STATUS)을
 * 돌려주는 경우가 있어, WebView 가 감지한 페이지 URL 과 UA 를 그대로 전달한다.
 * Android 의존성 없음 → JVM 단위 테스트 대상.
 */
object StreamHeaderPolicy {

    const val HEADER_USER_AGENT = "User-Agent"
    const val HEADER_REFERER = "Referer"
    const val HEADER_ORIGIN = "Origin"
    const val HEADER_COOKIE = "Cookie"

    private val HTTP_SCHEME = Regex("^(https?)://", RegexOption.IGNORE_CASE)
    private val HOST_PORT = Regex("^(https?)://([^/?#\\s]+)", RegexOption.IGNORE_CASE)

    /**
     * HTTP 헤더 값에 들어갈 수 없는 CR/LF 를 제거한다(헤더 주입 방지).
     * 공백만 남으면 null.
     */
    fun sanitizeHeaderValue(value: String?): String? {
        if (value == null) return null
        val cleaned = value.replace('\r', ' ').replace('\n', ' ').trim()
        return cleaned.ifEmpty { null }
    }

    /** 원본 페이지 URL 이 http/https 면 그대로 Referer 로 쓴다(없거나 비정상이면 null). */
    fun refererFor(pageUrl: String?): String? {
        val raw = sanitizeHeaderValue(pageUrl) ?: return null
        if (!HTTP_SCHEME.containsMatchIn(raw)) return null
        // 공백이 있으면 URI 파싱이 실패하므로 헤더로 보내지 않는다.
        return try {
            val uri = URI(raw)
            if (uri.scheme != null && !uri.host.isNullOrBlank()) raw else null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 페이지 URL 에서 Origin(`scheme://host[:port]`) 을 만든다.
     * 기본 포트(80/443)는 생략하고, 잘못된 URL 이면 null.
     */
    fun originFor(pageUrl: String?): String? {
        val raw = sanitizeHeaderValue(pageUrl) ?: return null
        if (!HTTP_SCHEME.containsMatchIn(raw)) return null
        try {
            val uri = URI(raw)
            val scheme = uri.scheme?.lowercase(Locale.US)
            val host = uri.host
            if (!scheme.isNullOrBlank() && !host.isNullOrBlank()) {
                val lowerHost = host.lowercase(Locale.US)
                val port = uri.port
                val defaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
                return if (port > 0 && !defaultPort) "$scheme://$lowerHost:$port" else "$scheme://$lowerHost"
            }
        } catch (_: Exception) {
            // 공백·한글 등으로 URI 파싱 실패 시 문자열 폴백
        }
        val m = HOST_PORT.find(raw) ?: return null
        val scheme = m.groupValues[1].lowercase(Locale.US)
        var authority = m.groupValues[2]
        authority = authority.substringAfterLast('@')          // userinfo 제거
        val host: String
        val port: Int
        if (authority.startsWith("[")) {
            // IPv6 literal [::1]:8080
            val close = authority.indexOf(']')
            if (close < 0) return null
            host = authority.substring(0, close + 1)
            port = authority.substring(close + 1).removePrefix(":").toIntOrNull() ?: -1
        } else {
            val idx = authority.lastIndexOf(':')
            if (idx >= 0 && authority.indexOf(':') == idx) {
                host = authority.substring(0, idx)
                port = authority.substring(idx + 1).toIntOrNull() ?: -1
            } else {
                host = authority
                port = -1
            }
        }
        if (host.isBlank()) return null
        val lowerHost = host.lowercase(Locale.US)
        val defaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
        return if (port > 0 && !defaultPort) "$scheme://$lowerHost:$port" else "$scheme://$lowerHost"
    }

    /**
     * HttpDataSource 로 보낼 헤더 맵을 만든다. 값이 없는 항목은 넣지 않는다.
     * 순서: User-Agent → Referer → Origin → Cookie.
     */
    fun buildHeaders(pageUrl: String?, userAgent: String?, cookie: String?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        sanitizeHeaderValue(userAgent)?.let { out[HEADER_USER_AGENT] = it }
        refererFor(pageUrl)?.let { out[HEADER_REFERER] = it }
        originFor(pageUrl)?.let { out[HEADER_ORIGIN] = it }
        sanitizeHeaderValue(cookie)?.let { out[HEADER_COOKIE] = it }
        return out
    }

    /**
     * `DefaultHttpDataSource.Factory.setDefaultRequestProperties` 에 넘길 맵.
     * User-Agent 는 `setUserAgent` 로 따로 지정하므로 여기서는 제외한다.
     */
    fun dataSourceProperties(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { !it.equals(HEADER_USER_AGENT, ignoreCase = true) }

    /** 헤더 맵의 User-Agent 를 꺼내고, 없으면 [fallback] 을 정리해 돌려준다. */
    fun userAgentOf(headers: Map<String, String>, fallback: String? = null): String? =
        headers.entries.firstOrNull { it.key.equals(HEADER_USER_AGENT, ignoreCase = true) }?.value
            ?: sanitizeHeaderValue(fallback)

    /** 비디오/분리 오디오 URL 의 쿠키를 합쳐 하나의 Cookie 헤더 값으로 만든다(중복 제거). */
    fun mergeCookies(vararg cookies: String?): String? {
        val parts = cookies
            .mapNotNull { sanitizeHeaderValue(it) }
            .flatMap { it.split(';') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        return if (parts.isEmpty()) null else parts.joinToString("; ")
    }

    /**
     * ExoPlayer 에 붙일 최종 요청 정보(순수 계산).
     * [active] 가 false 면(컨텍스트가 다른 스트림의 것) 페이지 정보는 버리고 UA 만 기본값으로 채운다.
     */
    fun headersFor(
        context: StreamRequestContext,
        isContextForCurrentStream: Boolean,
        cookie: String?,
        fallbackUserAgent: String
    ): Map<String, String> {
        val pageUrl = if (isContextForCurrentStream) context.pageUrl else null
        val ua = (if (isContextForCurrentStream) context.userAgent else null)?.takeIf { it.isNotBlank() } ?: fallbackUserAgent
        return buildHeaders(pageUrl, ua, cookie)
    }
}
