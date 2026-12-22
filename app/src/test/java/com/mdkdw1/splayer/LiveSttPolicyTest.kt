package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LiveSttEngine 의 고배속 지연 방지 정책 / 발화 큐 / 재시도 정책 단위 테스트.
 */
class LiveSttPolicyTest {

    @Test
    fun queue_overflow_dropsOldestItems() {
        val q = BoundedUtteranceQueue<String>(capacity = 3)
        assertEquals(0, q.offer("A"))
        assertEquals(0, q.offer("B"))
        assertEquals(0, q.offer("C"))
        // 가득 찬 상태에서 새 발화 → 가장 오래된 A 를 버리고 D 를 넣는다.
        assertEquals(1, q.offer("D"))
        assertEquals(3, q.size)
        assertEquals(1L, q.droppedCount)
        assertEquals("B", q.poll())
        assertEquals("C", q.poll())
        assertEquals("D", q.poll())
        assertNull(q.poll())
    }

    @Test
    fun takeNext_skipsStaleButDeliversFresh() {
        var now = 0L
        val q = BoundedUtteranceQueue<String>(capacity = 8) { now }
        q.offer("old")            // t = 0
        now = 5_000L
        q.offer("fresh")          // t = 5000
        now = 13_000L             // old 는 13초 대기(>12초), fresh 는 8초 대기
        assertEquals("fresh", q.takeNext(12_000L))
        assertEquals(1L, q.staleDroppedCount)
        assertNull(q.takeNext(12_000L))
    }

    @Test
    fun takeNext_whenAllStale_keepsNewestOnly() {
        var now = 0L
        val q = BoundedUtteranceQueue<String>(capacity = 8) { now }
        q.offer("first")
        now = 1_000L
        q.offer("second")
        now = 2_000L
        q.offer("newest")
        now = 60_000L // 전부 12초 초과
        assertEquals("newest", q.takeNext(12_000L))
        assertEquals(2L, q.staleDroppedCount)
        assertEquals(0, q.size)
        assertNull(q.takeNext(12_000L))
    }

    @Test
    fun takeNext_emptyQueue_returnsNull() {
        val q = BoundedUtteranceQueue<Int>(capacity = 4)
        assertNull(q.takeNext())
    }

    @Test
    fun takeNext_freshItemsRemainInOrder() {
        var now = 0L
        val q = BoundedUtteranceQueue<String>(capacity = 4) { now }
        q.offer("1")
        now = 100L
        q.offer("2")
        now = 200L
        q.offer("3")
        now = 300L
        assertEquals("1", q.takeNext(12_000L))
        assertEquals("2", q.takeNext(12_000L))
        assertEquals("3", q.takeNext(12_000L))
        assertNull(q.takeNext(12_000L))
    }

    @Test
    fun maxChunkMs_scalesWithSpeedAndIsCapped() {
        assertEquals(5500L, LiveSttPolicy.maxChunkMs(1.0f))
        assertEquals(6875L, LiveSttPolicy.maxChunkMs(1.25f))
        assertEquals(8250L, LiveSttPolicy.maxChunkMs(1.5f))
        assertEquals(9000L, LiveSttPolicy.maxChunkMs(2.0f))
        assertEquals(9000L, LiveSttPolicy.maxChunkMs(2.5f))
        assertEquals(9000L, LiveSttPolicy.maxChunkMs(3.0f))
        assertEquals(9000L, LiveSttPolicy.maxChunkMs(4.0f))
        // 4.0x 에서 9초 상한은 실제 영상 시간 약 2.25초 → 자막 지연 상한 유지
        assertEquals(2250L, LiveSttPolicy.maxChunkMs(4.0f) / 4)
        // 범위 밖/NaN 클램프
        assertEquals(5500L, LiveSttPolicy.maxChunkMs(0.5f))
        assertEquals(9000L, LiveSttPolicy.maxChunkMs(16.0f))
        assertEquals(5500L, LiveSttPolicy.maxChunkMs(Float.NaN))
    }

    @Test
    fun retryableHttp_classification() {
        assertTrue(LiveSttPolicy.isRetryableHttp(429))
        assertTrue(LiveSttPolicy.isRetryableHttp(408))
        assertTrue(LiveSttPolicy.isRetryableHttp(500))
        assertTrue(LiveSttPolicy.isRetryableHttp(503))
        assertFalse(LiveSttPolicy.isRetryableHttp(400))
        assertFalse(LiveSttPolicy.isRetryableHttp(401))
        assertFalse(LiveSttPolicy.isRetryableHttp(404))
        assertFalse(LiveSttPolicy.isRetryableHttp(413))
    }

