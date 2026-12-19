package com.mdkdw1.splayer

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ExoPlayerBox(
    url: String,
    speed: Float,
    subtitleFile: File? = null,
    subtitleSizeFraction: Float = 0.06f,
    subtitleEnabled: Boolean = true,
    subtitleOffsetSec: Float = 0f,
    onPlaybackPosition: ((Long) -> Unit)? = null,
    useExternalSubtitle: Boolean = false,
    /** true 면 스피커 출력만 0(무음)으로 두고 자막만 표시한다. */
    muted: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var isFullscreen by remember { mutableStateOf(false) }

    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            playWhenReady = true
            volume = if (muted) 0f else 1f
        }
    }

    // 무음 자막 모드: 스피커(플레이어) 볼륨만 0으로 만든다. 기기 미디어 볼륨과 무관하게 자막은 스트림 STT 로 생성된다.
    LaunchedEffect(muted) {
        player.volume = if (muted) 0f else 1f
    }

    // onPlaybackPosition 람다가 매 리컴포지션마다 새로 만들어져도 폴링 루프가 재시작되지 않게 한다.
    val positionCallback by rememberUpdatedState(onPlaybackPosition)

    // 오프셋이 적용된 임시 SRT 파일
    var adjustedSrtFile by remember { mutableStateOf<File?>(null) }

    // 오프셋 변경 시 SRT 재생성 (파일 IO 는 IO 디스패처에서)
    LaunchedEffect(subtitleFile, subtitleOffsetSec) {
        val file = subtitleFile
        if (file == null || !file.exists()) {
            adjustedSrtFile = null
            return@LaunchedEffect
        }
        adjustedSrtFile = if (kotlin.math.abs(subtitleOffsetSec) < 0.05f) {
            file
        } else {
            withContext(Dispatchers.IO) {
                try {
                    val adjusted = File(file.parentFile, "adjusted_${file.name}")
                    val offsetMs = (subtitleOffsetSec * 1000).toLong()
                    adjusted.writeText(SrtUtils.shiftSrtText(file.readText(), offsetMs))
                    adjusted
                } catch (e: Exception) {
                    LogBus.log("ExoPlayer", "SRT 오프셋 적용 실패: ${e.message}")
                    file
                }
            }
        }
    }

    // 미디어 로드
    val loadedUrl = remember { mutableStateOf<String?>(null) }
    LaunchedEffect(url, adjustedSrtFile, subtitleEnabled, useExternalSubtitle) {
        val builder = MediaItem.Builder().setUri(url)
        val srt = adjustedSrtFile
        if (!useExternalSubtitle && subtitleEnabled && srt != null && srt.exists()) {
            val subtitle = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(srt))
                .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                .setLanguage("ko")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            builder.setSubtitleConfigurations(listOf(subtitle))
        }
        // 같은 영상에서 자막/오프셋만 바뀔 때는 재생 위치를 유지한다.
        val sameUrl = loadedUrl.value == url
        val keepPosition = if (sameUrl) player.currentPosition else 0L
        player.setMediaItem(builder.build())
        player.prepare()
        if (sameUrl && keepPosition > 0) player.seekTo(keepPosition)
        player.play()
        loadedUrl.value = url
    }

    LaunchedEffect(speed) {
        // 4.0x 까지 피치 유지(pitch=1.0) 배속을 그대로 ExoPlayer 에 전달한다.
        player.playbackParameters = PlaybackParameters(speed.coerceIn(0.25f, 4.0f), 1.0f)
    }

    // 재생 위치 콜백 (100ms 폴링)
    LaunchedEffect(player) {
        while (true) {
            try {
                positionCallback?.invoke(player.currentPosition)
            } catch (_: Exception) {}
            kotlinx.coroutines.delay(100)
        }
    }

    // 전체화면 처리
    DisposableEffect(isFullscreen) {
        val activity = context as? Activity
        if (activity != null) {
            if (isFullscreen) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                @Suppress("DEPRECATION")
                activity.window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                @Suppress("DEPRECATION")
                activity.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        onDispose {
            val act = context as? Activity
            act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            @Suppress("DEPRECATION")
            act?.window?.decorView?.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
            act?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                player.pause()
                player.release()
            } catch (_: Exception) {}
        }
    }

    val speedHud = UiStyle.speedHudText(speed)
    val mutedHud = UiStyle.mutedHudText(muted)

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = true
                    setShowNextButton(false)
                    setShowPreviousButton(false)

                    // 자막 텍스트: 고대비 흰색 + 드롭 섀도, 배경은 딥 다크 글래스.
                    subtitleView?.setStyle(
                        CaptionStyleCompat(
                            AndroidColor.WHITE,
                            AndroidColor.argb(178, 8, 13, 28),
                            AndroidColor.TRANSPARENT,
                            CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                            AndroidColor.WHITE,
                            null
                        )
                    )
                    subtitleView?.setFractionalTextSize(subtitleSizeFraction)

                    // 하단 자막 영역 그라디언트 스크림: 영상 표면 위, SubtitleView 아래에 삽입한다.
                    attachSubtitleScrim(subtitleView)

                    val fullscreenBtn = android.widget.ImageButton(ctx).apply {
                        setImageResource(android.R.drawable.ic_menu_crop)
                        background = null
                        contentDescription = "전체화면"
                        setOnClickListener {
                            isFullscreen = !isFullscreen
                        }
                    }
                    this.addView(fullscreenBtn, FrameLayout.LayoutParams(
                        120, 120,
                        Gravity.TOP or Gravity.END
                    ).apply {
                        topMargin = 20
                        rightMargin = 20
                    })
                }
            },
            update = { view ->
                view.subtitleView?.setFractionalTextSize(subtitleSizeFraction)
            }
        )

        // 반투명 다크 캡슐 HUD 배지 (무음 자막 모드 / 현재 배속)
        if (mutedHud != null || speedHud != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 10.dp, top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (mutedHud != null) {
                    GlassBadge(
                        text = mutedHud,
                        tint = Color(0xFFFECACA),
                        dotColor = SPalette.LiveRed,
                        background = Color(0x990B1126),
                        fontSize = 11
                    )
                }
                if (speedHud != null) {
                    GlassBadge(
                        text = speedHud,
                        tint = SPalette.TextPrimary,
                        dotColor = SPalette.Sky,
                        background = Color(0x990B1126),
                        fontSize = 11
                    )
                }
            }
        }
    }
}

