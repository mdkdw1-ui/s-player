package com.mdkdw1.splayer

import android.content.Context

/**
 * v0.9.5: SenseVoice 오프라인 STT 관련 설정 저장소.
 * - 엔진 모드(AUTO: Groq 우선 + SenseVoice 자동 폴백 / OFFLINE: SenseVoice 오프라인 우선)
 */
object SenseVoicePrefs {

    private const val PREFS = "splayer_sensevoice"
    private const val KEY_MODE = "stt_engine_mode"

    fun getMode(context: Context): SttEngineMode {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODE, null)
        return SttEngineMode.fromPref(raw)
    }

    fun setMode(context: Context, mode: SttEngineMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, mode.prefValue)
            .apply()
    }
}
