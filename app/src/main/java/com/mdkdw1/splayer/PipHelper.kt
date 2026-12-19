package com.mdkdw1.splayer

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational

/**
 * v0.9.3 PIP(화면 속 화면) 진입 헬퍼.
 * MainActivity.onUserLeaveHint 자동 전환과 플레이어 화면의 [🪟 PIP] 즉시 진입 버튼이 함께 쓴다.
 */
object PipHelper {
    private const val TAG = "PIP"

    fun hasPipFeature(context: Context): Boolean = try {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    } catch (_: Throwable) {
        false
    }

    fun canEnterNow(context: Context, activity: Activity?): Boolean {
        if (activity == null) return false
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            try { activity.isInPictureInPictureMode } catch (_: Throwable) { false }
        return PlaybackFeaturePolicy.canEnterPip(Build.VERSION.SDK_INT, hasPipFeature(context), inPip)
    }

    /** 즉시 PIP 모드로 전환. 성공하면 true. 어떤 예외도 앱을 죽이지 않는다. */
    fun enter(activity: Activity?): Boolean {
        val act = activity ?: return false
        return try {
            if (!canEnterNow(act, act)) {
                LogBus.log(TAG, "PIP 진입 불가(미지원/이미 PIP)")
                return false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(
                        Rational(
                            PlaybackFeaturePolicy.pipAspectWidth(),
                            PlaybackFeaturePolicy.pipAspectHeight()
                        )
                    )
                    .build()
                val ok = act.enterPictureInPictureMode(params)
                LogBus.log(TAG, if (ok) "PIP 모드 진입 요청 성공" else "PIP 모드 진입 거부됨")
                ok
            } else {
                false
            }
        } catch (t: Throwable) {
            LogBus.log(TAG, "PIP 진입 실패: ${t.message ?: t.javaClass.simpleName}")
            false
        }
    }

    fun fromContext(context: Context?): Activity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }
}
