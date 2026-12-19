package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.8.6 앱 내 웹 브라우저 강화용 순수 Kotlin URL 유틸 테스트.
 * - 주소창 입력 정규화 (URL vs 검색어)
 * - intent:// browser_fallback_url 파싱
 * - 비-HTTP 스킴 필터링 (ERR_UNKNOWN_URL_SCHEME 방지)
 * - 모바일/데스크톱 UA 및 바로가기 칩
 */
class WebUrlUtilsTest {

    // ===== 주소창 입력 정규화 =====

    @Test
    fun normalize_bareDomain_getsHttpsPrefix() {
        assertEquals("https://cnn.com", WebUrlUtils.normalizeAddressInput("cnn.com"))
        assertEquals("https://www.bbc.com/news", WebUrlUtils.normalizeAddressInput("www.bbc.com/news"))
        assertEquals("https://m.youtube.com/watch?v=abc123", WebUrlUtils.normalizeAddressInput("m.youtube.com/watch?v=abc123"))
        assertEquals("https://naver.com:8080/a", WebUrlUtils.normalizeAddressInput("naver.com:8080/a"))
    }

    @Test
    fun normalize_trimsWhitespaceAroundUrl() {
        assertEquals("https://cnn.com", WebUrlUtils.normalizeAddressInput("   cnn.com   "))
    }

    @Test
    fun normalize_existingHttpOrHttps_unchanged() {
        assertEquals("https://edition.cnn.com/", WebUrlUtils.normalizeAddressInput("https://edition.cnn.com/"))
        assertEquals("http://example.com/a?b=1#c", WebUrlUtils.normalizeAddressInput("http://example.com/a?b=1#c"))
    }

    @Test
    fun normalize_blankInput_returnsEmpty() {
        assertEquals("", WebUrlUtils.normalizeAddressInput(""))
        assertEquals("", WebUrlUtils.normalizeAddressInput("   \t "))
    }

    @Test
    fun normalize_plainWord_becomesGoogleSearch() {
        val out = WebUrlUtils.normalizeAddressInput("cnn")
        assertTrue(out.startsWith(WebUrlUtils.GOOGLE_SEARCH_PREFIX))
        assertTrue(out.endsWith("q=cnn"))
    }

    @Test
    fun normalize_sentenceWithSpaces_becomesGoogleSearch() {
        val out = WebUrlUtils.normalizeAddressInput("breaking news cnn")
        assertTrue(out.startsWith(WebUrlUtils.GOOGLE_SEARCH_PREFIX))
        assertTrue(out.contains("breaking+news+cnn") || out.contains("breaking%20news%20cnn"))
        assertFalse(out.contains(" "))
    }

    @Test
    fun normalize_koreanQuery_isUrlEncoded() {
        val out = WebUrlUtils.normalizeAddressInput("오늘 뉴스")
        assertTrue(out.startsWith(WebUrlUtils.GOOGLE_SEARCH_PREFIX))
        assertFalse(out.contains(" "))
        assertTrue(out.contains("%"))
    }

    @Test
    fun normalize_decimalNumber_isTreatedAsSearch() {
        assertTrue(WebUrlUtils.normalizeAddressInput("3.5").startsWith(WebUrlUtils.GOOGLE_SEARCH_PREFIX))
        assertTrue(WebUrlUtils.normalizeAddressInput("1.2.3").startsWith(WebUrlUtils.GOOGLE_SEARCH_PREFIX))
    }

    @Test
    fun normalize_email_becomesSearch() {
        assertTrue(WebUrlUtils.normalizeAddressInput("someone@example.com").startsWith(WebUrlUtils.GOOGLE_SEARCH_PREFIX))
    }

    @Test
    fun normalize_ipv4AndLocalhost_areTreatedAsUrls() {
        assertEquals("https://192.168.0.1:8080", WebUrlUtils.normalizeAddressInput("192.168.0.1:8080"))
        assertEquals("https://192.168.0.1", WebUrlUtils.normalizeAddressInput("192.168.0.1"))
        assertEquals("https://localhost:8080", WebUrlUtils.normalizeAddressInput("localhost:8080"))
    }

    @Test
    fun normalize_appSchemes_passThroughUntouched() {
        val intent = "intent://www.youtube.com/watch?v=abc#Intent;scheme=https;end"
        assertEquals(intent, WebUrlUtils.normalizeAddressInput(intent))
        assertEquals("mailto:test@example.com", WebUrlUtils.normalizeAddressInput("mailto:test@example.com"))
        assertEquals("tel:+821012345678", WebUrlUtils.normalizeAddressInput("tel:+821012345678"))
        assertEquals("market://details?id=com.example", WebUrlUtils.normalizeAddressInput("market://details?id=com.example"))
    }

