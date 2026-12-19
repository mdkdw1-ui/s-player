package com.mdkdw1.splayer

import android.app.Application

/**
 * v0.9.1: 앱 프로세스 시작 시 전역 크래시 로그 저장기([CrashLog])를 가장 먼저 설치한다.
 * 이후 어디서든 미처리 예외가 나면 `filesDir/last_crash.txt` 에 스택트레이스가 남는다.
 */
class SPlayerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            CrashLog.install(filesDir)
        } catch (_: Throwable) {
        }
    }
}
