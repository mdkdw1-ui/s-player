package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.9: Microsoft Edge 번역 정책/프로토콜 순수 로직 테스트.
 */
class EdgeTranslationPolicyTest {

    @Test
    fun timeouts_areShortForLiveSubtitles() {
        assertEquals(2_500L, EdgeTranslationPolicy.CONNECT_TIMEOUT_MS)
        assertEquals(3_500L, EdgeTranslationPolicy.READ_TIMEOUT_MS)
        assertEquals(4_500L, EdgeTranslationPolicy.CALL_TIMEOUT_MS)
    }

    @Test
    fun circuitDefaults_thresholdTwoAndCooldownIn180to300Seconds() {
        assertEquals(2, EdgeTranslationPolicy.FAILURE_THRESHOLD)
        assertTrue(EdgeTranslationPolicy.DEFAULT_COOLDOWN_MS >= 180_000L)
        assertTrue(EdgeTranslationPolicy.DEFAULT_COOLDOWN_MS <= 300_000L)
        assertTrue(EdgeTranslationPolicy.DEFAULT_COOLDOWN_MS >= EdgeTranslationPolicy.COOLDOWN_MIN_MS)
        assertTrue(EdgeTranslationPolicy.DEFAULT_COOLDOWN_MS <= EdgeTranslationPolicy.COOLDOWN_MAX_MS)
    }

    @Test
    fun mapsLanguageCodesToEdgeCodes() {
        assertEquals("zh-Hans", EdgeTranslationPolicy.code("zh"))
        assertEquals("zh-Hans", EdgeTranslationPolicy.code("zh-CN"))
        assertEquals("ja", EdgeTranslationPolicy.code("ja"))
        assertEquals("en", EdgeTranslationPolicy.code("en"))
        assertEquals("ko", EdgeTranslationPolicy.code("ko"))
        assertEquals("es", EdgeTranslationPolicy.code("es"))
        assertEquals("", EdgeTranslationPolicy.code("auto"))
        assertEquals("", EdgeTranslationPolicy.code(""))
    }

    @Test
    fun canUseEdge_rejectsAutoAndSameLanguage() {
        assertTrue(EdgeTranslationPolicy.canUseEdge("ja", "ko"))
        assertTrue(EdgeTranslationPolicy.canUseEdge("zh", "ko"))
        assertTrue(EdgeTranslationPolicy.canUseEdge("en", "ko"))
        assertFalse("auto 는 Google 로 넘긴다", EdgeTranslationPolicy.canUseEdge("auto", "ko"))
        assertFalse(EdgeTranslationPolicy.canUseEdge("", "ko"))
        assertFalse(EdgeTranslationPolicy.canUseEdge("ko", "ko"))
        assertFalse(EdgeTranslationPolicy.canUseEdge("ja", "ja"))
    }

    @Test
    fun failureStatuses_cover429And5xxAnd408() {
        assertTrue(EdgeTranslationPolicy.isFailureStatus(429))
        assertTrue(EdgeTranslationPolicy.isFailureStatus(408))
        assertTrue(EdgeTranslationPolicy.isFailureStatus(500))
        assertTrue(EdgeTranslationPolicy.isFailureStatus(503))
        assertFalse(EdgeTranslationPolicy.isFailureStatus(400))
        assertFalse(EdgeTranslationPolicy.isFailureStatus(200))
    }

    @Test
    fun validatesTranslationText() {
        assertTrue(EdgeTranslationPolicy.isValidTranslation("안녕하세요"))
        assertFalse(EdgeTranslationPolicy.isValidTranslation(""))
        assertFalse(EdgeTranslationPolicy.isValidTranslation("   "))
        assertFalse(EdgeTranslationPolicy.isValidTranslation(null))
        assertFalse("HTML 차단 페이지 거부", EdgeTranslationPolicy.isValidTranslation("<html>blocked</html>"))
        assertFalse(EdgeTranslationPolicy.isValidTranslation("x".repeat(EdgeTranslationPolicy.MAX_TRANSLATION_CHARS + 1)))
    }

    @Test
    fun buildUrl_omitsFromForAuto_andIncludesFromOtherwise() {
        assertEquals(
            "https://edge.microsoft.com/translate/translatetext?to=ko",
            EdgeTranslation.buildUrl("", "auto", "ko")
        )
        assertEquals(
            "https://edge.microsoft.com/translate/translatetext?from=zh-Hans&to=ko",
            EdgeTranslation.buildUrl("", "zh", "ko")
        )
        assertEquals(
            "https://edge.microsoft.com/translate/translatetext?from=ja&to=ko",
            EdgeTranslation.buildUrl(EdgeTranslation.DEFAULT_ENDPOINT, "ja", "ko")
        )
        assertEquals(
            "https://example.com/t?x=1&from=en&to=ko",
            EdgeTranslation.buildUrl("https://example.com/t?x=1", "en", "ko")
        )
        assertTrue(EdgeTranslation.buildUrl("example.com/t", "ja", "ko").startsWith("https://example.com/t?"))
    }

    @Test
    fun userAgent_isBrowserLikeAndNonEmpty() {
        assertTrue(EdgeTranslation.USER_AGENT.contains("Mozilla/5.0"))
        assertTrue(EdgeTranslation.USER_AGENT.contains("Edg/"))
    }

    @Test
    fun buildBody_escapesJsonAndRoundTripsThroughParse() {
        assertEquals("[]", EdgeTranslation.buildBody(emptyList()))
        assertEquals("[\"a\",\"b\"]", EdgeTranslation.buildBody(listOf("a", "b")))
        val tricky = listOf("그는 \"안녕\"이라고\n했다", "back\\slash", "tab\there")
        val body = EdgeTranslation.buildBody(tricky)
        assertTrue(body.startsWith("[") && body.endsWith("]"))
        assertTrue(body.contains("\\\"안녕\\\""))
        assertTrue(body.contains("\\n"))
        assertTrue(body.contains("\\\\"))
    }

    @Test
    fun parseResponse_readsTranslationsInOrder() {
        val body = """[{"translations":[{"text":"안녕하세요","to":"ko"}]},{"translations":[{"text":"반갑습니다"}]}]"""
        val parsed = EdgeTranslation.parseResponse(body, 2)
        assertEquals(listOf("안녕하세요", "반갑습니다"), parsed)
    }

    @Test
    fun parseResponse_handlesMissingAndBrokenEntriesAsNull() {
        val body = """[{"translations":[]},{"translations":[{"text":"둘째"}]},{"oops":1}]"""
        val parsed = EdgeTranslation.parseResponse(body, 4)
        assertEquals(4, parsed.size)
        assertNull(parsed[0])
        assertEquals("둘째", parsed[1])
        assertNull(parsed[2])
        assertNull(parsed[3])
        assertTrue(EdgeTranslation.parseResponse("not json", 1).all { it == null })
        assertTrue(EdgeTranslation.parseResponse(null, 2).all { it == null })
        assertTrue(EdgeTranslation.parseResponse("[]", 0).isEmpty())
    }

    @Test
    fun parseResponse_decodesUnicodeEscapes() {
        val body = """[{"translations":[{"text":"\uc548\ub155"}]}]"""
        assertEquals(listOf("안녕"), EdgeTranslation.parseResponse(body, 1))
    }
}
