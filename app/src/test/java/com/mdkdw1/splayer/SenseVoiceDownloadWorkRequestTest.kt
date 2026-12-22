package com.mdkdw1.splayer

import androidx.work.BackoffPolicy
import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.10: WorkManager 요청 명세(제약·백오프·태그·Worker 클래스) 단위 테스트.
 */
class SenseVoiceDownloadWorkRequestTest {

    @Test
    fun buildRequest_requiresConnectedNetworkConstraint() {
        val req = SenseVoiceDownloadWork.buildRequest()
        assertEquals(NetworkType.CONNECTED, req.workSpec.constraints.requiredNetworkType)
    }

    @Test
    fun buildRequest_usesExponentialBackoffWith30sInitialDelay() {
        val req = SenseVoiceDownloadWork.buildRequest()
        assertEquals(BackoffPolicy.EXPONENTIAL, req.workSpec.backoffPolicy)
        assertEquals(SenseVoiceDownloadPolicy.INITIAL_BACKOFF_MS, req.workSpec.backoffDelayDuration)
    }

    @Test
    fun buildRequest_targetsSenseVoiceDownloadWorkerAndCarriesTag() {
        val req = SenseVoiceDownloadWork.buildRequest()
        assertEquals(SenseVoiceDownloadWorker::class.java.name, req.workSpec.workerClassName)
        assertTrue(req.tags.contains(SenseVoiceDownloadPolicy.WORK_TAG))
        assertEquals(0L, req.workSpec.initialDelay)
        assertFalse(req.workSpec.expedited)
    }

    @Test
    fun buildRequest_eachRequestGetsItsOwnId() {
        val a = SenseVoiceDownloadWork.buildRequest()
        val b = SenseVoiceDownloadWork.buildRequest()
        assertNotEquals(a.id, b.id)
        assertEquals(a.workSpec.workerClassName, b.workSpec.workerClassName)
    }

    @Test
    fun uniqueWorkName_isSharedByWorkerAndObserver() {
        // 등록(Worker)·관찰·취소가 모두 이 상수를 사용한다.
        assertEquals("sensevoice_model_download", SenseVoiceDownloadPolicy.UNIQUE_WORK_NAME)
        assertEquals(SenseVoiceDownloadPolicy.UNIQUE_WORK_NAME, SenseVoiceDownloadPolicy.UNIQUE_WORK_NAME.trim())
    }
}
