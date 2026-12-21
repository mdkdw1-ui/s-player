package com.mdkdw1.splayer

import android.content.Context
import kotlin.math.roundToInt

/** v0.9.3: 자막 세로 위치. */
enum class SubtitlePosition(val label: String) {
    BOTTOM("하단"),
    MIDDLE("중앙"),
    TOP("상단");

    fun next(): SubtitlePosition = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String?): SubtitlePosition =
            entries.firstOrNull { it.name == name } ?: BOTTOM
    }
}

/**
 * v0.9.3 자막 스타일 커스터마이징 설정.
 *
 * - 이중 자막(원문 + 번역 동시 표시) 토글
 * - 글자 크기 배율(70% ~ 160%)
 * - 배경 투명도(0% ~ 100% → 배경 알파 0~255)
 * - 세로 위치(상단·중앙·하단)
 * - 최대 줄 수(1~3줄)
 *
 * 순수 Kotlin(Android 의존성 없음)이라 JVM 단위 테스트에서 그대로 검증한다.
 */
data class SubtitleStyleConfig(
    val fontScale: Float = DEFAULT_FONT_SCALE,
    val backgroundOpacity: Float = DEFAULT_BACKGROUND_OPACITY,
    val position: SubtitlePosition = SubtitlePosition.BOTTOM,
    val maxLines: Int = DEFAULT_MAX_LINES,
    val dualSubtitle: Boolean = true
) {
    /** 범위를 벗어난 값(NaN 포함)을 안전한 기본값으로 정규화한다. */
    fun normalized(): SubtitleStyleConfig = copy(
        fontScale = if (fontScale.isNaN()) DEFAULT_FONT_SCALE else fontScale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE),
        backgroundOpacity = if (backgroundOpacity.isNaN()) DEFAULT_BACKGROUND_OPACITY
        else backgroundOpacity.coerceIn(MIN_BACKGROUND_OPACITY, MAX_BACKGROUND_OPACITY),
        maxLines = maxLines.coerceIn(MIN_LINES, MAX_LINES)
    )

    /** 0~255 배경 알파. */
    fun backgroundAlpha(): Int = (normalized().backgroundOpacity * 255f).roundToInt().coerceIn(0, 255)

    /** 딥 네이비(0x0B1126) 배경 + 설정 알파. */
    fun backgroundArgb(): Int = (backgroundAlpha() shl 24) or BACKGROUND_RGB

    /** Compose 오버레이 번역문 글자 크기(sp). 기본 19sp 기준. */
    fun translatedFontSp(baseSp: Int = 19): Float =
        (baseSp * normalized().fontScale).coerceAtLeast(9f)

    /** Compose 오버레이 원문 글자 크기(sp). 기본 13sp 기준. */
    fun originalFontSp(baseSp: Int = 13): Float =
        (baseSp * normalized().fontScale).coerceAtLeast(8f)

    /** 세로 위치 비율(0=화면 맨 위, 1=화면 맨 아래). Compose 오버레이 정렬·패딩 계산용. */
    fun anchorFraction(): Float = when (position) {
        SubtitlePosition.TOP -> 0.16f
        SubtitlePosition.MIDDLE -> 0.50f
        SubtitlePosition.BOTTOM -> 0.86f
    }

    /** ExoPlayer PlayerView 내장 자막(SubtitleView)의 setBottomPaddingFraction 값. */
    fun bottomPaddingFraction(): Float = when (position) {
        SubtitlePosition.TOP -> 0.68f
        SubtitlePosition.MIDDLE -> 0.38f
        SubtitlePosition.BOTTOM -> 0.08f
    }

    /** 이중 자막이 꺼져 있으면 원문을 숨긴다(번역문만 표시). */
    fun showOriginalLine(): Boolean = normalized().dualSubtitle

    fun fontScaleLabel(): String = "${(normalized().fontScale * 100f).roundToInt()}%"
    fun backgroundLabel(): String = "${(normalized().backgroundOpacity * 100f).roundToInt()}%"
    fun positionLabel(): String = position.label
    fun maxLinesLabel(): String = "${normalized().maxLines}줄"
    fun dualLabel(): String = if (normalized().dualSubtitle) "원문+번역" else "번역만"

    companion object {
        const val MIN_FONT_SCALE = 0.7f
        const val MAX_FONT_SCALE = 1.6f
        const val DEFAULT_FONT_SCALE = 1.0f

        const val MIN_BACKGROUND_OPACITY = 0f
        const val MAX_BACKGROUND_OPACITY = 1f
        const val DEFAULT_BACKGROUND_OPACITY = 0.78f

        const val MIN_LINES = 1
        const val MAX_LINES = 3
        const val DEFAULT_MAX_LINES = 2

        /** 딥 네이비 RGB (알파 제외). */
        const val BACKGROUND_RGB = 0x000B1126

        val DEFAULT = SubtitleStyleConfig()

        /** 글자 크기 프리셋 순환: 0.8x(기본 1.0) → 1.0 → 1.25 → 1.5 → 0.8 */
        val FONT_SCALE_PRESETS: List<Float> = listOf(0.8f, 1.0f, 1.25f, 1.5f)

        fun nextFontScale(current: Float): Float {
            val v = if (current.isNaN()) DEFAULT_FONT_SCALE else current.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
            val idx = FONT_SCALE_PRESETS.indices.minByOrNull { kotlin.math.abs(FONT_SCALE_PRESETS[it] - v) } ?: 1
            return FONT_SCALE_PRESETS[(idx + 1) % FONT_SCALE_PRESETS.size]
        }

        /** 배경 투명도 프리셋 순환: 78% → 45% → 0%(투명) → 78% */
        fun nextBackgroundOpacity(current: Float): Float {
            val v = if (current.isNaN()) DEFAULT_BACKGROUND_OPACITY
            else current.coerceIn(MIN_BACKGROUND_OPACITY, MAX_BACKGROUND_OPACITY)
            return when {
                v >= 0.72f -> 0.45f
                v >= 0.30f -> 0f
                else -> DEFAULT_BACKGROUND_OPACITY
            }
        }

        /** 줄 수 순환: 1 → 2 → 3 → 1 */
        fun nextMaxLines(current: Int): Int =
            (current.coerceIn(MIN_LINES, MAX_LINES) % MAX_LINES) + 1
    }
}

