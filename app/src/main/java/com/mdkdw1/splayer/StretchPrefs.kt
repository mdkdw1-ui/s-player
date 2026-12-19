package com.mdkdw1.splayer

import android.content.Context

/**
 * 역배속 보정 배속을 SharedPreferences("splayer_overlay_prefs")에 저장·복원한다.
 * 플로팅 자막창과 플레이어 화면이 같은 키를 공유한다.
 */
object StretchPrefs {

    private const val PREFS = "splayer_overlay_prefs"
    private const val KEY_SPEED_CORRECTION = "speed_correction"

    /** 저장된 값을 읽어 전역 [SpeedCorrection.current] 에도 반영한다. */
    fun load(context: Context): Float {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = p.getFloat(KEY_SPEED_CORRECTION, 1.0f)
        return SpeedCorrection.update(saved)
    }

    /** 값을 정규화해 저장하고 전역 상태도 갱신한다. */
    fun save(context: Context, speed: Float): Float {
        val v = SpeedCorrection.update(speed)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_SPEED_CORRECTION, v)
            .apply()
        return v
    }

    /** 다음 프리셋으로 순환하고 저장한다. */
    fun cycleAndSave(context: Context): Float {
        val v = SpeedCorrection.update(SpeedCorrection.next(SpeedCorrection.current))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_SPEED_CORRECTION, v)
            .apply()
        return v
    }
}