    @Test
    fun retryDelay_backoffAndRetryAfter() {
        assertEquals(1000L, LiveSttPolicy.retryDelayMs(0))
        assertEquals(2000L, LiveSttPolicy.retryDelayMs(1))
        assertEquals(4000L, LiveSttPolicy.retryDelayMs(2))
        assertEquals(8000L, LiveSttPolicy.retryDelayMs(3))
        assertEquals(8000L, LiveSttPolicy.retryDelayMs(10))   // 상한
        assertEquals(3000L, LiveSttPolicy.retryDelayMs(0, retryAfterSec = 3))
        assertEquals(15000L, LiveSttPolicy.retryDelayMs(0, retryAfterSec = 120)) // Retry-After 상한
        assertEquals(1000L, LiveSttPolicy.retryDelayMs(0, retryAfterSec = 0))
        assertEquals(3L, LiveSttPolicy.parseRetryAfterSeconds(" 3 "))
        assertNull(LiveSttPolicy.parseRetryAfterSeconds(null))
        assertNull(LiveSttPolicy.parseRetryAfterSeconds("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertNull(LiveSttPolicy.parseRetryAfterSeconds("0"))
    }

    @Test
    fun shouldDropStale_boundaryIsExclusive() {
        assertFalse(LiveSttPolicy.shouldDropStale(0L, 12_000L, 12_000L))
        assertTrue(LiveSttPolicy.shouldDropStale(0L, 12_001L, 12_000L))
        assertFalse(LiveSttPolicy.shouldDropStale(10_000L, 12_000L, 12_000L))
    }

    // ===== v0.9.5: 실시간 VAD 청킹/자막 싱크 정책 =====

    @Test
    fun v095SyncPolicy_constants() {
        assertEquals(20L, LiveSttPolicy.VAD_FRAME_MS)
        // 자막 지연 단축(묵음 100ms, 최소 550ms, 최대 1400ms, 오버랩 160ms, 큐 대기 3000ms)
        assertEquals(100L, LiveSttPolicy.SILENCE_FLUSH_MS)
        assertEquals(550L, LiveSttPolicy.MIN_CHUNK_MS)
        assertEquals(160L, LiveSttPolicy.OVERLAP_MS)
        assertEquals(0.015f, LiveSttPolicy.SPEECH_RMS_THRESHOLD, 0f)
        assertEquals(4, LiveSttPolicy.SYNC_QUEUE_CAPACITY)
        assertEquals(3000L, LiveSttPolicy.SYNC_QUEUE_MAX_AGE_MS)
        assertEquals(1400L, LiveSttPolicy.SYNC_BASE_MAX_CHUNK_MS)
        assertEquals(6000L, LiveSttPolicy.SYNC_HARD_MAX_CHUNK_MS)
        // 새 정책이 기존(5.5초/12초)보다 더 짧아 자막 지연을 줄인다
        assertTrue(LiveSttPolicy.SYNC_BASE_MAX_CHUNK_MS < LiveSttPolicy.BASE_MAX_CHUNK_MS)
        assertTrue(LiveSttPolicy.SILENCE_FLUSH_MS < 450L)
        assertTrue(LiveSttPolicy.SYNC_QUEUE_MAX_AGE_MS < LiveSttPolicy.MAX_QUEUE_AGE_MS)
    }

    @Test
    fun syncMaxChunkMs_scalesWithSpeedAndIsCapped() {
        assertEquals(1400L, LiveSttPolicy.syncMaxChunkMs(1.0f))
        assertEquals(1750L, LiveSttPolicy.syncMaxChunkMs(1.25f))
        assertEquals(2100L, LiveSttPolicy.syncMaxChunkMs(1.5f))
        assertEquals(2800L, LiveSttPolicy.syncMaxChunkMs(2.0f))
        assertEquals(3500L, LiveSttPolicy.syncMaxChunkMs(2.5f))
        assertEquals(4200L, LiveSttPolicy.syncMaxChunkMs(3.0f))
        assertEquals(5600L, LiveSttPolicy.syncMaxChunkMs(4.0f))
        assertTrue(LiveSttPolicy.syncMaxChunkMs(4.0f) <= LiveSttPolicy.SYNC_HARD_MAX_CHUNK_MS)
        // 4.0x 에서 환산한 실제 영상 시간은 1.4초 → 자막 지연 상한 유지
        assertEquals(1400L, LiveSttPolicy.syncMaxChunkMs(4.0f) / 4)
        // 범위 밖/NaN 클램프
        assertEquals(1400L, LiveSttPolicy.syncMaxChunkMs(0.5f))
        assertEquals(1400L, LiveSttPolicy.syncMaxChunkMs(Float.NaN))
        assertEquals(5600L, LiveSttPolicy.syncMaxChunkMs(16.0f))
    }

    // ===== v0.9.7: 실시간 싱크 보호 재시도 정책 =====

    @Test
    fun liveRetryDelay_429AndRetryAfter_neverWait() {
        assertNull(LiveSttPolicy.liveRetryDelayMs(0, 429, null))
        assertNull(LiveSttPolicy.liveRetryDelayMs(0, 429, 1L))
        // Retry-After 헤더가 있으면 코드와 무관하게 대기하지 않는다
        assertNull(LiveSttPolicy.liveRetryDelayMs(0, 503, 5L))
        assertNull(LiveSttPolicy.liveRetryDelayMs(0, null, 2L))
    }

    @Test
    fun liveRetryDelay_otherTransientErrors_oneShortRetryOnly() {
        assertEquals(300L, LiveSttPolicy.LIVE_RETRY_WAIT_MS)
        assertEquals(300L, LiveSttPolicy.liveRetryDelayMs(0, 500, null))
        assertEquals(300L, LiveSttPolicy.liveRetryDelayMs(0, 503, null))
        assertEquals(300L, LiveSttPolicy.liveRetryDelayMs(0, 408, null))
        assertEquals(300L, LiveSttPolicy.liveRetryDelayMs(0, null, null))   // 네트워크 오류
        // 두 번째 실패부터는 재시도하지 않는다
        assertNull(LiveSttPolicy.liveRetryDelayMs(1, 500, null))
        assertNull(LiveSttPolicy.liveRetryDelayMs(1, null, null))
        // 실시간 대기는 기존 백오프(1s, 2s…)보다 훨씬 짧다
        assertTrue(LiveSttPolicy.LIVE_RETRY_WAIT_MS < LiveSttPolicy.retryDelayMs(0))
    }
}
