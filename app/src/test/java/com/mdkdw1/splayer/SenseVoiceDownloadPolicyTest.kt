package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.10: WorkManager 기반 SenseVoice 모델 다운로드 정책 단위 테스트(JVM, Android 의존 없음).
 */
class SenseVoiceDownloadPolicyTest {

    // ===== 상수/식별자 =====

    @Test
    fun constants_areStableAndDistinct() {
        assertEquals("sensevoice_model_download", SenseVoiceDownloadPolicy.UNIQUE_WORK_NAME)
        assertTrue(SenseVoiceDownloadPolicy.WORK_TAG.isNotBlank())
        assertTrue(SenseVoiceDownloadPolicy.NOTIFICATION_CHANNEL_ID.isNotBlank())
        assertTrue(SenseVoiceDownloadPolicy.NOTIFICATION_CHANNEL_NAME.isNotBlank())
        assertTrue(SenseVoiceDownloadPolicy.NOTIFICATION_ID > 0)
        assertEquals(30_000L, SenseVoiceDownloadPolicy.INITIAL_BACKOFF_MS)
        assertEquals(5, SenseVoiceDownloadPolicy.MAX_ATTEMPTS)
        assertTrue(SenseVoiceDownloadPolicy.PROGRESS_MIN_INTERVAL_MS > 0L)
        assertTrue(SenseVoiceDownloadPolicy.PROGRESS_MIN_FRACTION_DELTA > 0f)

        val keys = listOf(
            SenseVoiceDownloadPolicy.KEY_FRACTION,
            SenseVoiceDownloadPolicy.KEY_DOWNLOADED_BYTES,
            SenseVoiceDownloadPolicy.KEY_TOTAL_BYTES,
            SenseVoiceDownloadPolicy.KEY_STAGE,
            SenseVoiceDownloadPolicy.KEY_MESSAGE,
            SenseVoiceDownloadPolicy.KEY_UPDATED_AT,
            SenseVoiceDownloadPolicy.KEY_SUCCESS,
            SenseVoiceDownloadPolicy.KEY_CANCELLED,
            SenseVoiceDownloadPolicy.KEY_ERROR,
            SenseVoiceDownloadPolicy.KEY_RETRYABLE,
            SenseVoiceDownloadPolicy.KEY_INSTALLED_BYTES,
            SenseVoiceDownloadPolicy.KEY_PARTIAL_BYTES
        )
        assertTrue(keys.all { it.isNotBlank() })
        assertEquals(keys.size, keys.toSet().size)
    }

    // ===== 결과 판정 (Result.retry / failure) =====

    @Test
    fun decideOutcome_successAlwaysWins() {
        assertEquals(
            SenseVoiceDownloadPolicy.Outcome.SUCCESS,
            SenseVoiceDownloadPolicy.decideOutcome(success = true, cancelled = false, retryable = false, runAttemptCount = 0)
        )
        assertEquals(
            SenseVoiceDownloadPolicy.Outcome.SUCCESS,
            SenseVoiceDownloadPolicy.decideOutcome(success = true, cancelled = true, retryable = true, runAttemptCount = 4)
        )
    }

    @Test
    fun decideOutcome_cancelledIsFailureNotRetry() {
        assertEquals(
            SenseVoiceDownloadPolicy.Outcome.FAILURE,
            SenseVoiceDownloadPolicy.decideOutcome(success = false, cancelled = true, retryable = true, runAttemptCount = 0)
        )
    }

    @Test
    fun decideOutcome_retryableRetriesUntilMaxAttemptsThenFails() {
        // runAttemptCount 0 = 첫 실행, 1..4 = 재시도 → maxAttempts 5 이면 4번째 실행까지 재시도
        for (attempt in 0 until SenseVoiceDownloadPolicy.MAX_ATTEMPTS - 1) {
            assertEquals(
                "attempt=$attempt",
                SenseVoiceDownloadPolicy.Outcome.RETRY,
                SenseVoiceDownloadPolicy.decideOutcome(success = false, cancelled = false, retryable = true, runAttemptCount = attempt)
            )
        }
        assertEquals(
            SenseVoiceDownloadPolicy.Outcome.FAILURE,
            SenseVoiceDownloadPolicy.decideOutcome(success = false, cancelled = false, retryable = true, runAttemptCount = 4)
        )
    }

    @Test
    fun decideOutcome_nonRetryableFailsImmediately() {
        assertEquals(
            SenseVoiceDownloadPolicy.Outcome.FAILURE,
            SenseVoiceDownloadPolicy.decideOutcome(success = false, cancelled = false, retryable = false, runAttemptCount = 0)
        )
    }

    @Test
    fun decideOutcome_customMaxAttemptsRespected() {
        assertEquals(
            SenseVoiceDownloadPolicy.Outcome.RETRY,
            SenseVoiceDownloadPolicy.decideOutcome(false, false, true, 0, maxAttempts = 2)
        )
        assertEquals(
            SenseVoiceDownloadPolicy.Outcome.FAILURE,
            SenseVoiceDownloadPolicy.decideOutcome(false, false, true, 1, maxAttempts = 2)
        )
        assertEquals(
            SenseVoiceDownloadPolicy.Outcome.FAILURE,
            SenseVoiceDownloadPolicy.decideOutcome(false, false, true, 0, maxAttempts = 1)
        )
    }

