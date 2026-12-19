package com.mdkdw1.splayer

import kotlin.math.abs
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 외부 브라우저/앱 배속 재생(1.25x ~ 4.0x)에 맞춘 **역배속(1.0x 되돌림) 보정** 상태.
 *
 * - UI(플로팅 자막창 버튼 / 플레이어 화면 카드)는 [next]·[update] 로 값을 바꾸고
 * - LiveSttEngine 은 [current] 를 읽어 AudioPlaybackCapture 오디오에 TimeStretcher 를 적용한다.
 *
 * v0.8.3: 고배속(2.5x / 3.0x / 4.0x) 프리셋까지 확장.
 * 순수 Kotlin(Android 의존성 없음)이라 JVM 단위 테스트에서 상태 연동을 검증할 수 있다.
 * SharedPreferences 저장/복원은 [StretchPrefs] 가 담당한다.
 */
object SpeedCorrection {

    /** 순환 버튼 순서: 1.0x → 1.25x → 1.5x → 2.0x → 2.5x → 3.0x → 4.0x → 1.0x */
    val PRESETS: List<Float> = listOf(1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f)

    /** 지원하는 최대 역배속 보정 값. */
    const val MAX_PRESET: Float = 4.0f

    /** TimeStretcher 바이패스 임계값과 동일. */
    const val BYPASS_THRESHOLD = 1.02f

    /** 현재 적용 중인 보정 배속 (전역 상태, 프로세스 내 즉시 공유). */
    @Volatile
    var current: Float = 1.0f
        private set

    /** 값이 실제로 바뀔 때 UI/엔진 레이어에 즉시 알리는 리스너들. */
    private val listeners = CopyOnWriteArraySet<(Float) -> Unit>()

    fun addListener(listener: (Float) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Float) -> Unit) {
        listeners.remove(listener)
    }

    /** 임의 값을 가장 가까운 프리셋으로 맞춘다. */
    fun normalize(speed: Float): Float {
        if (speed.isNaN()) return 1.0f
        var best = PRESETS[0]
        var bestDiff = Float.MAX_VALUE
        for (p in PRESETS) {
            val d = abs(p - speed)
            if (d < bestDiff) {
                bestDiff = d
                best = p
            }
        }
        return best
    }

    /** 다음 프리셋 값 (1.0x → 1.25x → 1.5x → 2.0x → 2.5x → 3.0x → 4.0x → 1.0x). */
    fun next(speed: Float): Float {
        val cur = normalize(speed)
        val idx = PRESETS.indexOf(cur).let { if (it < 0) 0 else it }
        return PRESETS[(idx + 1) % PRESETS.size]
    }

    /** 전역 상태를 갱신하고 정규화된 값을 돌려준다. 값이 바뀌면 리스너에 통지한다. */
    fun update(speed: Float): Float {
        val v = normalize(speed)
        val changed = abs(v - current) > 0.0001f
        current = v
        if (changed) {
            for (l in listeners) {
                try {
                    l(v)
                } catch (_: Exception) {
                }
            }
        }
        return current
    }

    /** 전역 상태를 다음 프리셋으로 순환시킨다. */
    fun cycle(): Float = update(next(current))

    /** 1.0x 보다 크면 보정이 실제로 동작 중(타임 스트레처 활성)이다. */
    fun isActive(speed: Float): Boolean = speed > BYPASS_THRESHOLD

    /** 표시용 짧은 라벨: "1.0x" / "1.25x" / "1.5x" / "2.0x" / "2.5x" / "3.0x" / "4.0x" */
    fun label(speed: Float): String {
        val v = normalize(speed)
        return when (v) {
            1.25f -> "1.25x"
            1.5f -> "1.5x"
            2.0f -> "2.0x"
            2.5f -> "2.5x"
            3.0f -> "3.0x"
            4.0f -> "4.0x"
            else -> "1.0x"
        }
    }

    /** 버튼/배지용 라벨: 보정 중이면 "1.5x 보정", 아니면 "1.0x" */
    fun buttonLabel(speed: Float): String {
        val v = normalize(speed)
        return if (isActive(v)) "${label(v)} 보정" else "1.0x"
    }
}
