package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.8.5 오디오 캡처 권한 게이트(오버레이 → RECORD_AUDIO → 알림 → MediaProjection) 상태 전환 테스트.
 */
class CaptureGateTest {

    private fun snap(overlay: Boolean = true, record: Boolean = true, notif: Boolean = true) =
        PermissionSnapshot(overlay, record, notif)

    @Test
    fun missingOverlay_requestsOverlayFirst() {
        assertEquals(
            CaptureGateStep.WAIT_OVERLAY,
            CaptureGate.nextStep(snap(overlay = false, record = false, notif = false), 34, notificationsAsked = false)
        )
    }

    @Test
    fun overlayGranted_recordAudioMissing_requestsRecordAudio() {
        assertEquals(
            CaptureGateStep.WAIT_RECORD_AUDIO,
            CaptureGate.nextStep(snap(record = false, notif = false), 34, notificationsAsked = false)
        )
        // Android 13 미만이라도 RECORD_AUDIO 는 필수 게이트
        assertEquals(
            CaptureGateStep.WAIT_RECORD_AUDIO,
            CaptureGate.nextStep(snap(record = false, notif = false), 30, notificationsAsked = false)
        )
    }

    @Test
    fun recordAudioGranted_sdkBelow33_launchesProjectionWithoutNotificationStep() {
        assertEquals(
            CaptureGateStep.LAUNCH_PROJECTION,
            CaptureGate.nextStep(snap(notif = false), 32, notificationsAsked = false)
        )
    }

    @Test
    fun sdk33_notificationsMissing_requestsOnceThenProceeds() {
        assertEquals(
            CaptureGateStep.WAIT_NOTIFICATIONS,
            CaptureGate.nextStep(snap(notif = false), 33, notificationsAsked = false)
        )
        assertEquals(
            CaptureGateStep.LAUNCH_PROJECTION,
            CaptureGate.nextStep(snap(notif = false), 33, notificationsAsked = true)
        )
    }

    @Test
    fun notificationsGranted_skipsNotificationPrompt() {
        assertEquals(
            CaptureGateStep.LAUNCH_PROJECTION,
            CaptureGate.nextStep(snap(), 34, notificationsAsked = false)
        )
    }

    @Test
    fun recordAudioDeniedNow_blocksEvenWhenSnapshotStale() {
        assertEquals(
            CaptureGateStep.BLOCKED_NO_RECORD_AUDIO,
            CaptureGate.nextStep(snap(record = false), 34, notificationsAsked = false, recordAudioDeniedNow = true)
        )
    }

    @Test
    fun recordAudioDeniedNow_stillRequiresOverlayFirst() {
        assertEquals(
            CaptureGateStep.WAIT_OVERLAY,
            CaptureGate.nextStep(
                snap(overlay = false, record = false),
                34,
                notificationsAsked = false,
                recordAudioDeniedNow = true
            )
        )
    }

    @Test
    fun fullHappyPathSequence_onAndroid14() {
        // ① 오버레이 없음 → 오버레이 설정 화면
        assertEquals(
            CaptureGateStep.WAIT_OVERLAY,
            CaptureGate.nextStep(PermissionSnapshot(false, false, false), 34, false)
        )
        // ② 오버레이 허용 → RECORD_AUDIO 런타임 요청
        assertEquals(
            CaptureGateStep.WAIT_RECORD_AUDIO,
            CaptureGate.nextStep(PermissionSnapshot(true, false, false), 34, false)
        )
        // ③ RECORD_AUDIO 허용 → 알림 권한 요청 (Android 13+)
        assertEquals(
            CaptureGateStep.WAIT_NOTIFICATIONS,
            CaptureGate.nextStep(PermissionSnapshot(true, true, false), 34, false)
        )
        // ④ 알림 결과와 무관하게 MediaProjection 승인 요청
        assertEquals(
            CaptureGateStep.LAUNCH_PROJECTION,
            CaptureGate.nextStep(PermissionSnapshot(true, true, false), 34, true)
        )
    }

    @Test
    fun notificationDenied_stillProceedsToProjection() {
        val step = CaptureGate.nextStep(snap(record = true, notif = false), 34, notificationsAsked = true)
        assertEquals(CaptureGateStep.LAUNCH_PROJECTION, step)
    }

    @Test
    fun needsRuntimeRequest_onlyForWaitSteps() {
        assertTrue(CaptureGate.needsRuntimeRequest(CaptureGateStep.WAIT_OVERLAY))
        assertTrue(CaptureGate.needsRuntimeRequest(CaptureGateStep.WAIT_RECORD_AUDIO))
        assertTrue(CaptureGate.needsRuntimeRequest(CaptureGateStep.WAIT_NOTIFICATIONS))
        assertFalse(CaptureGate.needsRuntimeRequest(CaptureGateStep.LAUNCH_PROJECTION))
        assertFalse(CaptureGate.needsRuntimeRequest(CaptureGateStep.BLOCKED_NO_RECORD_AUDIO))
    }

    @Test
    fun deniedMessage_explainsRequiredPermissions() {
        val overlay = CaptureGate.deniedMessage(CaptureGateStep.WAIT_OVERLAY)
        val record = CaptureGate.deniedMessage(CaptureGateStep.WAIT_RECORD_AUDIO)
        val blocked = CaptureGate.deniedMessage(CaptureGateStep.BLOCKED_NO_RECORD_AUDIO)
        assertNotNull(overlay)
        assertTrue(overlay!!.contains("오버레이"))
        assertNotNull(record)
        assertTrue(record!!.contains("RECORD_AUDIO"))
        assertNotNull(blocked)
        assertTrue(blocked!!.contains("RECORD_AUDIO"))
        assertNull(CaptureGate.deniedMessage(CaptureGateStep.WAIT_NOTIFICATIONS))
        assertNull(CaptureGate.deniedMessage(CaptureGateStep.LAUNCH_PROJECTION))
    }

    @Test
    fun notificationPermissionThreshold_isAndroid13() {
        assertEquals(33, CaptureGate.NOTIFICATION_PERMISSION_SDK)
    }

    @Test
    fun flowSummary_distinguishesFlows() {
        assertNotEquals(
            CaptureGate.flowSummary(CaptureFlow.EXTERNAL_LIVE),
            CaptureGate.flowSummary(CaptureFlow.CAPTURE_ONLY)
        )
        assertTrue(CaptureGate.flowSummary(CaptureFlow.EXTERNAL_LIVE).contains("실시간"))
        assertTrue(CaptureGate.flowSummary(CaptureFlow.CAPTURE_ONLY).contains("캡처"))
    }
}