    // ===== HTTP 재시도 가능 코드 =====

    @Test
    fun isRetryableHttpCode_transientOnly() {
        assertTrue(SenseVoiceDownloadPolicy.isRetryableHttpCode(408))
        assertTrue(SenseVoiceDownloadPolicy.isRetryableHttpCode(429))
        assertTrue(SenseVoiceDownloadPolicy.isRetryableHttpCode(500))
        assertTrue(SenseVoiceDownloadPolicy.isRetryableHttpCode(502))
        assertTrue(SenseVoiceDownloadPolicy.isRetryableHttpCode(503))
        assertTrue(SenseVoiceDownloadPolicy.isRetryableHttpCode(599))
        assertFalse(SenseVoiceDownloadPolicy.isRetryableHttpCode(200))
        assertFalse(SenseVoiceDownloadPolicy.isRetryableHttpCode(206))
        assertFalse(SenseVoiceDownloadPolicy.isRetryableHttpCode(302))
        assertFalse(SenseVoiceDownloadPolicy.isRetryableHttpCode(400))
        assertFalse(SenseVoiceDownloadPolicy.isRetryableHttpCode(401))
        assertFalse(SenseVoiceDownloadPolicy.isRetryableHttpCode(403))
        assertFalse(SenseVoiceDownloadPolicy.isRetryableHttpCode(404))
        assertFalse(SenseVoiceDownloadPolicy.isRetryableHttpCode(416))
    }

    // ===== 진행률 스로틀 =====

    @Test
    fun shouldEmitProgress_firstEmitAlwaysTrue() {
        assertTrue(
            SenseVoiceDownloadPolicy.shouldEmitProgress(
                hasEmitted = false,
                prevFraction = 0f, newFraction = 0f,
                prevStage = "", newStage = "VAD",
                prevMessage = "", newMessage = "준비 중",
                elapsedMs = 0L
            )
        )
    }

    @Test
    fun shouldEmitProgress_stageChangeImmediateEvenWithinInterval() {
        assertTrue(
            SenseVoiceDownloadPolicy.shouldEmitProgress(
                hasEmitted = true,
                prevFraction = 0.004f, newFraction = 0.0041f,
                prevStage = "VAD", newStage = "MODEL",
                prevMessage = "m", newMessage = "m",
                elapsedMs = 10L
            )
        )
    }

    @Test
    fun shouldEmitProgress_reachingOneImmediate() {
        assertTrue(
            SenseVoiceDownloadPolicy.shouldEmitProgress(
                hasEmitted = true,
                prevFraction = 0.999f, newFraction = 1f,
                prevStage = "EXTRACTING", newStage = "EXTRACTING",
                prevMessage = "m", newMessage = "m",
                elapsedMs = 5L
            )
        )
    }

    @Test
    fun shouldEmitProgress_suppressedWithinInterval() {
        assertFalse(
            SenseVoiceDownloadPolicy.shouldEmitProgress(
                hasEmitted = true,
                prevFraction = 0.10f, newFraction = 0.20f,
                prevStage = "MODEL", newStage = "MODEL",
                prevMessage = "a", newMessage = "b",
                elapsedMs = 100L
            )
        )
    }

    @Test
    fun shouldEmitProgress_emitsWhenIntervalAndDeltaSatisfied() {
        assertTrue(
            SenseVoiceDownloadPolicy.shouldEmitProgress(
                hasEmitted = true,
                prevFraction = 0.10f, newFraction = 0.106f,
                prevStage = "MODEL", newStage = "MODEL",
                prevMessage = "a", newMessage = "a",
                elapsedMs = 250L
            )
        )
    }

    @Test
    fun shouldEmitProgress_suppressedWhenDeltaTooSmallAndMessageSame() {
        assertFalse(
            SenseVoiceDownloadPolicy.shouldEmitProgress(
                hasEmitted = true,
                prevFraction = 0.10f, newFraction = 0.102f,
                prevStage = "MODEL", newStage = "MODEL",
                prevMessage = "same", newMessage = "same",
                elapsedMs = 10_000L
            )
        )
    }

    @Test
    fun shouldEmitProgress_emitsOnMessageChangeAfterInterval() {
        assertTrue(
            SenseVoiceDownloadPolicy.shouldEmitProgress(
                hasEmitted = true,
                prevFraction = 1f, newFraction = 1f,
                prevStage = "EXTRACTING", newStage = "EXTRACTING",
                prevMessage = "압축 해제 준비 중...", newMessage = "압축 해제 중: tokens.txt",
                elapsedMs = 300L
            )
        )
    }

    // ===== 스냅샷 선택 (앱 재시작 복원) =====

    private fun snap(
        id: String,
        phase: SenseVoiceDownloadPolicy.Phase,
        updatedAt: Long = 0L,
        fraction: Float = 0f
    ) = SenseVoiceDownloadPolicy.Snapshot(workId = id, phase = phase, updatedAt = updatedAt, fraction = fraction)

