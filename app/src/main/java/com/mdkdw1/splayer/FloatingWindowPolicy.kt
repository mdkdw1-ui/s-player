package com.mdkdw1.splayer

import kotlin.math.roundToInt

/**
 * v0.9.3 플로팅 자막창 리사이즈·스냅·투명도·실시간 상태 피드백 순수 정책.
 * Android 의존성 없음 → JVM 단위 테스트 대상.
 */
object FloatingWindowPolicy {

    const val MIN_WIDTH_FRACTION = 0.55f
    const val MAX_WIDTH_FRACTION = 1.0f
    const val WIDTH_STEP = 0.05f
    const val DEFAULT_WIDTH_FRACTION = 0.92f

    /** 창 전체 투명도 단계: 100% → 85% → 70% → 55% → 100% */
    val OPACITY_LEVELS: List<Float> = listOf(1.0f, 0.85f, 0.70f, 0.55f)
    const val DEFAULT_OPACITY = 1.0f

    /** 자막 최대 줄 수 단계: 1 → 2 → 3 → 4 → 1 */
    val MAX_LINES: List<Int> = listOf(1, 2, 3, 4)
    const val DEFAULT_MAX_LINES = 3

    enum class SnapSide(val label: String) {
        LEFT("왼쪽"), CENTER("가운데"), RIGHT("오른쪽")
    }

    fun clampWidthFraction(fraction: Float): Float {
        val v = if (fraction.isNaN()) DEFAULT_WIDTH_FRACTION else fraction
        return v.coerceIn(MIN_WIDTH_FRACTION, MAX_WIDTH_FRACTION)
    }

    /** 화면 폭 대비 비율 → 실제 창 폭(px). 최소 1px. */
    fun widthPx(screenWidthPx: Int, fraction: Float): Int {
        val sw = screenWidthPx.coerceAtLeast(1)
        val f = clampWidthFraction(fraction)
        return (sw * f).roundToInt().coerceIn(1, sw)
    }

    /** 폭 프리셋을 한 단계 키우거나(delta>0) 줄인다(delta<0). */
    fun stepWidthFraction(current: Float, delta: Float): Float =
        clampWidthFraction(clampWidthFraction(current) + delta)

    fun widthLabel(fraction: Float): String = "${(clampWidthFraction(fraction) * 100f).roundToInt()}%"

    fun nextOpacity(current: Float): Float {
        val v = if (current.isNaN()) DEFAULT_OPACITY else current.coerceIn(OPACITY_LEVELS.last(), OPACITY_LEVELS.first())
        for (i in OPACITY_LEVELS.indices) {
            if (v >= OPACITY_LEVELS[i] - 0.005f) {
                return OPACITY_LEVELS[(i + 1) % OPACITY_LEVELS.size]
            }
        }
        return OPACITY_LEVELS.first()
    }

    fun opacityLabel(opacity: Float): String {
        val v = if (opacity.isNaN()) DEFAULT_OPACITY else opacity.coerceIn(0f, 1f)
        return "${(v * 100f).roundToInt()}%"
    }

    fun nextMaxLines(current: Int): Int {
        val idx = MAX_LINES.indexOfFirst { it >= current }.let { if (it < 0) MAX_LINES.lastIndex else it }
        return MAX_LINES[(idx + 1) % MAX_LINES.size]
    }

    fun maxLinesLabel(lines: Int): String = "${lines.coerceIn(1, 4)}줄"

    /**
     * WindowManager.LayoutParams.gravity = BOTTOM|CENTER_HORIZONTAL 일 때의 x 오프셋.
     * LEFT -> 왼쪽 끝(여백 marginPx), RIGHT -> 오른쪽 끝, CENTER -> 0.
     */
    fun snapX(side: SnapSide, screenWidthPx: Int, windowWidthPx: Int, marginPx: Int = 0): Int {
        val half = ((screenWidthPx.coerceAtLeast(0) - windowWidthPx.coerceAtLeast(0)) / 2) - marginPx.coerceAtLeast(0)
        val offset = half.coerceAtLeast(0)
        return when (side) {
            SnapSide.LEFT -> -offset
            SnapSide.CENTER -> 0
            SnapSide.RIGHT -> offset
        }
    }

    /** 현재 x 오프셋에서 가장 가까운 스냅 위치. */
    fun nearestSnap(x: Int, screenWidthPx: Int, windowWidthPx: Int): SnapSide {
        val left = snapX(SnapSide.LEFT, screenWidthPx, windowWidthPx)
        val center = 0
        val right = snapX(SnapSide.RIGHT, screenWidthPx, windowWidthPx)
        val candidates = listOf(SnapSide.LEFT to kotlin.math.abs(x - left), SnapSide.CENTER to kotlin.math.abs(x - center), SnapSide.RIGHT to kotlin.math.abs(x - right))
        return candidates.minByOrNull { it.second }?.first ?: SnapSide.CENTER
    }

    /** 드래그 중 x 오프셋을 화면 밖으로 나가지 않게 제한한다. */
    fun clampX(x: Int, screenWidthPx: Int, windowWidthPx: Int, marginPx: Int = 0): Int {
        val maxOffset = ((screenWidthPx.coerceAtLeast(0) - windowWidthPx.coerceAtLeast(0)) / 2 - marginPx.coerceAtLeast(0)).coerceAtLeast(0)
        return x.coerceIn(-maxOffset, maxOffset)
    }

    fun snapSideFromName(name: String?): SnapSide =
        SnapSide.entries.firstOrNull { it.name == name } ?: SnapSide.CENTER

    // ===== 실시간 상태 피드백 =====
    /** 플로팅 창 헤더에 표시할 실시간 엔진 상태 문구. null 이면 숨김. */
    fun liveStageLabel(stage: String, message: String = ""): String? = when (stage) {
        "listening" -> "🎧 듣는 중"
        "transcribing" -> "📝 인식 중"
        "translating" -> "🌐 번역 중"
        "error" -> "⚠ " + message.trim().ifBlank { "오류" }.take(20)
        else -> null
    }

    fun isLiveStageError(stage: String): Boolean = stage == "error"

    /** 상태 문구 색(어두운 유리 배경 위 고대비). */
    fun liveStageColor(stage: String): Int = when (stage) {
        "listening" -> UiStyle.LIVE_GREEN
        "transcribing" -> UiStyle.ACCENT_SKY
        "translating" -> UiStyle.ACCENT_AMBER
        "error" -> UiStyle.LIVE_RED
        else -> UiStyle.TEXT_TERTIARY
    }

    /** 폭/투명도/줄 수 변경 시 헤더에 잠깐 띄우는 피드백 문구. */
    fun resizeFeedback(widthFraction: Float): String = "폭 ${widthLabel(widthFraction)}"
    fun opacityFeedback(opacity: Float): String = "창 투명도 ${opacityLabel(opacity)}"
    fun linesFeedback(lines: Int): String = "자막 ${maxLinesLabel(lines)}"
    fun snapFeedback(side: SnapSide): String = "위치 ${side.label} 스냅"
    fun statusFeedback(widthFraction: Float, opacity: Float, lines: Int): String =
        "폭 ${widthLabel(widthFraction)} · 투명도 ${opacityLabel(opacity)} · ${maxLinesLabel(lines)}"
}
