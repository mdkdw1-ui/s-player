package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.11: 재생 오류 진단·재시도 정책 단위 테스트(JVM).
 */
class PlaybackDiagnosticsTest {

    @Test
    fun http403_isAuthCategory_retryableButNoAutoRetry() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", 403, "Forbidden")
        assertEquals(PlaybackErrorCategory.HTTP_AUTH, d.category)
        assertTrue(d.title.contains("403"))
        assertTrue(d.retryable)
        assertFalse(d.autoRetry)
        assertEquals("HTTP 403", d.badge)
        assertTrue(d.hint.contains("Referer"))
    }

    @Test
    fun http404and410_areNotFound() {
        for (code in listOf(404, 410)) {
            val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", code)
            assertEquals(PlaybackErrorCategory.HTTP_NOT_FOUND, d.category)
            assertTrue(d.title.contains(code.toString()))
            assertTrue(d.retryable)
            assertFalse(d.autoRetry)
        }
    }

    @Test
    fun http408and429_scheduleAutoRetry() {
        for (code in listOf(408, 429)) {
            val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", code)
            assertEquals(PlaybackErrorCategory.HTTP_LIMIT, d.category)
            assertTrue("HTTP $code 는 자동 재시도", d.autoRetry)
            assertTrue(d.retryable)
        }
    }

    @Test
    fun http5xx_isServerError_withAutoRetry() {
        for (code in listOf(500, 502, 503, 504)) {
            val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", code)
            assertEquals(PlaybackErrorCategory.HTTP_SERVER, d.category)
            assertTrue(d.autoRetry)
            assertEquals("HTTP $code", d.badge)
        }
    }

    @Test
    fun http4xxOther_isClientError() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", 418)
        assertEquals(PlaybackErrorCategory.HTTP_CLIENT, d.category)
        assertTrue(d.retryable)
        assertFalse(d.autoRetry)
    }

    @Test
    fun httpCodeTakesPriorityOverErrorCodeName() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_DECODING_FAILED", 403)
        assertEquals(PlaybackErrorCategory.HTTP_AUTH, d.category)
    }

    @Test
    fun networkConnectionFailed_isNetworkWithAutoRetry() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", null)
        assertEquals(PlaybackErrorCategory.NETWORK, d.category)
        assertTrue(d.autoRetry)
        assertTrue(d.retryable)
        assertEquals("IO_NETWORK_CONNECTION_FAILED", d.badge)
    }

    @Test
    fun timeout_isTimeoutWithAutoRetry() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT", null)
        assertEquals(PlaybackErrorCategory.TIMEOUT, d.category)
        assertTrue(d.autoRetry)
    }

    @Test
    fun timeoutInMessage_only_isAlsoTimeout() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_UNSPECIFIED", null, "Request timed out after 30000ms")
        assertEquals(PlaybackErrorCategory.TIMEOUT, d.category)
        assertTrue(d.autoRetry)
    }

    @Test
    fun cleartext_isNotRetryable() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED", null)
        assertEquals(PlaybackErrorCategory.CLEARTEXT, d.category)
        assertFalse(d.retryable)
        assertFalse(d.autoRetry)
    }

    @Test
    fun drm_isNotRetryable() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED", null)
        assertEquals(PlaybackErrorCategory.DRM, d.category)
        assertFalse(d.retryable)
        assertTrue(d.hint.contains("DRM"))
    }

    @Test
    fun decoding_isDecoderCategory_noAutoRetry() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_DECODING_FAILED", null)
        assertEquals(PlaybackErrorCategory.DECODER, d.category)
        assertTrue(d.retryable)
        assertFalse(d.autoRetry)
    }

    @Test
    fun parsingContainer_isFormatCategory() {
        for (code in listOf(
            "ERROR_CODE_PARSING_CONTAINER_MALFORMED",
            "ERROR_CODE_PARSING_MANIFEST_MALFORMED",
            "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED",
            "ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE"
        )) {
            val d = PlaybackDiagnostics.diagnose(code, null)
            assertEquals(code, PlaybackErrorCategory.FORMAT, d.category)
        }
    }

    @Test
    fun fileNotFound_isPermissionCategory() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_FILE_NOT_FOUND", null)
        assertEquals(PlaybackErrorCategory.PERMISSION, d.category)
        assertFalse(d.autoRetry)
    }

    @Test
    fun unknown_isSafeRetryableFallback() {
        val d = PlaybackDiagnostics.diagnose(null, null, null)
        assertEquals(PlaybackErrorCategory.UNKNOWN, d.category)
        assertTrue(d.retryable)
        assertFalse(d.autoRetry)
        assertEquals("PLAYBACK", d.badge)
        assertTrue(d.hint.contains("로그"))
    }

    @Test
    fun everyCategory_hasNonBlankLabelAndHints() {
        val samples = listOf(
            PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", 403),
            PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", 404),
            PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", 429),
            PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", 503),
            PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", 418),
            PlaybackDiagnostics.diagnose("ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT", null),
            PlaybackDiagnostics.diagnose("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", null),
            PlaybackDiagnostics.diagnose("ERROR_CODE_DRM_UNSPECIFIED", null),
            PlaybackDiagnostics.diagnose("ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED", null),
            PlaybackDiagnostics.diagnose("ERROR_CODE_IO_FILE_NOT_FOUND", null),
            PlaybackDiagnostics.diagnose("ERROR_CODE_DECODING_FAILED", null),
            PlaybackDiagnostics.diagnose("ERROR_CODE_PARSING_CONTAINER_MALFORMED", null),
            PlaybackDiagnostics.diagnose("ERROR_CODE_UNSPECIFIED", null)
        )
        for (d in samples) {
            assertTrue(d.category.label.isNotBlank())
            assertTrue(d.title.isNotBlank())
            assertTrue(d.hint.isNotBlank())
            assertTrue(d.badge.isNotBlank())
        }
    }

    @Test
    fun shouldAutoRetry_respectsRetryBudget() {
        val transient = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", null)
        assertTrue(PlaybackDiagnostics.shouldAutoRetry(transient, 0))
        assertFalse(PlaybackDiagnostics.shouldAutoRetry(transient, 1))
        assertFalse(PlaybackDiagnostics.shouldAutoRetry(transient, 5))
        // max 를 2 로 늘리면 1회 사용 후에도 한 번 더 허용
        assertTrue(PlaybackDiagnostics.shouldAutoRetry(transient, 1, maxAutoRetries = 2))
    }

    @Test
    fun permanentError_neverAutoRetries() {
        val auth = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", 403)
        assertFalse(PlaybackDiagnostics.shouldAutoRetry(auth, 0))
        val drm = PlaybackDiagnostics.diagnose("ERROR_CODE_DRM_UNSPECIFIED", null)
        assertFalse(PlaybackDiagnostics.shouldAutoRetry(drm, 0))
    }

    @Test
    fun retryLabels_areReadable() {
        assertEquals("↻ 다시 시도", PlaybackDiagnostics.retryButtonLabel(0))
        assertEquals("↻ 다시 시도 (2회차)", PlaybackDiagnostics.retryButtonLabel(1))
        assertEquals("↻ 다시 연결 중…", PlaybackDiagnostics.retryingLabel(0))
        assertTrue(PlaybackDiagnostics.retryingLabel(1).contains("1/${PlaybackDiagnostics.MAX_AUTO_RETRIES}"))
    }

    @Test
    fun badgeText_prefersHttpCode_andStripsErrorCodePrefix() {
        assertEquals("HTTP 403", PlaybackDiagnostics.badgeText(403, "ERROR_CODE_IO_BAD_HTTP_STATUS"))
        assertEquals("IO_NETWORK_CONNECTION_FAILED", PlaybackDiagnostics.badgeText(null, "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"))
        assertEquals("PLAYBACK", PlaybackDiagnostics.badgeText(null, "  "))
    }

    @Test
    fun logLine_containsCategoryTitleErrorCodeHttpAndTrimmedMessage() {
        val d = PlaybackDiagnostics.diagnose("ERROR_CODE_IO_BAD_HTTP_STATUS", 403, "Forbidden")
        val line = PlaybackDiagnostics.logLine(d, "ERROR_CODE_IO_BAD_HTTP_STATUS", 403, "Forbidden " + "x".repeat(300))
        assertTrue(line.contains(PlaybackErrorCategory.HTTP_AUTH.label))
        assertTrue(line.contains("403"))
        assertTrue(line.contains("ERROR_CODE_IO_BAD_HTTP_STATUS"))
        assertTrue(line.contains("Forbidden"))
        // 메시지는 140자로 잘린다
        assertTrue(line.length < 300)
    }

    @Test
    fun logLine_withoutHttpOrCode_usesDash() {
        val d = PlaybackDiagnostics.diagnose(null, null, null)
        val line = PlaybackDiagnostics.logLine(d, null, null, null)
        assertTrue(line.contains("(-)"))
        assertFalse(line.contains("null"))
    }

    @Test
    fun autoRetryDelay_isShortAndPositive() {
        assertTrue(PlaybackDiagnostics.AUTO_RETRY_DELAY_MS in 500L..5_000L)
        assertEquals(1, PlaybackDiagnostics.MAX_AUTO_RETRIES)
    }
}