    @Test
    fun selectSnapshot_emptyReturnsNull() {
        assertNull(SenseVoiceDownloadPolicy.selectSnapshot(emptyList(), "any"))
    }

    @Test
    fun selectSnapshot_prefersActiveWorkOverSavedAndCompleted() {
        val list = listOf(
            snap("old", SenseVoiceDownloadPolicy.Phase.SUCCEEDED, updatedAt = 900L),
            snap("saved", SenseVoiceDownloadPolicy.Phase.FAILED, updatedAt = 800L),
            snap("running", SenseVoiceDownloadPolicy.Phase.RUNNING, updatedAt = 100L, fraction = 0.4f)
        )
        val picked = SenseVoiceDownloadPolicy.selectSnapshot(list, savedWorkId = "saved")
        assertEquals("running", picked?.workId)
        assertEquals(SenseVoiceDownloadPolicy.Phase.RUNNING, picked?.phase)
    }

    @Test
    fun selectSnapshot_enqueuedCountsAsActive() {
        val list = listOf(
            snap("done", SenseVoiceDownloadPolicy.Phase.SUCCEEDED, updatedAt = 999L),
            snap("queued", SenseVoiceDownloadPolicy.Phase.ENQUEUED, updatedAt = 1L)
        )
        assertEquals("queued", SenseVoiceDownloadPolicy.selectSnapshot(list, "done")?.workId)
    }

    @Test
    fun selectSnapshot_usesSavedIdWhenNothingActive() {
        val list = listOf(
            snap("a", SenseVoiceDownloadPolicy.Phase.FAILED, updatedAt = 900L),
            snap("b", SenseVoiceDownloadPolicy.Phase.CANCELLED, updatedAt = 100L)
        )
        assertEquals("b", SenseVoiceDownloadPolicy.selectSnapshot(list, savedWorkId = "b")?.workId)
    }

    @Test
    fun selectSnapshot_fallsBackToNewestUpdatedAt() {
        val list = listOf(
            snap("a", SenseVoiceDownloadPolicy.Phase.SUCCEEDED, updatedAt = 100L),
            snap("b", SenseVoiceDownloadPolicy.Phase.FAILED, updatedAt = 500L),
            snap("c", SenseVoiceDownloadPolicy.Phase.CANCELLED, updatedAt = 0L)
        )
        assertEquals("b", SenseVoiceDownloadPolicy.selectSnapshot(list, savedWorkId = "unknown")?.workId)
    }

    @Test
    fun selectSnapshot_fallsBackToLastWhenNoTimestamps() {
        val list = listOf(
            snap("a", SenseVoiceDownloadPolicy.Phase.CANCELLED),
            snap("b", SenseVoiceDownloadPolicy.Phase.IDLE)
        )
        assertEquals("b", SenseVoiceDownloadPolicy.selectSnapshot(list, savedWorkId = null)?.workId)
    }

    @Test
    fun snapshot_activeOnlyForEnqueuedOrRunning() {
        assertTrue(snap("x", SenseVoiceDownloadPolicy.Phase.ENQUEUED).active)
        assertTrue(snap("x", SenseVoiceDownloadPolicy.Phase.RUNNING).active)
        assertFalse(snap("x", SenseVoiceDownloadPolicy.Phase.SUCCEEDED).active)
        assertFalse(snap("x", SenseVoiceDownloadPolicy.Phase.FAILED).active)
        assertFalse(snap("x", SenseVoiceDownloadPolicy.Phase.CANCELLED).active)
        assertFalse(snap("x", SenseVoiceDownloadPolicy.Phase.IDLE).active)
    }

    // ===== 중복 시작 방지 / 폴백 진행률 =====

    @Test
    fun shouldIgnoreStart_blocksDuplicateRequests() {
        assertTrue(SenseVoiceDownloadPolicy.shouldIgnoreStart(downloading = true, activeWork = false))
        assertTrue(SenseVoiceDownloadPolicy.shouldIgnoreStart(downloading = false, activeWork = true))
        assertTrue(SenseVoiceDownloadPolicy.shouldIgnoreStart(downloading = true, activeWork = true))
        assertFalse(SenseVoiceDownloadPolicy.shouldIgnoreStart(downloading = false, activeWork = false))
    }

    @Test
    fun fallbackFraction_computedFromPartialAndInstalledBytes() {
        assertEquals(0f, SenseVoiceDownloadPolicy.fallbackFraction(0L, 0L), 0.0001f)
        assertEquals(1f, SenseVoiceDownloadPolicy.fallbackFraction(0L, 1L), 0.0001f)
        assertEquals(1f, SenseVoiceDownloadPolicy.fallbackFraction(100L, 100L), 0.0001f)
        val half = SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES / 2
        assertEquals(0.5f, SenseVoiceDownloadPolicy.fallbackFraction(half, 0L), 0.001f)
        assertEquals(1f, SenseVoiceDownloadPolicy.fallbackFraction(SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES * 2, 0L), 0.0001f)
    }
}
