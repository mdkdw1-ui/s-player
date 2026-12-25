package com.mdkdw1.splayer

import java.util.Locale
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * v0.8.4 디자인 시스템의 순수 Kotlin 스타일/접근성 계산기.
 *
 * Android/Compose 의존성이 없으므로 JVM 단위 테스트에서 대비(WCAG), 그라디언트 스톱,
 * LIVE 점멸, 배지 문구, 스크림 알파 등을 그대로 검증한다.
 * 색상은 모두 0xAARRGGBB Int 값이다.
 */
object UiStyle {

    // ===== 팔레트 (딥 네이비 – 인디고) =====
    const val BG_DEEP = 0xFF070B18.toInt()
    const val BG_MID = 0xFF0B1226.toInt()

    const val PANEL_TOP = 0xFF18234C.toInt()
    const val PANEL_BOTTOM = 0xFF0B1126.toInt()

    const val HERO_TOP = 0xFF101A44.toInt()
    const val HERO_MID = 0xFF1C2A6E.toInt()
    const val HERO_BOTTOM = 0xFF2E2A7A.toInt()

    /** 플로팅 자막창 딥 다크 글래스 세로 그라디언트 (RGB 기준). */
    const val GLASS_TOP_RGB = 0x141F3D
    const val GLASS_BOTTOM_RGB = 0x080D1C

    const val ACCENT_INDIGO = 0xFF4F46E5.toInt()       // 흰 글씨 대비 AA 충족
    const val ACCENT_VIOLET = 0xFF7C3AED.toInt()       // 흰 글씨 대비 AA 충족
    const val ACCENT_INDIGO_LIGHT = 0xFFA5B4FC.toInt()
    const val ACCENT_SKY = 0xFF38BDF8.toInt()
    const val ACCENT_AMBER = 0xFFFBBF24.toInt()
    const val LIVE_GREEN = 0xFF34D399.toInt()
    const val LIVE_RED = 0xFFFB7185.toInt()

    const val TEXT_PRIMARY = 0xFFF8FAFC.toInt()
    const val TEXT_SECONDARY = 0xFFC7D2FE.toInt()
    const val TEXT_TERTIARY = 0xFFA8B6D4.toInt()
    const val TEXT_ON_BRIGHT = 0xFF070B18.toInt()

    /** LIVE 점 점멸 파라미터. */
    const val LIVE_DOT_ALPHA_MIN = 0.30f
    const val LIVE_DOT_ALPHA_MAX = 1.00f
    const val LIVE_DOT_PERIOD_MS = 900L

    // ===== 알파/채널 유틸 =====
    fun alpha(argb: Int, alpha: Int): Int =
        (argb and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)

    fun red(argb: Int): Int = (argb ushr 16) and 0xFF
    fun green(argb: Int): Int = (argb ushr 8) and 0xFF
    fun blue(argb: Int): Int = argb and 0xFF
    fun alphaOf(argb: Int): Int = (argb ushr 24) and 0xFF

    // ===== WCAG 2.1 대비 =====
    private fun linearize(channel: Int): Double {
        val s = channel.coerceIn(0, 255) / 255.0
        return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }

    fun relativeLuminance(argb: Int): Double =
        0.2126 * linearize(red(argb)) +
            0.7152 * linearize(green(argb)) +
            0.0722 * linearize(blue(argb))

