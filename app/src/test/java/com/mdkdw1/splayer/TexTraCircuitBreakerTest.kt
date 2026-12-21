package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.8: TexTra 503/네트워크 예외 연속 발생 시 쿨다운(서킷 브레이커) 순수 로직 테스트.
 */
class TexTraCircuitBreakerTest {

    private var now = 1_000_000L
    private fun breaker(threshold: Int = 2, cooldownMs: Long = 5 * 60 * 1000L) =
        TexTraCircuitBreaker(failureThreshold = threshold, cooldownMs = cooldownMs, clock = { now })

    @Test
    fun initiallyClosed() {
        val b = breaker()
        assertFalse(b.isOpen())
        assertEquals(0L, b.remainingCooldownMs())
        assertEquals(0, b.consecutiveFailures())
        assertEquals(0, b.tripCount())
    }

    @Test
    fun singleFailureDoesNotOpen_thenSuccessResetsStreak() {
        val b = breaker(threshold = 2)
        assertFalse("첫 실패로는 열리지 않는다", b.onFailure())
        assertFalse(b.isOpen())
        assertEquals(1, b.consecutiveFailures())
        // 한 번 성공하면 연속 실패 카운트가 초기화된다
        b.onSuccess()
        assertEquals(0, b.consecutiveFailures())
        assertFalse(b.onFailure())
        assertFalse(b.isOpen())
        assertEquals(0, b.tripCount())
    }

    @Test
    fun consecutiveFailuresOpenBreakerForCooldown() {
        val b = breaker(threshold = 2, cooldownMs = 300_000L)
        assertFalse(b.onFailure())
        assertTrue("두 번째 연속 실패에서 쿨다운 시작", b.onFailure())
        assertTrue(b.isOpen())
        assertEquals(300_000L, b.remainingCooldownMs())
        assertEquals(1, b.tripCount())
        assertEquals(0, b.consecutiveFailures())
    }

    @Test
    fun breakerClosesAfterCooldownElapses() {
        val b = breaker(threshold = 2, cooldownMs = 300_000L)
        b.onFailure()
        b.onFailure()
        assertTrue(b.isOpen())

        now += 299_999L
        assertTrue("쿨다운 1ms 전까지는 열려 있다", b.isOpen())
        assertEquals(1L, b.remainingCooldownMs())

        now += 1L
        assertFalse("쿨다운이 끝나면 다시 시도한다", b.isOpen())
        assertEquals(0L, b.remainingCooldownMs())

        // 쿨다운 뒤 다시 2회 연속 실패하면 또 열린다
        assertFalse(b.onFailure())
        assertTrue(b.onFailure())
        assertEquals(2, b.tripCount())
    }

    @Test
    fun failuresWhileOpenDoNotExtendCooldown() {
        val b = breaker(threshold = 2, cooldownMs = 300_000L)
        b.onFailure()
        b.onFailure()
        now += 100_000L
        assertFalse("이미 열려 있으면 추가 실패로 쿨다운이 연장되지 않는다", b.onFailure())
        assertEquals(200_000L, b.remainingCooldownMs())
        assertEquals(1, b.tripCount())
    }

    @Test
    fun successClosesBreakerImmediately() {
        val b = breaker(threshold = 2, cooldownMs = 300_000L)
        b.onFailure()
        b.onFailure()
        assertTrue(b.isOpen())
        b.onSuccess()
        assertFalse(b.isOpen())
        assertEquals(0, b.consecutiveFailures())
    }

    @Test
    fun thresholdOneOpensOnFirstFailure() {
        val b = breaker(threshold = 1)
        assertTrue(b.onFailure())
        assertTrue(b.isOpen())
    }

    @Test
    fun resetClearsState() {
        val b = breaker(threshold = 2)
        b.onFailure()
        b.onFailure()
        b.reset()
        assertFalse(b.isOpen())
        assertEquals(0, b.consecutiveFailures())
        assertEquals(0, b.tripCount())
    }

    @Test
    fun serverFailureHttpCodes() {
        assertTrue(TexTraCircuitBreaker.isServerFailureHttp(500))
        assertTrue(TexTraCircuitBreaker.isServerFailureHttp(503))
        assertTrue(TexTraCircuitBreaker.isServerFailureHttp(599))
        assertFalse(TexTraCircuitBreaker.isServerFailureHttp(400))
        assertFalse(TexTraCircuitBreaker.isServerFailureHttp(401))
        assertFalse(TexTraCircuitBreaker.isServerFailureHttp(403))
        assertFalse(TexTraCircuitBreaker.isServerFailureHttp(429))
        assertFalse(TexTraCircuitBreaker.isServerFailureHttp(200))
    }

    @Test
    fun defaultPolicyConstants_matchRealtimeSubtitleRequirements() {
        assertEquals(2, TexTraCircuitBreaker.DEFAULT_FAILURE_THRESHOLD)
        assertEquals(5 * 60 * 1000L, TexTraCircuitBreaker.DEFAULT_COOLDOWN_MS)
        // v0.9.8: 실시간 자막용 짧은 타임아웃(connect 3s / read 4s)
        assertEquals(3L, TexTraCircuitBreaker.CONNECT_TIMEOUT_SEC)
        assertEquals(4L, TexTraCircuitBreaker.READ_TIMEOUT_SEC)
        assertTrue(TexTraCircuitBreaker.CALL_TIMEOUT_SEC >= TexTraCircuitBreaker.READ_TIMEOUT_SEC)
        assertTrue(TexTraCircuitBreaker.READ_TIMEOUT_SEC <= 6L)
    }

    @Test
    fun translatorBreaker_isExposedForDebugAndResettable() {
        TexTraTranslator.resetCircuit()
        assertEquals(0L, TexTraTranslator.cooldownRemainingMs())
        TexTraTranslator.resetCircuit()
    }
}
