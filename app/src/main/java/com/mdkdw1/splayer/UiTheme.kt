package com.mdkdw1.splayer

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** v0.8.4 딥 네이비–인디고 팔레트 (Compose Color). */
object SPalette {
    val BgDeep = Color(UiStyle.BG_DEEP)
    val BgMid = Color(UiStyle.BG_MID)

    val PanelTop = Color(UiStyle.PANEL_TOP)
    val PanelBottom = Color(UiStyle.PANEL_BOTTOM)

    val HeroTop = Color(UiStyle.HERO_TOP)
    val HeroMid = Color(UiStyle.HERO_MID)
    val HeroBottom = Color(UiStyle.HERO_BOTTOM)

    val Indigo = Color(UiStyle.ACCENT_INDIGO)
    val Violet = Color(UiStyle.ACCENT_VIOLET)
    val IndigoLight = Color(UiStyle.ACCENT_INDIGO_LIGHT)
    val Sky = Color(UiStyle.ACCENT_SKY)
    val Amber = Color(UiStyle.ACCENT_AMBER)
    val LiveGreen = Color(UiStyle.LIVE_GREEN)
    val LiveRed = Color(UiStyle.LIVE_RED)

    val TextPrimary = Color(UiStyle.TEXT_PRIMARY)
    val TextSecondary = Color(UiStyle.TEXT_SECONDARY)
    val TextTertiary = Color(UiStyle.TEXT_TERTIARY)
    val TextOnBright = Color(UiStyle.TEXT_ON_BRIGHT)

    val PanelGradient: List<Color> = listOf(PanelTop, PanelBottom)
    val HeroGradient: List<Color> = listOf(HeroTop, HeroMid, HeroBottom)
    val ButtonGradient: List<Color> = listOf(Indigo, Violet)
    val BorderTop = Color(0x66A5B4FC)
    val BorderBottom = Color(0x1AFFFFFF)

    // v0.9.3 글래스 토큰
    val GlassPanelTop = Color(UiStyle.GLASS_PANEL_TOP)
    val GlassPanelBottom = Color(UiStyle.GLASS_PANEL_BOTTOM)
    val Teal = Color(UiStyle.ACCENT_TEAL)
    val Rose = Color(UiStyle.ACCENT_ROSE)
    val Mint = Color(UiStyle.ACCENT_MINT)
    val GlassGradient: List<Color> = listOf(GlassPanelTop, GlassPanelBottom)
    val AccentBorder: List<Color> = UiStyle.accentBorderStops().map { Color(it) }
}

private val SPlayerDarkScheme = darkColorScheme(
    primary = SPalette.IndigoLight,
    onPrimary = SPalette.TextOnBright,
    primaryContainer = SPalette.PanelTop,
    onPrimaryContainer = SPalette.TextPrimary,
    secondary = SPalette.Sky,
    onSecondary = SPalette.TextOnBright,
    secondaryContainer = Color(0xFF15224A),
    onSecondaryContainer = SPalette.TextPrimary,
    tertiary = SPalette.Violet,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFF1A2350),
    onTertiaryContainer = SPalette.TextPrimary,
    background = SPalette.BgDeep,
    onBackground = SPalette.TextPrimary,
    surface = SPalette.PanelBottom,
    onSurface = SPalette.TextPrimary,
    surfaceVariant = Color(0xFF16203C),
    onSurfaceVariant = SPalette.TextTertiary,
    outline = Color(0xFF3B4A78),
    outlineVariant = Color(0xFF26324F),
    error = Color(0xFFF87171),
    onError = Color(0xFF2A0707)
)

@Composable
fun SPlayerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SPlayerDarkScheme,
        typography = Typography(),
        content = content
    )
}

/** 하단으로 갈수록 부드럽게 어두워지는 그라디언트 스크림 브러시. */
@Composable
fun rememberScrimBrush(): Brush {
    val stops = UiStyle.scrimStops().map { (f, argb) -> f to Color(argb) }.toTypedArray()
    return Brush.verticalGradient(*stops)
}

/**
 * 통일된 다크 유리 패널: 세로 그라디언트 + 입체 그림자 + 1dp 얇은 테두리.
 * 호출부는 [modifier] 로 바깥 여백(padding)을 지정한다.
 */
@Composable
fun SPlayerPanel(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(20.dp),
    gradient: List<Color> = SPalette.PanelGradient,
    borderColors: List<Color> = listOf(SPalette.BorderTop, SPalette.BorderBottom),
    elevation: Dp = 10.dp,
    spotColor: Color = SPalette.Violet,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .shadow(
                elevation = elevation,
                shape = shape,
                clip = false,
                ambientColor = Color.Black,
                spotColor = spotColor
            )
            .clip(shape)
            .background(Brush.verticalGradient(gradient))
            .border(1.dp, Brush.verticalGradient(borderColors), shape)
            .padding(contentPadding),
        content = content
    )
}