/** Android SharedPreferences 저장/복원. 순수 정규화는 [SubtitleStyleConfig] 가 담당한다. */
object SubtitleStylePrefs {
    private const val PREFS = "splayer_style"
    private const val KEY_FONT_SCALE = "font_scale"
    private const val KEY_BG_OPACITY = "bg_opacity"
    private const val KEY_POSITION = "position"
    private const val KEY_MAX_LINES = "max_lines"
    private const val KEY_DUAL = "dual_subtitle"
    // v0.9.6: 문맥 이어 번역 ON/OFF (기본 ON)
    private const val KEY_SENTENCE_CONTEXT = "sentence_context_enabled"

    fun load(context: Context): SubtitleStyleConfig {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cfg = SubtitleStyleConfig(
            fontScale = p.getFloat(KEY_FONT_SCALE, SubtitleStyleConfig.DEFAULT_FONT_SCALE),
            backgroundOpacity = p.getFloat(KEY_BG_OPACITY, SubtitleStyleConfig.DEFAULT_BACKGROUND_OPACITY),
            position = SubtitlePosition.fromName(p.getString(KEY_POSITION, SubtitlePosition.BOTTOM.name)),
            maxLines = p.getInt(KEY_MAX_LINES, SubtitleStyleConfig.DEFAULT_MAX_LINES),
            dualSubtitle = p.getBoolean(KEY_DUAL, true)
        )
        return cfg.normalized()
    }

    fun save(context: Context, config: SubtitleStyleConfig): SubtitleStyleConfig {
        val c = config.normalized()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_FONT_SCALE, c.fontScale)
            .putFloat(KEY_BG_OPACITY, c.backgroundOpacity)
            .putString(KEY_POSITION, c.position.name)
            .putInt(KEY_MAX_LINES, c.maxLines)
            .putBoolean(KEY_DUAL, c.dualSubtitle)
            .apply()
        return c
    }

    /** v0.9.6: 문맥 이어 번역(미완결 문장 + 다음 발화를 합쳐 재번역) ON/OFF — 기본값 true. */
    fun isSentenceContextEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_SENTENCE_CONTEXT, true)

    fun setSentenceContextEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_SENTENCE_CONTEXT, enabled)
            .apply()
    }
}
