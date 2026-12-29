package com.mdkdw1.splayer

import android.content.Context
import java.util.concurrent.CopyOnWriteArraySet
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
 * v0.9.8: 자막 표시 모드 — 원문과 번역 중 무엇을 어떻게 보여줄지 3단계로 고른다.
 * - [DUAL] 원문 + 번역 (기본, 기존 v0.9.3 이중 자막과 동일)
 * - [TRANSLATED_ONLY] 번역만
 * - [ORIGINAL_ONLY] 원문만
 *
 * 인앱 자막 오버레이·플로팅 자막·외부 브라우저/앱 실시간 캡처가 모두 이 모드를 공유한다.
 * 순수 Kotlin — JVM 단위 테스트 가능.
 */
enum class SubtitleDisplayMode(val label: String, val shortLabel: String) {
    DUAL("원문+번역", "이중"),
    TRANSLATED_ONLY("번역만", "번역"),
    ORIGINAL_ONLY("원문만", "원문");

    fun next(): SubtitleDisplayMode = entries[(ordinal + 1) % entries.size]

    /** 이 모드에서 큰(주) 줄에 표시할 텍스트. 번역이 아직 비어 있으면 원문으로 폴백한다. */
    fun primaryText(original: String, translated: String): String {
        val picked = when (this) {
            DUAL, TRANSLATED_ONLY -> translated.ifBlank { original }
            ORIGINAL_ONLY -> original.ifBlank { translated }
        }
        return if (picked.isBlank()) "" else picked
    }

    /** 큰 줄 위에 작은 원문 줄을 따로 함께 보여줄지 — 이중 자막이고 원문·번역이 모두 있을 때만. */
    fun shouldShowOriginalSubline(original: String, translated: String): Boolean =
        this == DUAL && original.isNotBlank() && translated.isNotBlank()

    companion object {
        fun fromName(name: String?): SubtitleDisplayMode =
            entries.firstOrNull { it.name == name } ?: DUAL

        /** v0.9.3~v0.9.7 저장값(dualSubtitle: Boolean)을 3단계 모드로 이어받는다. */
        fun fromLegacyDual(dual: Boolean): SubtitleDisplayMode =
            if (dual) DUAL else TRANSLATED_ONLY
    }
}

