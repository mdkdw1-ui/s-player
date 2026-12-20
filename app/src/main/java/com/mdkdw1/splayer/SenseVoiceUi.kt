package com.mdkdw1.splayer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * v0.9.5: SenseVoice 오프라인 STT + Silero VAD 모델/엔진 모드 UI.
 *
 * - 엔진 모드 선택: `Groq 우선 (SenseVoice 자동 폴백)` / `SenseVoice 오프라인`
 * - 모델 미설치 시 `[⬇ 오프라인 STT 모델 다운로드]` 버튼(진행률·바이트·이어받기 표시)
 * - 다운로드 중 취소(부분 파일 유지 → 다음에 이어받기), 설치 후 무결성 검증 · 삭제
 */
@Composable
fun SenseVoiceCard(
    status: SenseVoiceStatus,
    onSelectAuto: () -> Unit,
    onSelectOffline: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    onOpenDialog: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    SPlayerPanel(
        modifier = modifier,
        gradient = listOf(Color(0xFF13223E), Color(0xFF0B1324)),
        borderColors = listOf(Color(0x665EEAD4), Color(0x225EEAD4)),
        elevation = 8.dp,
        spotColor = Color(0xFF34D399)
    ) {
        SenseVoicePanelContent(
            status = status,
            onSelectAuto = onSelectAuto,
            onSelectOffline = onSelectOffline,
            onDownload = onDownload,
            onCancel = onCancel,
            onVerify = onVerify,
            onDelete = onDelete,
            compact = true,
            onOpenDialog = onOpenDialog
        )
    }
}

