package com.mdkdw1.splayer

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // v0.9.1: Application 초기화가 지나갔더라도 전역 크래시 로그 저장기를 보장한다(중복 설치 무해).
        try {
            CrashLog.install(filesDir)
        } catch (_: Throwable) {
        }
        setContent {
            SPlayerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = SPalette.BgDeep
                ) {
                    PlayerScreen()
                }
            }
        }
    }

    /**
     * v0.9.3: PIP(화면 속 화면) 자동 전환.
     * 설정에서 PIP 가 켜져 있고 기기가 지원하면, 홈으로 나가는 순간 작은 화면으로 이어 재생한다.
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        try {
            val enabled = WebPrefs.isPipEnabled(this)
            val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                try { isInPictureInPictureMode } catch (_: Throwable) { false }
            if (PlaybackFeaturePolicy.shouldAutoEnterPip(enabled, Build.VERSION.SDK_INT, PipHelper.hasPipFeature(this), inPip)) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val params = PictureInPictureParams.Builder()
                        .setAspectRatio(
                            Rational(
                                PlaybackFeaturePolicy.pipAspectWidth(),
                                PlaybackFeaturePolicy.pipAspectHeight()
                            )
                        )
                        .build()
                    val ok = enterPictureInPictureMode(params)
                    LogBus.log("PIP", if (ok) "홈 이동 → PIP 자동 전환" else "PIP 자동 전환 거부됨")
                }
            }
        } catch (t: Throwable) {
            LogBus.log("PIP", "PIP 자동 전환 실패: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        try {
            LogBus.log("PIP", if (isInPictureInPictureMode) "PIP 모드 시작" else "PIP 모드 종료")
        } catch (_: Throwable) {
        }
    }
}