/**
 * v0.9.3 자막 스타일 커스터마이징 설정.
 *
 * - v0.9.8 표시 모드(원문+번역 / 번역만 / 원문만)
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
    /** v0.9.8: 자막 표시 모드(기본 원문+번역). */
    val displayMode: SubtitleDisplayMode = SubtitleDisplayMode.DUAL
) {
    /** v0.9.3 호환: 이중 자막(원문+번역) 여부. */
    val dualSubtitle: Boolean
        get() = normalized().displayMode == SubtitleDisplayMode.DUAL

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

    /** 번역만 모드가 아니면 원문을 표시한다(이중 자막 또는 원문만). */
    fun showOriginalLine(): Boolean = normalized().displayMode != SubtitleDisplayMode.TRANSLATED_ONLY

    fun fontScaleLabel(): String = "${(normalized().fontScale * 100f).roundToInt()}%"
    fun backgroundLabel(): String = "${(normalized().backgroundOpacity * 100f).roundToInt()}%"
    fun positionLabel(): String = position.label
    fun maxLinesLabel(): String = "${normalized().maxLines}줄"

    /** v0.9.8: 현재 표시 모드 라벨("원문+번역" / "번역만" / "원문만"). 이전 이름(dualLabel) 호환. */
    fun dualLabel(): String = normalized().displayMode.label

    fun displayModeLabel(): String = normalized().displayMode.label

    /** v0.9.13: 현재 설정이 [preset] 과 같은 값인지(정규화 후 모든 필드 비교). */
    fun matchesPreset(preset: SubtitlePreset): Boolean {
        val a = normalized()
        val b = preset.config.normalized()
        return a.fontScale == b.fontScale &&
            a.backgroundOpacity == b.backgroundOpacity &&
            a.position == b.position &&
            a.maxLines == b.maxLines &&
            a.displayMode == b.displayMode
    }

    /** v0.9.13: 지금 설정과 일치하는 프리셋(없으면 null). */
    fun activePreset(): SubtitlePreset? = SubtitlePreset.entries.firstOrNull { matchesPreset(it) }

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

/**
 * v0.9.13: 자막 스타일을 한 번에 바꾸는 프리셋 — 슬라이더를 하나씩 만지지 않아도
 * 상황(영화·강의·작은 화면·원문만)에 맞는 크기·배경·줄 수·표시 모드를 적용한다.
 */
enum class SubtitlePreset(val label: String, val description: String, val config: SubtitleStyleConfig) {
    CINEMA("🎬 시네마", "기본 자막 스타일",
        SubtitleStyleConfig(fontScale = 1.0f, backgroundOpacity = 0.78f, position = SubtitlePosition.BOTTOM, maxLines = 2, displayMode = SubtitleDisplayMode.DUAL)),
    CLEAR("✨ 선명하게", "큰 글자·진한 배경",
        SubtitleStyleConfig(fontScale = 1.25f, backgroundOpacity = 0.95f, position = SubtitlePosition.BOTTOM, maxLines = 2, displayMode = SubtitleDisplayMode.DUAL)),
    COMPACT("🔹 작게", "한 줄·옅은 배경",
        SubtitleStyleConfig(fontScale = 0.8f, backgroundOpacity = 0.45f, position = SubtitlePosition.BOTTOM, maxLines = 1, displayMode = SubtitleDisplayMode.DUAL)),
    ORIGINAL("📝 원문만", "번역 없이 원문만",
        SubtitleStyleConfig(fontScale = 1.0f, backgroundOpacity = 0.78f, position = SubtitlePosition.BOTTOM, maxLines = 2, displayMode = SubtitleDisplayMode.ORIGINAL_ONLY)),
    TOP_CLEAR("⬆ 상단 선명", "큰 글자·상단 고정",
        SubtitleStyleConfig(fontScale = 1.25f, backgroundOpacity = 0.85f, position = SubtitlePosition.TOP, maxLines = 2, displayMode = SubtitleDisplayMode.DUAL))
}

/** Android SharedPreferences 저장/복원. 순수 정규화는 [SubtitleStyleConfig] 가 담당한다. */
object SubtitleStylePrefs {
    private const val PREFS = "splayer_style"
    private const val KEY_FONT_SCALE = "font_scale"
    private const val KEY_BG_OPACITY = "bg_opacity"
    private const val KEY_POSITION = "position"
    private const val KEY_MAX_LINES = "max_lines"
    private const val KEY_DUAL = "dual_subtitle"
    // v0.9.8: 3단계 표시 모드(DUAL / TRANSLATED_ONLY / ORIGINAL_ONLY) — 단일 저장소.
    private const val KEY_DISPLAY_MODE = "display_mode"
    // v0.9.6: 문맥 이어 번역 ON/OFF (기본 ON)
    private const val KEY_SENTENCE_CONTEXT = "sentence_context_enabled"
    // v0.9.9: 번역 방식(하이브리드/온라인/로컬) — 기본 하이브리드
    private const val KEY_TRANSLATION_MODE = "translation_mode"

    // v0.9.8: 플로팅 자막창 버튼 등 다른 화면에서 바뀐 스타일을 ViewModel 에 즉시 알린다.
    private val listeners = CopyOnWriteArraySet<(SubtitleStyleConfig) -> Unit>()

    fun addListener(listener: (SubtitleStyleConfig) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (SubtitleStyleConfig) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyChanged(config: SubtitleStyleConfig) {
        for (l in listeners) {
            try {
                l(config)
            } catch (_: Throwable) {
            }
        }
    }

    /** v0.9.8: 표시 모드가 이 저장소('splayer_style')에 이미 저장돼 있는지(레거시 dual 포함). */
    fun hasStoredDisplayMode(context: Context): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return p.contains(KEY_DISPLAY_MODE) || p.contains(KEY_DUAL)
    }

    fun load(context: Context): SubtitleStyleConfig {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val mode = when {
            p.contains(KEY_DISPLAY_MODE) ->
                SubtitleDisplayMode.fromName(p.getString(KEY_DISPLAY_MODE, SubtitleDisplayMode.DUAL.name))
            p.contains(KEY_DUAL) ->
                SubtitleDisplayMode.fromLegacyDual(p.getBoolean(KEY_DUAL, true))
            else -> SubtitleDisplayMode.DUAL
        }
        val cfg = SubtitleStyleConfig(
            fontScale = p.getFloat(KEY_FONT_SCALE, SubtitleStyleConfig.DEFAULT_FONT_SCALE),
            backgroundOpacity = p.getFloat(KEY_BG_OPACITY, SubtitleStyleConfig.DEFAULT_BACKGROUND_OPACITY),
            position = SubtitlePosition.fromName(p.getString(KEY_POSITION, SubtitlePosition.BOTTOM.name)),
            maxLines = p.getInt(KEY_MAX_LINES, SubtitleStyleConfig.DEFAULT_MAX_LINES),
            displayMode = mode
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
            .putString(KEY_DISPLAY_MODE, c.displayMode.name)
            // 구버전 호환용 이중 자막 불리언도 함께 기록한다.
            .putBoolean(KEY_DUAL, c.displayMode == SubtitleDisplayMode.DUAL)
            .apply()
        notifyChanged(c)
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

    /** v0.9.9: 번역 방식 — 저장값이 없으면 하이브리드(기본). */
    fun loadTranslationMode(context: Context): TranslationMode =
        TranslationMode.fromName(
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_TRANSLATION_MODE, TranslationMode.HYBRID.name)
        )

    fun saveTranslationMode(context: Context, mode: TranslationMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TRANSLATION_MODE, mode.name)
            .apply()
    }
}
