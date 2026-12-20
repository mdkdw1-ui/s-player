package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.5: STT 엔진 모드(Groq 우선 / SenseVoice 오프라인) 및 자동 폴백 정책 테스트.
 */
class SttRoutingPolicyTest {

    @Test
    fun engineMode_prefRoundTrip_defaultsToAuto() {
        assertEquals(SttEngineMode.AUTO, SttEngineMode.fromPref(null))
        assertEquals(SttEngineMode.AUTO, SttEngineMode.fromPref(""))
        assertEquals(SttEngineMode.AUTO, SttEngineMode.fromPref("bogus"))
        assertEquals(SttEngineMode.AUTO, SttEngineMode.fromPref("auto"))
        assertEquals(SttEngineMode.OFFLINE, SttEngineMode.fromPref("offline"))
        assertEquals("offline", SttEngineMode.OFFLINE.prefValue)
    }

    @Test
    fun immediateFallback_onlyFor429NetworkAuthFailures() {
        // 즉시 폴백 대상: 한도 초과(429), 타임아웃(408), 네트워크 오프라인, 인증/한도 키 오류(401/403)
        assertTrue(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.Retryable(429, null, "rate limited")))
        assertTrue(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.Retryable(408)))
        assertTrue(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.NetworkError("offline")))
        assertTrue(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.Fatal(401, "unauthorized")))
        assertTrue(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.Fatal(403, "forbidden")))

        // 즉시 폴백 대상이 아님: 성공, 400/404, 5xx(재시도 대상), null
        assertFalse(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.Success("hi", "en")))
        assertFalse(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.Fatal(400, "bad request")))
        assertFalse(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.Fatal(404, "not found")))
        assertFalse(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.Retryable(500)))
        assertFalse(SttRoutingPolicy.isImmediateOfflineFallback(PcmSttResult.Retryable(503)))
        assertFalse(SttRoutingPolicy.isImmediateOfflineFallback(null))
    }

    @Test
    fun offlineFirst_onlyWhenOfflineModeAndModelAvailable() {
        assertTrue(SttRoutingPolicy.shouldUseOfflineFirst(SttEngineMode.OFFLINE, true))
        assertFalse(SttRoutingPolicy.shouldUseOfflineFirst(SttEngineMode.OFFLINE, false))
        assertFalse(SttRoutingPolicy.shouldUseOfflineFirst(SttEngineMode.AUTO, true))
        assertFalse(SttRoutingPolicy.shouldUseOfflineFirst(SttEngineMode.AUTO, false))
    }

    @Test
    fun autoFallback_requiresInstalledModelAndFallbackEligibleFailure() {
        assertTrue(SttRoutingPolicy.shouldFallbackToOffline(SttEngineMode.AUTO, true, PcmSttResult.Retryable(429)))
        assertTrue(SttRoutingPolicy.shouldFallbackToOffline(SttEngineMode.AUTO, true, PcmSttResult.NetworkError("timeout")))
        // 모델이 없으면 폴백하지 않는다
        assertFalse(SttRoutingPolicy.shouldFallbackToOffline(SttEngineMode.AUTO, false, PcmSttResult.Retryable(429)))
        // 오프라인 모드는 이미 SenseVoice 우선이므로 "자동 폴백" 대상이 아니다
        assertFalse(SttRoutingPolicy.shouldFallbackToOffline(SttEngineMode.OFFLINE, true, PcmSttResult.Retryable(429)))
        // 즉시 전환 대상이 아닌 오류는 자동 폴백하지 않는다
        assertFalse(SttRoutingPolicy.shouldFallbackToOffline(SttEngineMode.AUTO, true, PcmSttResult.Fatal(400)))
        assertFalse(SttRoutingPolicy.shouldFallbackToOffline(SttEngineMode.AUTO, true, PcmSttResult.Success("ok")))
        assertFalse(SttRoutingPolicy.shouldFallbackToOffline(SttEngineMode.AUTO, true, null))
    }

    @Test
    fun offlineModeWithoutModel_isDetected() {
        assertTrue(SttRoutingPolicy.offlineModeWithoutModel(SttEngineMode.OFFLINE, false))
        assertFalse(SttRoutingPolicy.offlineModeWithoutModel(SttEngineMode.OFFLINE, true))
        assertFalse(SttRoutingPolicy.offlineModeWithoutModel(SttEngineMode.AUTO, false))
    }

    @Test
    fun describeFailure_returnsReadableReason() {
        assertEquals("HTTP 429", SttRoutingPolicy.describeFailure(PcmSttResult.Retryable(429)))
        assertEquals("HTTP 400", SttRoutingPolicy.describeFailure(PcmSttResult.Fatal(400)))
        assertEquals("offline", SttRoutingPolicy.describeFailure(PcmSttResult.NetworkError("offline")))
        assertEquals("네트워크 오류", SttRoutingPolicy.describeFailure(PcmSttResult.NetworkError("")))
        assertEquals("응답 없음", SttRoutingPolicy.describeFailure(null))
        assertEquals("성공", SttRoutingPolicy.describeFailure(PcmSttResult.Success("x")))
    }
}