    /** 두 불투명 색상의 WCAG 대비비 (1.0 ~ 21.0). */
    fun contrastRatio(fg: Int, bg: Int): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val hi = if (l1 >= l2) l1 else l2
        val lo = if (l1 >= l2) l2 else l1
        return (hi + 0.05) / (lo + 0.05)
    }

    /** WCAG AA: 일반 텍스트 4.5 이상, 큰 텍스트 3.0 이상. */
    fun meetsWcagAA(fg: Int, bg: Int, largeText: Boolean = false): Boolean =
        contrastRatio(fg, bg) >= if (largeText) 3.0 else 4.5

    /** WCAG AAA: 일반 텍스트 7.0 이상, 큰 텍스트 4.5 이상. */
    fun meetsWcagAAA(fg: Int, bg: Int, largeText: Boolean = false): Boolean =
        contrastRatio(fg, bg) >= if (largeText) 4.5 else 7.0

    // ===== 그라디언트 팔레트 =====
    fun heroGradient(): List<Int> = listOf(HERO_TOP, HERO_MID, HERO_BOTTOM)

    fun panelGradient(): List<Int> = listOf(PANEL_TOP, PANEL_BOTTOM)

    fun buttonGradient(): List<Int> = listOf(ACCENT_INDIGO, ACCENT_VIOLET)

    /** 플로팅 자막창 딥 다크 글래스 세로 그라디언트 (위→아래). alpha 0~255. */
    fun glassGradient(alpha: Int): List<Int> =
        listOf(alpha(GLASS_TOP_RGB, alpha), alpha(GLASS_BOTTOM_RGB, alpha))

    // ===== 하단 그라디언트 스크림 =====
    /** 위치(0=상단, 1=하단) → 스크림 알파(0~230). 아래로 갈수록 단조 증가. */
    private val SCRIM_STOPS: List<Pair<Float, Int>> = listOf(
        0.00f to 0x00,
        0.45f to 0x4D,
        0.75f to 0x99,
        1.00f to 0xE6
    )

    fun scrimAlphaAt(fraction: Float): Int {
        val f = if (fraction.isNaN()) 0f else fraction.coerceIn(0f, 1f)
        for (i in 0 until SCRIM_STOPS.size - 1) {
            val (f0, a0) = SCRIM_STOPS[i]
            val (f1, a1) = SCRIM_STOPS[i + 1]
            if (f <= f1) {
                val t = if (f1 <= f0) 0f else (f - f0) / (f1 - f0)
                return (a0 + (a1 - a0) * t).roundToInt().coerceIn(0, 255)
            }
        }
        return SCRIM_STOPS.last().second
    }

    fun scrimColorAt(fraction: Float): Int = alpha(0xFF000000.toInt(), scrimAlphaAt(fraction))

    /** Compose Brush.verticalGradient(vararg colorStops) 에 그대로 넘길 스톱. */
    fun scrimStops(): List<Pair<Float, Int>> =
        SCRIM_STOPS.map { (f, a) -> f to alpha(0xFF000000.toInt(), a) }

    // ===== LIVE 점멸 =====
    /** elapsedMs 경과 시점의 LIVE 점 알파 (min~max 삼각파, 주기 왕복). */
    fun liveDotAlpha(
        elapsedMs: Long,
        periodMs: Long = LIVE_DOT_PERIOD_MS,
        min: Float = LIVE_DOT_ALPHA_MIN,
        max: Float = LIVE_DOT_ALPHA_MAX
    ): Float {
        if (periodMs <= 0L || max < min) return max
        val phase = (((elapsedMs % periodMs) + periodMs) % periodMs).toFloat() / periodMs.toFloat()
        val tri = if (phase <= 0.5f) phase * 2f else (1f - phase) * 2f
        return min + (max - min) * tri
    }

    // ===== 배지/버튼 문구 =====
    /** 소수점 표기를 로케일과 무관하게 고정 ("4.0x"). */
    fun formatSpeed(speed: Float): String {
        val v = if (speed.isNaN()) 1f else speed.coerceIn(0.25f, 4.0f)
        return String.format(Locale.US, "%.2f", v).let { s ->
            // 2.00x → 2.0x, 2.50x → 2.5x, 1.25x → 1.25x
            val trimmed = if (s.endsWith("0")) s.dropLast(1) else s
            "${trimmed}x"
        }
    }

    /** 히어로 패널 LIVE 배지 옆 캡슐 문구: "자동 감지 · 4.0x 보정". */
    fun liveCapsuleText(langLabel: String, speed: Float): String {
        val lang = langLabel.trim().ifBlank { "자동 감지" }
        return "$lang · ${SpeedCorrection.buttonLabel(speed)}"
    }

    /** 스트림 감지/플로팅 자막 헤더용 속도 배지 (1.0x 초과 보정 중일 때만 활성). */
    fun correctionCapsuleText(speed: Float): String = SpeedCorrection.buttonLabel(speed)

    /** 앱 내 플레이어 HUD 배속 배지 (1.0x 근처면 null → 숨김). */
    fun speedHudText(speed: Float): String? {
        if (speed.isNaN() || speed <= 1.02f) return null
        return "▶ ${formatSpeed(speed)} 배속"
    }

    /** 앱 내 플레이어 HUD 무음 자막 배지 문구. */
    fun mutedHudText(muted: Boolean): String? = if (muted) "🔇 무음 자막 모드" else null

    /** 플로팅 창 슬림(컨트롤 접기) 토글 문구. */
    fun slimToggleLabel(collapsed: Boolean): String = if (collapsed) "▴ 컨트롤" else "▾ 접기"

    /** 칩 선택/비선택 텍스트 색. */
    fun chipTextColor(selected: Boolean): Int = if (selected) 0xFFFFFFFF.toInt() else TEXT_SECONDARY

    /** 플로팅 창 자막 번역문/원문 색 (밝은 영상 위에서도 고대비). */
    fun floatingTranslatedColor(isFinal: Boolean): Int =
        if (isFinal) 0xFFFFFFFF.toInt() else 0xFFE2E8F0.toInt()

    fun floatingOriginalColor(): Int = 0xFFC4D6F5.toInt()

    fun floatingPreviewColor(): Int = 0xFFA8B6D4.toInt()

    /** LiveBridge 스타일 이전 문맥 줄(↳ 직전 확정 번역문) 색: 한 톤 더 흐릿한 인디고 그레이. */
    fun floatingContextColor(): Int = 0xFFB8C7EA.toInt()

    // ===== v0.9.3: 딥 스페이스 글래스 디자인 토큰 =====
    /** 유리 패널 상/하단 (딥 네이비 → 미드나이트). */
    const val GLASS_PANEL_TOP = 0xFF142048.toInt()
    const val GLASS_PANEL_BOTTOM = 0xFF0A1024.toInt()
    const val GLASS_BORDER_BRIGHT = 0xFFA5B4FC.toInt()
    const val GLASS_BORDER_SOFT = 0xFF38BDF8.toInt()
    const val ACCENT_TEAL = 0xFF2DD4BF.toInt()
    const val ACCENT_ROSE = 0xFFFDA4AF.toInt()
    const val ACCENT_MINT = 0xFF6EE7B7.toInt()

    /** 미세 그라디언트 보더 스톱 (위 밝음 → 아래 투명). */
    fun glassPanelGradient(): List<Int> = listOf(GLASS_PANEL_TOP, GLASS_PANEL_BOTTOM)
    fun accentBorderStops(): List<Int> = listOf(
        alpha(GLASS_BORDER_BRIGHT, 0x66),
        alpha(GLASS_BORDER_SOFT, 0x2E),
        alpha(0xFFFFFFFF.toInt(), 0x14)
    )

    /** 실시간 자막 단계별 강조색 (어두운 패널 위 고대비). */
    fun stageAccentColor(stage: String): Int = when (stage) {
        "listening" -> LIVE_GREEN
        "transcribing" -> ACCENT_SKY
        "translating" -> ACCENT_AMBER
        "error" -> LIVE_RED
        else -> TEXT_TERTIARY
    }

    /** 상태별 펄스 알파 (0.35~1.0, 기본 주기 1400ms). */
    fun pulseAlpha(elapsedMs: Long, periodMs: Long = 1400L): Float =
        liveDotAlpha(elapsedMs, periodMs, 0.35f, 1.0f)

    /** v0.9.3 상단 헤더용 상태 요약 문구. */
    fun featureOptionsBadge(pipEnabled: Boolean, bgAudioEnabled: Boolean): String =
        PlaybackFeaturePolicy.optionsSummary(pipEnabled, bgAudioEnabled)

    /** 이어보기 배지 문구. */
    fun resumeBadgeText(positionMs: Long): String = "⏪ 이어보기 ${ResumePolicy.formatClock(positionMs)}"

    /** 대본(자막) 개수 배지 문구. */
    fun transcriptBadgeText(count: Int): String = "📄 대본 ${count.coerceAtLeast(0)}줄"

    /** 자막 스타일 요약 배지. */
    fun subtitleStyleSummary(style: SubtitleStyleConfig): String {
        val s = style.normalized()
        return "Aa ${s.fontScaleLabel()} · 배경 ${s.backgroundLabel()} · ${s.positionLabel()} · ${s.maxLinesLabel()} · ${s.dualLabel()}"
    }

    // ===== v0.9.11: 시네마틱 다크 자막·크롬·오류 카드 토큰 =====

    /** 자막 글래스 패널 상/하단 — 딥 미드나이트 → 거의 검은 네이비(영상 위 글자 대비 강화). */
    const val SUBTITLE_PANEL_TOP = 0xFF0C1830.toInt()
    const val SUBTITLE_PANEL_BOTTOM = 0xFF03060E.toInt()

    /** 상단 크롬(로컬 앱바·웹 헤더) 그라디언트 — 불투명도 0xF2(약 95%). */
    const val CHROME_TOP = 0xF20D1730.toInt()
    const val CHROME_BOTTOM = 0xF2060A16.toInt()

    /** 재생 오류 카드 표면·강조색. */
    const val ERROR_SURFACE_TOP = 0xFF2A1520.toInt()
    const val ERROR_SURFACE_BOTTOM = 0xFF120A12.toInt()
    const val ERROR_ACCENT = 0xFFFB7185.toInt()
    const val ERROR_TEXT = 0xFFFECACA.toInt()

    /** v0.9.11: 터치 영역 목표 — 슬림 상단 바에서도 지키는 최소 dp. */
    const val COMPACT_TOUCH_DP = 34

    /** v0.9.11: 일반 설정 컨트롤의 권장 최소 터치 영역 dp. */
    const val COMFORT_TOUCH_DP = 44

    /**
     * v0.9.11: 요청한 시각 크기를 유지하가 너무 작으면 최소 터치 영역까지 올린다.
     * NaN·0 이하는 minDp 로 계산해 레이아웃이 무너지지 않는다.
     */
    fun effectiveTouchDp(requestedDp: Float, minDp: Int = COMPACT_TOUCH_DP): Float {
        val min = minDp.coerceAtLeast(0).toFloat()
        return if (requestedDp.isNaN() || requestedDp < min) min else requestedDp
    }

    /** v0.9.11: 자막 패널 시네마틱 세로 그라디언트(alpha 0~255). */
    fun cinemaSubtitleGradient(alpha: Int): List<Int> =
        listOf(alpha(SUBTITLE_PANEL_TOP, alpha), alpha(SUBTITLE_PANEL_BOTTOM, alpha))

    /** v0.9.11: 자막 패널 테두리 스톱(위 밝은 흰색 → 아래 옅은 스카이). */
    fun subtitlePanelBorderStops(): List<Int> = listOf(
        alpha(0xFFFFFFFF.toInt(), 0x66),
        alpha(ACCENT_INDIGO_LIGHT, 0x33),
        alpha(ACCENT_SKY, 0x1A)
    )

    /** v0.9.11: 상단 크롬 그라디언트. */
    fun chromeGradient(): List<Int> = listOf(CHROME_TOP, CHROME_BOTTOM)

    /** v0.9.11: 재생 오류 카드 그라디언트. */
    fun errorCardGradient(): List<Int> = listOf(ERROR_SURFACE_TOP, ERROR_SURFACE_BOTTOM)

    /**
     * v0.9.11: 자막 위치별 그라디언트 스크림 높이 비율(화면 대비).
     * 하단 자막은 가장 넓게(0.52) 깔아 밝은 영상에서도 글자 뒤가 어둡도록 한다.
     */
    fun subtitleScrimHeightFraction(position: SubtitlePosition): Float = when (position) {
        SubtitlePosition.TOP -> 0.34f
        SubtitlePosition.MIDDLE -> 0.42f
        SubtitlePosition.BOTTOM -> 0.52f
    }

    /** v0.9.11: 자막 글래스 패널 알파(0~255) — final 이면 진하게, partial 이면 78% 수준. */
    fun subtitlePanelAlpha(backgroundAlpha: Int, isFinal: Boolean): Int {
        val base = backgroundAlpha.coerceIn(0, 255)
        return if (isFinal) base else (base * 0.78f).roundToInt().coerceIn(0, 255)
    }
}