@Composable
fun SenseVoicePanelContent(
    status: SenseVoiceStatus,
    onSelectAuto: () -> Unit,
    onSelectOffline: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onVerify: () -> Unit,
    onDelete: () -> Unit,
    compact: Boolean = false,
    onOpenDialog: (() -> Unit)? = null
) {
    val busy = status.downloading || status.verifying
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "🎧 오프라인 STT (SenseVoice + VAD)",
            style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
            fontSize = if (compact) 13.sp else 14.sp,
            fontWeight = FontWeight.ExtraBold,
            color = SPalette.TextPrimary,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(6.dp))
        val badgeText = when {
            status.verifying -> "검증 중"
            status.downloading -> "다운로드 ${(status.progress * 100).toInt()}%"
            status.installed -> "설치됨 ✓"
            status.mode == SttEngineMode.OFFLINE -> "모델 필요"
            else -> "미설치"
        }
        val badgeColor = when {
            status.installed -> SPalette.LiveGreen
            status.downloading || status.verifying -> SPalette.Amber
            else -> SPalette.TextTertiary
        }
        GlassBadge(
            text = badgeText,
            tint = badgeColor,
            background = Color(0x33000000),
            borderColor = if (status.installed) Color(0x665EEAD4) else Color(0x33A5B4FC),
            fontSize = 10
        )
    }
    Spacer(Modifier.height(4.dp))
    Text(
        "평소에는 무료 Groq(whisper-large-v3-turbo)을 쓰고, 한도 초과(429)·네트워크 오류 시 " +
            "SenseVoice 오프라인으로 자동 전환합니다. 모델은 APK에 포함되지 않고 앱에서 내려받습니다 (약 ${SenseVoiceModelSpec.APPROX_DOWNLOAD_MB}MB).",
        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
        color = SPalette.TextSecondary,
        fontSize = 11.sp
    )

    Spacer(Modifier.height(8.dp))
    PanelSectionLabel("STT 엔진 선택")
    Spacer(Modifier.height(4.dp))
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassSelectChip(
            selected = status.mode == SttEngineMode.AUTO,
            onClick = onSelectAuto,
            label = "☁ Groq 우선 (자동 폴백)",
            fontSize = 11
        )
        GlassSelectChip(
            selected = status.mode == SttEngineMode.OFFLINE,
            onClick = onSelectOffline,
            label = "📴 SenseVoice (오프라인)",
            fontSize = 11
        )
    }

    Spacer(Modifier.height(8.dp))
    Text(
        "SenseVoice int8 + Silero VAD · 다운로드 ${SenseVoiceModelSpec.APPROX_DOWNLOAD_MB}MB · 설치 후 약 ${SenseVoiceModelSpec.APPROX_EXTRACTED_MB}MB" +
            if (status.installed) " · 현재 ${SenseVoiceModelSpec.formatMb(status.installedBytes)}" else "",
        style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
        color = SPalette.TextTertiary,
        fontSize = 10.sp
    )

    if (!status.error.isNullOrBlank()) {
        Spacer(Modifier.height(4.dp))
        Text(
            "⚠ ${status.error}",
            color = Color(0xFFFCA5A5),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
    if (!status.verifyMessage.isNullOrBlank()) {
        Spacer(Modifier.height(4.dp))
        val ok = status.verifyMessage.contains("통과")
        Text(
            status.verifyMessage!!,
            color = if (ok) SPalette.LiveGreen else Color(0xFFFCA5A5),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }

    Spacer(Modifier.height(8.dp))
    if (busy) {
        LinearProgressIndicator(
            progress = { status.progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            color = Color(0xFF34D399),
            trackColor = Color(0x3334D399)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "${(status.progress * 100).toInt()}% · ${status.stage.ifBlank { if (status.verifying) "무결성 검증 중..." else "다운로드 중..." }}",
            color = SPalette.TextSecondary,
            fontSize = 11.sp
        )
        if (status.downloading) {
            Spacer(Modifier.height(2.dp))
            Text(
                "${SenseVoiceModelSpec.formatMb(status.downloadedBytes)} / ${SenseVoiceModelSpec.formatMb(status.totalBytes)}" +
                    if (status.partialBytes > 0L && status.downloadedBytes == 0L) " · 이어받기" else "",
                color = SPalette.TextTertiary,
                fontSize = 10.sp
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GhostPillButton(
                    text = "다운로드 취소 (이어받기 가능)",
                    onClick = onCancel,
                    tint = Color(0xFFFCA5A5),
                    height = 34.dp,
                    fontSize = 11
                )
            }
        }
    } else if (status.installed) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GradientPillButton(
                text = "🛡 무결성 검증",
                onClick = onVerify,
                height = 36.dp,
                fontSize = 11,
                gradient = listOf(Color(0xFF0EA5E9), Color(0xFF2563EB))
            )
            GhostPillButton(
                text = "🗑 삭제",
                onClick = onDelete,
                tint = Color(0xFFFCA5A5),
                height = 34.dp,
                fontSize = 11
            )
            if (status.mode == SttEngineMode.OFFLINE) {
                GlassBadge(
                    text = "오프라인 우선 사용 중",
                    tint = Color(0xFFA7F3D0),
                    background = Color(0x3322C55E),
                    borderColor = Color(0x5534D399),
                    fontSize = 10
                )
            }
            if (compact && onOpenDialog != null) {
                GhostPillButton(text = "자세히", onClick = onOpenDialog, height = 34.dp, fontSize = 11)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "설치 완료 · Groq 429(한도 초과)/네트워크 오류 시 자동으로 SenseVoice 로 전환됩니다.",
            color = SPalette.TextSecondary,
            fontSize = 10.sp
        )
    } else {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GradientPillButton(
                text = "⬇ 오프라인 STT 모델 다운로드",
                onClick = onDownload,
                height = 40.dp,
                fontSize = 12,
                gradient = listOf(Color(0xFF059669), Color(0xFF0EA5E9))
            )
            if (status.partialBytes > 0L) {
                GlassBadge(
                    text = "이어받기 ${SenseVoiceModelSpec.formatMb(status.partialBytes)} / ${SenseVoiceModelSpec.formatMb(SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES)}",
                    tint = SPalette.TextPrimary,
                    background = Color(0x3322C55E),
                    borderColor = Color(0x5534D399),
                    fontSize = 10
                )
            }
        }
        if (!compact && status.mode == SttEngineMode.OFFLINE) {
            Spacer(Modifier.height(4.dp))
            Text(
                "오프라인 모드를 선택했지만 모델이 아직 없습니다. 모델을 받기 전까지는 Groq 로 동작합니다.",
                color = SPalette.Amber,
                fontSize = 10.sp
            )
        }
    }
}