    @Test
    fun looksLikeSearchQuery_cases() {
        assertTrue(WebUrlUtils.looksLikeSearchQuery("hello world"))
        assertTrue(WebUrlUtils.looksLikeSearchQuery("cnn"))
        assertTrue(WebUrlUtils.looksLikeSearchQuery("3.5"))
        assertTrue(WebUrlUtils.looksLikeSearchQuery("/some/path"))
        assertTrue(WebUrlUtils.looksLikeSearchQuery("?q=1"))
        assertFalse(WebUrlUtils.looksLikeSearchQuery("cnn.com"))
        assertFalse(WebUrlUtils.looksLikeSearchQuery("edition.cnn.com/2026/12/19"))
        assertFalse(WebUrlUtils.looksLikeSearchQuery("localhost:8080"))
        assertFalse(WebUrlUtils.looksLikeSearchQuery("10.0.0.7"))
        assertFalse(WebUrlUtils.looksLikeSearchQuery("  "))
    }

    @Test
    fun searchUrl_trimsAndEncodes() {
        val u = WebUrlUtils.searchUrl("  CNN 속보 ")
        assertTrue(u.startsWith(WebUrlUtils.GOOGLE_SEARCH_PREFIX))
        assertFalse(u.contains(" "))
    }

    // ===== 스킴 필터링 =====

    @Test
    fun resolveNavigationUrl_allowsHttpHttps() {
        assertEquals("https://cnn.com/", WebUrlUtils.resolveNavigationUrl("https://cnn.com/"))
        assertEquals("http://example.com/x", WebUrlUtils.resolveNavigationUrl("http://example.com/x"))
    }

    @Test
    fun resolveNavigationUrl_allowsInternalSchemes() {
        assertEquals("about:blank", WebUrlUtils.resolveNavigationUrl("about:blank"))
        assertEquals("data:text/html,<h1>hi</h1>", WebUrlUtils.resolveNavigationUrl("data:text/html,<h1>hi</h1>"))
        assertEquals("blob:https://example.com/uuid", WebUrlUtils.resolveNavigationUrl("blob:https://example.com/uuid"))
    }

    @Test
    fun resolveNavigationUrl_blocksNonHttpAppSchemes() {
        assertNull(WebUrlUtils.resolveNavigationUrl("market://details?id=com.example"))
        assertNull(WebUrlUtils.resolveNavigationUrl("tel:+821012345678"))
        assertNull(WebUrlUtils.resolveNavigationUrl("mailto:test@example.com"))
        assertNull(WebUrlUtils.resolveNavigationUrl("sms:12345"))
        assertNull(WebUrlUtils.resolveNavigationUrl("javascript:alert(1)"))
        assertNull(WebUrlUtils.resolveNavigationUrl("file:///etc/passwd"))
        assertNull(WebUrlUtils.resolveNavigationUrl("content://media/external/video/1"))
        assertNull(WebUrlUtils.resolveNavigationUrl("ftp://example.com/file"))
        assertNull(WebUrlUtils.resolveNavigationUrl("whatsapp://send?text=hi"))
    }

    @Test
    fun resolveNavigationUrl_nullOrBlank_returnsNull() {
        assertNull(WebUrlUtils.resolveNavigationUrl(null))
        assertNull(WebUrlUtils.resolveNavigationUrl(""))
        assertNull(WebUrlUtils.resolveNavigationUrl("   "))
    }

    @Test
    fun resolveNavigationUrl_intentWithoutFallback_isBlocked() {
        val intent = "intent://www.youtube.com/watch?v=abc#Intent;scheme=https;package=com.google.android.youtube;end"
        assertNull(WebUrlUtils.resolveNavigationUrl(intent))
    }

    @Test
    fun resolveNavigationUrl_intentUsesFragmentFallback() {
        val intent = "intent://www.youtube.com/watch?v=abc#Intent;scheme=https;" +
            "package=com.google.android.youtube;" +
            "S.browser_fallback_url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3Dabc;end"
        assertEquals("https://www.youtube.com/watch?v=abc", WebUrlUtils.resolveNavigationUrl(intent))
    }

    @Test
    fun resolveNavigationUrl_intentUsesQueryFallback() {
        val intent = "intent://open/?browser_fallback_url=https%3A%2F%2Fexample.com%2Fpage&scheme=https#Intent;end"
        assertEquals("https://example.com/page", WebUrlUtils.resolveNavigationUrl(intent))
    }

    @Test
    fun resolveNavigationUrl_intentNonHttpFallback_isBlocked() {
        val intent = "intent://x/#Intent;S.browser_fallback_url=javascript%3Aalert%281%29;end"
        assertNull(WebUrlUtils.resolveNavigationUrl(intent))
        val marketFallback = "intent://x/#Intent;S.browser_fallback_url=market%3A%2F%2Fdetails%3Fid%3Dcom.example;end"
        assertNull(WebUrlUtils.resolveNavigationUrl(marketFallback))
    }

