package com.mdkdw1.splayer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize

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
}
