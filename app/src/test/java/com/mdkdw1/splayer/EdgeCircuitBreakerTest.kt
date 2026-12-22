package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.9: Edge 서킷 브레이커 — 연속 2회 실패 시 180~300초 쿨다운, 성공 시 초기화.
 */
class EdgeCircuitBreakerTest {

    @Test
    fun defaultCooldown_isWithin180to300Seconds() {
        val now = { 1_000L }
        val breaker = EdgeCircuitBreaker(clock = now)
        assertFalse(breaker.onFailure())
        assertTrue(breaker.onFailure())
        val remaining = breaker.remainingCooldownMs()
        assertTrue(remaining in 180_000L..300_000L)
    }

    @Test
    fun opensAfterTwoConsecutiveFailures() {
        var now = 0L
        val breaker = EdgeCircuitBreaker(cooldownMs = 240_000L, clock = { now })
        assertFalse(breaker.onFailure())
        assertFalse(breaker.isOpen())
        assertTrue(breaker.onFailure())
        assertTrue(breaker.isOpen())
        assertEquals(1, breaker.tripCount())
        assertEquals(240_000L, breaker.remainingCooldownMs())
    }

    @Test
    fun successResetsConsecutiveFailures() {
        var now = 0L
        val breaker = EdgeCircuitBreaker(cooldownMs = 240_000L, clock = { now })
        breaker.onFailure()
        breaker.onSuccess()
        assertEquals(0, breaker.consecutiveFailures())
        assertFalse("성공으로 초기화된 뒤 한 번의 실패는 쿨다운을 열지 않는다", breaker.onFailure())
        assertFalse(breaker.isOpen())
    }

    @Test
    fun cooldownExpiresAfterConfiguredDuration() {
        var now = 0L
        val breaker = EdgeCircuitBreaker(cooldownMs = 180_000L, clock = { now })
        breaker.onFailure()
        breaker.onFailure()
        assertTrue(breaker.isOpen())
        now += 179_999L
        assertTrue(breaker.isOpen())
        now += 1L
        assertFalse(breaker.isOpen())
        assertEquals(0L, breaker.remainingCooldownMs())
    }

    @Test
    fun failureDuringOpenCooldown_isIgnored() {
        var now = 0L
        val breaker = EdgeCircuitBreaker(cooldownMs = 240_000L, clock = { now })
        breaker.onFailure()
        breaker.onFailure()
        now += 10_000L
        assertFalse("쿨다운 중 추가 실패는 트립을 늘리지 않는다", breaker.onFailure())
        assertEquals(1, breaker.tripCount())
        assertEquals(230_000L, breaker.remainingCooldownMs())
    }

    @Test
    fun resetClearsState() {
        var now = 0L
        val breaker = EdgeCircuitBreaker(clock = { now })
        breaker.onFailure()
        breaker.onFailure()
        breaker.reset()
        assertFalse(breaker.isOpen())
        assertEquals(0, breaker.tripCount())
        assertEquals(0, breaker.consecutiveFailures())
    }
}