    // ===== intent:// fallback 파싱 =====

    @Test
    fun extractIntentFallbackUrl_decodesFragmentExtra() {
        val intent = "intent://example.com/a?x=1#Intent;scheme=https;package=com.android.chrome;" +
            "S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fa%3Fx%3D1%26y%3D2;end"
        assertEquals("https://example.com/a?x=1&y=2", WebUrlUtils.extractIntentFallbackUrl(intent))
    }

    @Test
    fun extractIntentFallbackUrl_allowsHttpFallback() {
        val intent = "intent:#Intent;S.browser_fallback_url=http%3A%2F%2Fexample.com%2F;end"
        assertEquals("http://example.com/", WebUrlUtils.extractIntentFallbackUrl(intent))
    }

    @Test
    fun extractIntentFallbackUrl_nonIntent_returnsNull() {
        assertNull(WebUrlUtils.extractIntentFallbackUrl("https://example.com/?browser_fallback_url=https%3A%2F%2Fx.com"))
        assertNull(WebUrlUtils.extractIntentFallbackUrl(""))
    }

    @Test
    fun extractIntentFallbackUrl_malformedEncoding_doesNotCrash() {
        val intent = "intent://x/#Intent;S.browser_fallback_url=https%3A%2F%2Fexa%ZZmple.com;end"
        // 예외 없이 null 또는 http(s) 문자열 반환
        val out = WebUrlUtils.extractIntentFallbackUrl(intent)
        if (out != null) assertTrue(WebUrlUtils.isHttpUrl(out))
    }

    // ===== UA / 바로가기 =====

    @Test
    fun userAgents_mobileAndDesktop() {
        assertTrue(WebUrlUtils.MOBILE_USER_AGENT.contains("Android"))
        assertTrue(WebUrlUtils.MOBILE_USER_AGENT.contains("Mobile"))
        assertTrue(WebUrlUtils.MOBILE_USER_AGENT.contains("Chrome/"))
        assertTrue(WebUrlUtils.DESKTOP_USER_AGENT.contains("Windows NT"))
        assertTrue(WebUrlUtils.DESKTOP_USER_AGENT.contains("Chrome/"))
        assertFalse(WebUrlUtils.DESKTOP_USER_AGENT.contains("Mobile"))
        assertTrue(WebUrlUtils.DESKTOP_LINUX_USER_AGENT.contains("Linux"))
        assertEquals(WebUrlUtils.MOBILE_USER_AGENT, WebUrlUtils.userAgent(false))
        assertEquals(WebUrlUtils.DESKTOP_USER_AGENT, WebUrlUtils.userAgent(true))
    }

    @Test
    fun shortcuts_includeCnnBbcYoutubeWithHttpUrls() {
        val labels = WebUrlUtils.SHORTCUTS.map { it.label }
        assertTrue(labels.contains("CNN"))
        assertTrue(labels.contains("BBC"))
        assertTrue(labels.contains("YouTube"))
        for (s in WebUrlUtils.SHORTCUTS) {
            assertNotNull(s.label)
            assertTrue("bad shortcut url: ${s.url}", WebUrlUtils.isHttpUrl(s.url))
            assertEquals(s.url, WebUrlUtils.normalizeAddressInput(s.url))
        }
    }

    @Test
    fun isHttpUrl_andIsInternalUrl() {
        assertTrue(WebUrlUtils.isHttpUrl(" HTTPS://example.com "))
        assertFalse(WebUrlUtils.isHttpUrl("ftp://example.com"))
        assertFalse(WebUrlUtils.isHttpUrl("example.com"))
        assertTrue(WebUrlUtils.isInternalUrl("about:blank"))
        assertTrue(WebUrlUtils.isInternalUrl("data:text/html,x"))
        assertTrue(WebUrlUtils.isInternalUrl("blob:https://a"))
        assertFalse(WebUrlUtils.isInternalUrl("https://example.com"))
        assertFalse(WebUrlUtils.isInternalUrl("javascript:alert(1)"))
    }

    @Test
    fun schemeOf_detectsSchemes() {
        assertEquals("https", WebUrlUtils.schemeOf("https://a.com"))
        assertEquals("intent", WebUrlUtils.schemeOf("intent://a#Intent;end"))
        assertEquals("market", WebUrlUtils.schemeOf("market://details?id=1"))
        assertEquals("tel", WebUrlUtils.schemeOf("tel:+8210"))
        assertEquals("mailto", WebUrlUtils.schemeOf("MAILTO:a@b.com"))
        assertNull(WebUrlUtils.schemeOf("localhost:8080"))
        assertNull(WebUrlUtils.schemeOf("cnn.com"))
    }
}