/** 그라디언트 알약(캡슐) 버튼: 인디고→바이올렛 + 그림자 + 흰 굵은 글씨. */
@Composable
fun GradientPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    gradient: List<Color> = SPalette.ButtonGradient,
    fontSize: Int = 13,
    height: Dp = 46.dp
) {
    val shape = RoundedCornerShape(50)
    val activeGradient = if (enabled) gradient else listOf(Color(0xFF2A3352), Color(0xFF232B45))
    // v0.9.11: 버튼 터치 영역 최소 36dp 보장(시각 높이가 너무 작으면 올림).
    val touchHeight = UiStyle.effectiveTouchDp(height.value, 36).dp
    Box(
        modifier = modifier
            .height(touchHeight)
            .shadow(
                elevation = if (enabled) 8.dp else 0.dp,
                shape = shape,
                clip = false,
                ambientColor = Color.Black,
                spotColor = SPalette.Violet
            )
            .clip(shape)
            .background(Brush.horizontalGradient(activeGradient))
            .border(1.dp, Color(0x40FFFFFF), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (enabled) Color.White else SPalette.TextTertiary,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
    }
}

/** 보조 고스트 알약 버튼: 반투명 다크 + 얇은 테두리. */
@Composable
fun GhostPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = SPalette.TextSecondary,
    fontSize: Int = 11,
    height: Dp = 36.dp
) {
    val shape = RoundedCornerShape(50)
    val touchHeight = UiStyle.effectiveTouchDp(height.value, 36).dp
    Box(
        modifier = modifier
            .height(touchHeight)
            .clip(shape)
            .background(Color(0x26FFFFFF))
            .border(1.dp, Color(0x40A5B4FC), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = tint,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

/** 언어/배속 선택 칩: 선택 시 인디고→바이올렛 그라디언트, 비선택 시 다크 글래스. */
@Composable
fun GlassSelectChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    fontSize: Int = 11,
    height: Dp = 32.dp
) {
    val shape = RoundedCornerShape(50)
    val bgBrush = if (selected) {
        Brush.horizontalGradient(SPalette.ButtonGradient)
    } else {
        Brush.horizontalGradient(listOf(Color(0x2EFFFFFF), Color(0x14FFFFFF)))
    }
    val touchHeight = UiStyle.effectiveTouchDp(height.value, UiStyle.COMPACT_TOUCH_DP).dp
    Box(
        modifier = modifier
            .height(touchHeight)
            .shadow(
                elevation = if (selected) 5.dp else 0.dp,
                shape = shape,
                clip = false,
                ambientColor = Color.Black,
                spotColor = SPalette.Violet
            )
            .clip(shape)
            .background(bgBrush)
            .border(1.dp, if (selected) Color(0x66FFFFFF) else Color(0x40A5B4FC), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = Color(UiStyle.chipTextColor(selected)),
            fontSize = fontSize.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

/** 반투명 다크 캡슐 배지 (LIVE·언어·배속·HUD 공용). 점이 있으면 앞에 붙는다. */
@Composable
fun GlassBadge(
    text: String,
    modifier: Modifier = Modifier,
    tint: Color = SPalette.TextPrimary,
    dotColor: Color? = null,
    dotAlpha: Float = 1f,
    background: Color = Color(0x66000000),
    borderColor: Color = Color(0x40A5B4FC),
    fontSize: Int = 11,
    horizontalPadding: Dp = 10.dp,
    verticalPadding: Dp = 4.dp
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(RoundedCornerShape(50))
                    .background(dotColor.copy(alpha = dotColor.alpha * dotAlpha.coerceIn(0f, 1f)))
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = text,
            color = tint,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

/** 부드럽게 점멸하는 LIVE 점 알파 (0.3 ~ 1.0). */
@Composable
fun rememberLiveDotAlpha(): Float {
    val transition = rememberInfiniteTransition(label = "liveDot")
    val alpha by transition.animateFloat(
        initialValue = UiStyle.LIVE_DOT_ALPHA_MIN,
        targetValue = UiStyle.LIVE_DOT_ALPHA_MAX,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = UiStyle.LIVE_DOT_PERIOD_MS.toInt(), easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "liveDotAlpha"
    )
    return alpha
}

/** 작은 섹션 라벨 (예: "인식 언어", "배속 보정"). */
@Composable
fun PanelSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        color = SPalette.TextSecondary,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp
    )
}

// ============================================================================
// v0.9.3 디자인 고급화 — 다크 글래스 카드 · 미세 그라디언트 보더 · 펄스 배지
// ============================================================================

/**
 * v0.9.3 다크 글래스 카드: 딥 스페이스 그라디언트 + 얕은 그림자 + 미세 그라디언트 보더.
 */
@Composable
fun SPlayerGlassCard(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(18.dp),
    gradient: List<Color> = SPalette.GlassGradient,
    borderColors: List<Color> = SPalette.AccentBorder,
    elevation: Dp = 8.dp,
    spotColor: Color = SPalette.Sky,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .shadow(
                elevation = elevation,
                shape = shape,
                clip = false,
                ambientColor = Color.Black,
                spotColor = spotColor
            )
            .clip(shape)
            .background(Brush.verticalGradient(gradient))
            .border(1.dp, Brush.verticalGradient(borderColors), shape)
            .padding(contentPadding),
        content = content
    )
}

/** v0.9.3 상태별 펄스 점 배지 (듣는 중/인식 중/번역 중/LIVE). */
@Composable
fun PulseStatusBadge(
    text: String,
    tint: Color,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    fontSize: Int = 10
) {
    val transition = rememberInfiniteTransition(label = "pulseBadge")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseBadgeAlpha"
    )
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .clip(shape)
            .background(Color(0x660B1126))
            .border(1.dp, tint.copy(alpha = 0.45f), shape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(RoundedCornerShape(50))
                .background(tint.copy(alpha = if (active) alpha else 0.5f))
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = text,
            color = tint,
            fontSize = fontSize.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

/** v0.9.3 얇은 그라디언트 구분선. */
@Composable
fun GradientDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(
                Brush.horizontalGradient(
                    listOf(Color(0x00A5B4FC), Color(0x66A5B4FC), Color(0x2238BDF8), Color(0x00FFFFFF))
                )
            )
    )
}
