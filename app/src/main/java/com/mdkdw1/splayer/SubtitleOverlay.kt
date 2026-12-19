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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 앱 내 플레이어(STT/번역 자막) 오버레이.
 * v0.8.4: 하단 그라디언트 스크림 + 다크 글래스 패널 + 텍스트 그림자로 어떤 영상 배경에서도 가독성 확보.
 */
@Composable
fun SubtitleOverlay(
    cue: SubtitleCue,
    modifier: Modifier = Modifier
) {
    if (cue.original.isBlank() && cue.translated.isBlank()) return

    val mainText = cue.translated.ifBlank { cue.original }
    val showOriginal = cue.translated.isNotBlank() && cue.original.isNotBlank()
    val showTranslatedOnly = cue.translated.isNotBlank() && cue.original.isBlank()

    // partial 이면 배경/글자 살짝 낮춤, final 이면 진하게
    val panelTop by animateColorAsState(
        targetValue = if (cue.isFinal) Color(0xCC0B1126) else Color(0x9908111F),
        label = "panelTop"
    )
    val panelBottom by animateColorAsState(
        targetValue = if (cue.isFinal) Color(0xE6000000) else Color(0x99000000),
        label = "panelBottom"
    )
    val mainColor by animateColorAsState(
        targetValue = if (cue.isFinal) Color.White else Color(0xFFE2E8F0),
        label = "main"
    )

    val scrim = rememberScrimBrush()
    val panelShape = RoundedCornerShape(16.dp)
    val borderShape = Brush.verticalGradient(listOf(Color(0x4DFFFFFF), Color(0x14A5B4FC)))

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter
    ) {
        // 아래로 갈수록 부드럽게 어두워지는 그라디언트 스크림 (하단 45%)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.45f)
                .background(scrim)
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 20.dp)
                .shadow(
                    elevation = 10.dp,
                    shape = panelShape,
                    clip = false,
                    ambientColor = Color.Black,
                    spotColor = Color.Black
                )
                .clip(panelShape)
                .background(Brush.verticalGradient(listOf(panelTop, panelBottom)))
                .border(1.dp, borderShape, panelShape)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            if (showOriginal) {
                Text(
                    text = cue.original,
                    color = Color(UiStyle.floatingOriginalColor()),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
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
                fontSize = if (showTranslatedOnly) 17.sp else 19.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                lineHeight = 26.sp,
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
