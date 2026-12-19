package com.mdkdw1.splayer

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

@Composable
fun rememberCapturePermissionLauncher(
    onGranted: (resultCode: Int, data: Intent) -> Unit,
    onDenied: () -> Unit
) = rememberLauncherForActivityResult(
    ActivityResultContracts.StartActivityForResult()
) { result ->
    if (result.resultCode == Activity.RESULT_OK && result.data != null) {
        onGranted(result.resultCode, result.data!!)
    } else {
        onDenied()
    }
}

fun buildCaptureIntent(context: Context): Intent {
    val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE)
        as MediaProjectionManager
    return mpm.createScreenCaptureIntent()
}

/** 오디오 캡처 시작 흐름의 종류. */
enum class CaptureFlow { EXTERNAL_LIVE, CAPTURE_ONLY }

/** 현재 권한 상태 스냅샷 (순수 데이터 → JVM 단위 테스트 가능). */
data class PermissionSnapshot(
    val overlayGranted: Boolean,
    val recordAudioGranted: Boolean,
    val notificationsGranted: Boolean
)

/** 권한 게이트가 정한 다음 단계. */
enum class CaptureGateStep {
    WAIT_OVERLAY,
    WAIT_RECORD_AUDIO,
    WAIT_NOTIFICATIONS,
    LAUNCH_PROJECTION,
    BLOCKED_NO_RECORD_AUDIO
}

/**
 * v0.8.5 오디오 캡처 권한 게이트.
 *
 * AudioPlaybackCapture(AudioRecord)는 RECORD_AUDIO 런타임 권한이 없으면 생성/초기화에 실패해
 * "소리 대기 중..."에서 멈춘다. 매니페스트 선언만으로는 부족하므로 실행 중 권한을 게이트로 막는다.
 * 순서: ① 오버레이(SYSTEM_ALERT_WINDOW) → ② RECORD_AUDIO(필수) →
 *       ③ POST_NOTIFICATIONS(Android 13+, 선택) → ④ MediaProjection(화면·오디오 캡처 승인).
 */
object CaptureGate {
    /** Android 13 (Tiramisu) 부터 POST_NOTIFICATIONS 런타임 권한이 필요하다. */
    const val NOTIFICATION_PERMISSION_SDK = Build.VERSION_CODES.TIRAMISU

    fun nextStep(
        snapshot: PermissionSnapshot,
        sdkInt: Int,
        notificationsAsked: Boolean,
        recordAudioDeniedNow: Boolean = false
    ): CaptureGateStep = when {
        // ① 오버레이 권한이 없으면 먼저 허용 화면으로 보낸다.
        !snapshot.overlayGranted -> CaptureGateStep.WAIT_OVERLAY
        // ② RECORD_AUDIO 를 방금 거부했으면 더 진행하지 않고 안내 후 중단.
        recordAudioDeniedNow -> CaptureGateStep.BLOCKED_NO_RECORD_AUDIO
        // ② RECORD_AUDIO 미승인 → 즉시 런타임 요청.
        !snapshot.recordAudioGranted -> CaptureGateStep.WAIT_RECORD_AUDIO
        // ③ Android 13+ 알림 권한은 한 번만 물어보고, 거부돼도 캡처는 계속한다.
        sdkInt >= NOTIFICATION_PERMISSION_SDK && !snapshot.notificationsGranted && !notificationsAsked ->
            CaptureGateStep.WAIT_NOTIFICATIONS
        // ④ 마지막으로 MediaProjection(시스템 오디오 캡처) 승인 요청.
        else -> CaptureGateStep.LAUNCH_PROJECTION
    }

    fun needsRuntimeRequest(step: CaptureGateStep): Boolean = when (step) {
        CaptureGateStep.WAIT_OVERLAY,
        CaptureGateStep.WAIT_RECORD_AUDIO,
        CaptureGateStep.WAIT_NOTIFICATIONS -> true
        else -> false
    }

    /** 단계별 거부 안내 문구. 거부 안내가 필요 없는 단계는 null. */
    fun deniedMessage(step: CaptureGateStep): String? = when (step) {
        CaptureGateStep.WAIT_OVERLAY -> "오버레이 권한이 거부됨 — 다른 앱 위에 표시를 허용해야 합니다"
        CaptureGateStep.WAIT_RECORD_AUDIO, CaptureGateStep.BLOCKED_NO_RECORD_AUDIO ->
            "RECORD_AUDIO 권한이 거부됨 — 마이크 권한을 허용해야 시스템 소리를 캡처할 수 있습니다"
        else -> null
    }

    fun flowSummary(flow: CaptureFlow): String = when (flow) {
        CaptureFlow.EXTERNAL_LIVE -> "외부 브라우저/앱 실시간 자막"
        CaptureFlow.CAPTURE_ONLY -> "오디오 캡처"
    }
}

fun hasRecordAudioPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

fun hasNotificationPermission(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else true

fun currentPermissionSnapshot(context: Context): PermissionSnapshot = PermissionSnapshot(
    overlayGranted = OverlayPermissionHelper.canDrawOverlays(context),
    recordAudioGranted = hasRecordAudioPermission(context),
    notificationsGranted = hasNotificationPermission(context)
)

@Composable
fun rememberRecordAudioPermissionLauncher(onResult: (Boolean) -> Unit) =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onResult(granted)
    }

@Composable
fun rememberNotificationPermissionLauncher(onResult: (Boolean) -> Unit) =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onResult(granted)
    }
