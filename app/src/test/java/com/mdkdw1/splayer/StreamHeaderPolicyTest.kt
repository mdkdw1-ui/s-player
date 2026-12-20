package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.5: ExoPlayer 스트림 요청 헤더(Referer/Origin/User-Agent/Cookie) 생성 순수 로직 테스트.
 */
class StreamHeaderPolicyTest {

    @Test
    fun refererFor_returnsPageUrlForHttpOnly() {
        val page = "https://missav01.com/ko/dldss-597"
        assertEquals(page, StreamHeaderPolicy.refererFor(page))
        assertEquals("http://example.com/a?b=1", StreamHeaderPolicy.refererFor("http://example.com/a?b=1"))
        assertNull(StreamHeaderPolicy.refererFor(null))
        assertNull(StreamHeaderPolicy.refererFor(""))
        assertNull(StreamHeaderPolicy.refererFor("   "))
        assertNull(StreamHeaderPolicy.refererFor("about:blank"))
        assertNull(StreamHeaderPolicy.refererFor("data:text/html,hi"))
        assertNull(StreamHeaderPolicy.refererFor("javascript:void(0)"))
        assertNull(StreamHeaderPolicy.refererFor("https://bad url with spaces/x"))
        assertNull(StreamHeaderPolicy.refererFor("https://example.com/\r\nInjected: 1"))
    }

    @Test
    fun originFor_extractsSchemeHostAndNonDefaultPort() {
        assertEquals("https://missav01.com", StreamHeaderPolicy.originFor("https://missav01.com/ko/dldss-597"))
        assertEquals("https://c.surrit.com", StreamHeaderPolicy.originFor("https://c.surrit.com/abc/playlist.m3u8?token=1"))
        assertEquals("http://example.com:8080", StreamHeaderPolicy.originFor("http://example.com:8080/path"))
        assertEquals("https://example.com", StreamHeaderPolicy.originFor("https://example.com:443/path"))
        assertEquals("http://example.com", StreamHeaderPolicy.originFor("http://example.com:80/path"))
        assertEquals("https://example.com", StreamHeaderPolicy.originFor("HTTPS://Example.COM/Path"))
        // userinfo 제거
        assertEquals("https://example.com", StreamHeaderPolicy.originFor("https://user:pass@example.com/x"))
        // 공백/한글 등 URI 파싱 실패 시 문자열 폴백
        assertEquals("https://example.com", StreamHeaderPolicy.originFor("https://example.com/한글 경로"))
        assertNull(StreamHeaderPolicy.originFor(null))
        assertNull(StreamHeaderPolicy.originFor(""))
        assertNull(StreamHeaderPolicy.originFor("about:blank"))
        assertNull(StreamHeaderPolicy.originFor("file:///sdcard/a.mp4"))
    }

    @Test
    fun buildHeaders_includesAllPresentHeaders_andSkipsBlank() {
        val headers = StreamHeaderPolicy.buildHeaders(
            pageUrl = "https://missav01.com/ko/dldss-597",
            userAgent = "Mozilla/5.0 TestUA",
            cookie = "a=1; b=2"
        )
        assertEquals("Mozilla/5.0 TestUA", headers["User-Agent"])
        assertEquals("https://missav01.com/ko/dldss-597", headers["Referer"])
        assertEquals("https://missav01.com", headers["Origin"])
        assertEquals("a=1; b=2", headers["Cookie"])
        assertEquals(4, headers.size)

        // 값이 없는 항목은 생략
        val onlyUa = StreamHeaderPolicy.buildHeaders(null, "UA", null)
        assertEquals(mapOf("User-Agent" to "UA"), onlyUa)

        // CR/LF 는 공백으로 치환되어 헤더 주입 불가
        val sanitized = StreamHeaderPolicy.buildHeaders(null, "UA\r\nX-Evil: 1", "a=1\nb=2")
        assertEquals("UA  X-Evil: 1", sanitized["User-Agent"])
        assertEquals("a=1 b=2", sanitized["Cookie"])
        assertFalse(sanitized.keys.any { it.contains("Evil") })
    }

    @Test
    fun dataSourceProperties_excludesUserAgent_whichIsSetSeparately() {
        val headers = StreamHeaderPolicy.buildHeaders("https://site.com/p", "WebUA", "c=1")
        val props = StreamHeaderPolicy.dataSourceProperties(headers)
        assertFalse(props.containsKey("User-Agent"))
        assertEquals("https://site.com/p", props["Referer"])
        assertEquals("https://site.com", props["Origin"])
        assertEquals("c=1", props["Cookie"])
        assertEquals("WebUA", StreamHeaderPolicy.userAgentOf(headers))
        assertEquals("fallback", StreamHeaderPolicy.userAgentOf(emptyMap(), "fallback"))
        assertNull(StreamHeaderPolicy.userAgentOf(emptyMap(), null))
    }

    @Test
    fun mergeCookies_deduplicatesAndNormalizes() {
        assertEquals("a=1; b=2", StreamHeaderPolicy.mergeCookies("a=1; b=2", null))
        assertEquals("a=1; b=2; c=3", StreamHeaderPolicy.mergeCookies("a=1; b=2", "b=2; c=3"))
        assertEquals("a=1", StreamHeaderPolicy.mergeCookies("  ", "a=1", ""))
        assertNull(StreamHeaderPolicy.mergeCookies(null, null, "   "))
    }

    @Test
    fun headersFor_usesPageContextOnlyForMatchingStream_andAlwaysProvidesUserAgent() {
        val ctx = StreamRequestContext(
            streamUrl = "https://c.surrit.com/x/playlist.m3u8",
            pageUrl = "https://missav01.com/ko/dldss-597",
            userAgent = "WebViewUA"
        )
        val matched = StreamHeaderPolicy.headersFor(ctx, isContextForCurrentStream = true, cookie = "s=1", fallbackUserAgent = "FallbackUA")
        assertEquals("WebViewUA", matched["User-Agent"])
        assertEquals("https://missav01.com/ko/dldss-597", matched["Referer"])
        assertEquals("https://missav01.com", matched["Origin"])
        assertEquals("s=1", matched["Cookie"])

        // 다른 스트림 컨텍스트라면 Referer/Origin 은 붙이지 않고 UA 는 기본값으로 채운다
        val other = StreamHeaderPolicy.headersFor(ctx, isContextForCurrentStream = false, cookie = null, fallbackUserAgent = "FallbackUA")
        assertEquals("FallbackUA", other["User-Agent"])
        assertFalse(other.containsKey("Referer"))
        assertFalse(other.containsKey("Origin"))
        assertFalse(other.containsKey("Cookie"))

        // 컨텍스트에 UA 가 없어도 기본 UA 를 보낸다
        val noUaCtx = StreamRequestContext(streamUrl = "https://a.com/x.m3u8", pageUrl = null, userAgent = null)
        val h = StreamHeaderPolicy.headersFor(noUaCtx, isContextForCurrentStream = true, cookie = null, fallbackUserAgent = "FallbackUA")
        assertEquals("FallbackUA", h["User-Agent"])
        assertFalse(h.containsKey("Referer"))
        assertFalse(h.containsKey("Origin"))
    }

    @Test
    fun streamRequestContext_defaultsAreEmpty() {
        val ctx = StreamRequestContext()
        assertNull(ctx.streamUrl)
        assertNull(ctx.pageUrl)
        assertNull(ctx.userAgent)
        assertTrue(StreamHeaderPolicy.buildHeaders(ctx.pageUrl, ctx.userAgent, null).isEmpty())
    }
}