/**
 * PlayerView 내부의 SubtitleView 바로 아래(그 아래 레이어)에 아래로 갈수록 어두워지는
 * 그라디언트 스크림 뷰를 삽입한다. 스크림은 영상 위에 그려지지만 자막 글자 아래에 놓인다.
 */
private fun PlayerView.attachSubtitleScrim(subtitleView: View?) {
    try {
        val sv = subtitleView ?: return
        val parent = sv.parent as? ViewGroup ?: return
        val index = parent.indexOfChild(sv)
        val scrim = object : View(context) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val colors = intArrayOf(0x00000000, 0x4D000000, 0x99000000.toInt(), 0xE6000000.toInt())

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                if (h <= 0) return
                val top = h * 0.50f
                paint.shader = LinearGradient(
                    0f, top, 0f, h.toFloat(),
                    colors,
                    floatArrayOf(0f, 0.45f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            }

            override fun onDraw(canvas: Canvas) {
                if (height <= 0) return
                canvas.drawRect(0f, height * 0.50f, width.toFloat(), height.toFloat(), paint)
            }
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        if (index >= 0) parent.addView(scrim, index, lp) else parent.addView(scrim, lp)
    } catch (e: Exception) {
        LogBus.log("ExoPlayer", "자막 스크림 삽입 실패: ${e.message}")
    }
}
