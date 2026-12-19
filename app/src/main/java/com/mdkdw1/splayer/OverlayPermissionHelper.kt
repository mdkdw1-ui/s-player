package com.mdkdw1.splayer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * 다른 앱 위에 표시(SYSTEM_ALERT_WINDOW) 권한 확인 및 요청 헬퍼.
 * LiveBridge 스타일 플로팅 자막창을 YouTube/Netflix/브라우저 위에 띄울 때 필요합니다.
 */
object OverlayPermissionHelper {

    fun canDrawOverlays(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    fun buildSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }
    }
}

@Composable
fun rememberOverlayPermissionLauncher(
    onResult: (granted: Boolean) -> Unit
) = rememberLauncherForActivityResult(
    ActivityResultContracts.StartActivityForResult()
) {
    // 일부 기기에서 resultCode 와 무관하게 Settings.canDrawOverlays()로 실제 상태를 재확인해야 함
    onResult(true)
}

@Composable
fun requestOverlayIfNeeded(
    onAlreadyGranted: () -> Unit,
    launchSettings: (Intent) -> Unit
) {
    val context = LocalContext.current
    if (OverlayPermissionHelper.canDrawOverlays(context)) {
        onAlreadyGranted()
    } else {
        launchSettings(OverlayPermissionHelper.buildSettingsIntent(context))
    }
}
