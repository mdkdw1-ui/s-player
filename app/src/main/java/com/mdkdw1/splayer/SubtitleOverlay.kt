package com.mdkdw1.splayer

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 앱 내 플레이어(STT/번역 자막) 오버레이.
 * v0.8.4: 하단 그라디언트 스크림 + 다크 글래스 패널 + 텍스트 그림자로 어떤 영상 배경에서도 가독성 확보.
 * v0.9.3: 자막 스타일(이중 자막 토글·글자 크기·배경 투명도·세로 위치·최대 줄 수) 반영.
 * v0.9.8: 3단계 자막 표시 모드(원문+번역 / 번역만 / 원문만) 반영.
 * v0.9.11: 시네마틱 다크 패널(더 깊은 미드나이트 그라디언트·상단 하이라이트 라인·브라이트 보더·
 *          위치별 스크림 비율)로 밝은 영상에서도 자막 대비를 높인다.
 */
@Composable
fun SubtitleOverlay(
    cue: SubtitleCue,
    modifier: Modifier = Modifier,
    style: SubtitleStyleConfig = SubtitleStyleConfig.DEFAULT
) {
    if (cue.original.isBlank() && cue.translated.isBlank()) return

    val st = style.normalized()
    val mode = st.displayMode
    // v0.9.8: 표시 모드에 따라 주 줄 텍스트를 고른다.
    //  - 원문+번역 / 번역만 → 번역(아직 비면 원문 폴백)
    //  - 원문만 → 원문(비면 번역 폴백)
    val mainText = mode.primaryText(cue.original, cue.translated)
    // v0.9.8: 이중 자막 모드이고 원문/번역이 모두 있을 때만 원문 줄을 위에 함께 표시한다.
    val showOriginal = mode.shouldShowOriginalSubline(cue.original, cue.translated)
    val showTranslatedOnly = mode != SubtitleDisplayMode.ORIGINAL_ONLY &&
        cue.translated.isNotBlank() && cue.original.isBlank()

    // partial 이면 배경/글자 살짝 낮춤, final 이면 진하게. v0.9.3 배경 알파는 스타일 설정값 사용.
    // v0.9.11: 시네마틱 딥 미드나이트 그라디언트 토큰 사용.
    val bgAlpha = st.backgroundAlpha()
    val panelAlpha = UiStyle.subtitlePanelAlpha(bgAlpha, cue.isFinal)
    val panelTopTarget = UiStyle.alpha(UiStyle.SUBTITLE_PANEL_TOP, panelAlpha)
    val panelBottomTarget = UiStyle.alpha(UiStyle.SUBTITLE_PANEL_BOTTOM, panelAlpha)
    val panelTop by animateColorAsState(targetValue = Color(panelTopTarget), label = "panelTop")
    val panelBottom by animateColorAsState(targetValue = Color(panelBottomTarget), label = "panelBottom")
    val mainColor by animateColorAsState(
        targetValue = if (cue.isFinal) Color.White else Color(0xFFE2E8F0),
        label = "main"
    )

    val scrim = rememberScrimBrush()
    val panelShape = RoundedCornerShape(18.dp)
    val borderShape = Brush.verticalGradient(UiStyle.subtitlePanelBorderStops().map { Color(it) })
    // v0.9.11: 패널 상단 하단을 가르는 얇은 하이라이트 라인(유리 질감).
    val accentLine = Brush.horizontalGradient(
        listOf(Color(0x00A5B4FC), Color(0x99FFFFFF), Color(0x6638BDF8), Color(0x00FFFFFF))
    )

    val boxAlignment = when (st.position) {
        SubtitlePosition.TOP -> Alignment.TopCenter
        SubtitlePosition.MIDDLE -> Alignment.Center
        SubtitlePosition.BOTTOM -> Alignment.BottomCenter
    }
    val columnPadding = when (st.position) {
        SubtitlePosition.TOP -> Modifier.padding(horizontal = 12.dp, vertical = 24.dp)
        SubtitlePosition.MIDDLE -> Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
        SubtitlePosition.BOTTOM -> Modifier.padding(horizontal = 12.dp, vertical = 20.dp)
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = boxAlignment
    ) {
        // 위치에 맞는 그라디언트 스크림 — v0.9.11: UiStyle 위치별 비율 사용(하단 52%).
        val scrimFraction = UiStyle.subtitleScrimHeightFraction(st.position)
        when (st.position) {
            SubtitlePosition.BOTTOM -> Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(scrimFraction)
                    .background(scrim)
            )
            SubtitlePosition.TOP -> Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(scrimFraction)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xCC000000), Color(0x66000000), Color(0x00000000))
                        )
                    )
            )
            SubtitlePosition.MIDDLE -> Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .fillMaxHeight(scrimFraction)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0x00000000),
                                Color(0x55000000),
                                Color(0x00000000)
                            )
                        )
                    )
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(boxAlignment)
                .fillMaxWidth()
                .then(columnPadding)
                .shadow(
                    elevation = 12.dp,
                    shape = panelShape,
                    clip = false,
                    ambientColor = Color.Black,
                    spotColor = Color.Black
                )
                .clip(panelShape)
                .background(Brush.verticalGradient(listOf(panelTop, panelBottom)))
                .border(1.dp, borderShape, panelShape)
        ) {
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(accentLine))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)
            ) {
                if (showOriginal) {
                    Text(
                        text = cue.original,
                        color = Color(UiStyle.floatingOriginalColor()),
                        fontSize = st.originalFontSp(13).sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = st.maxLines,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            shadow = Shadow(
                                color = Color.Black,
                                offset = Offset(0f, 1f),
                                blurRadius = 5f
                            )
                        )
                    )
                    Spacer(Modifier.height(2.dp))
                }

                Text(
                    text = mainText,
                    color = mainColor,
                    fontSize = (if (showTranslatedOnly) st.translatedFontSp(17) else st.translatedFontSp(19)).sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    lineHeight = (st.translatedFontSp(19) * 1.36f).sp,
                    maxLines = st.maxLines,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        shadow = Shadow(
                            color = Color.Black,
                            offset = Offset(0f, 2f),
                            blurRadius = 8f
                        )
                    )
                )
            }
        }
    }
}
