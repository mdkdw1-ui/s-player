package com.mdkdw1.splayer

import android.app.Activity
import android.content.Context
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
import android.webkit.CookieManager
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.mdkdw1.splayer.audio.ExoPcmAudioTap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun ExoPlayerBox(
    url: String,
    speed: Float,
    /** v0.9.0: 분리 오디오 전용 스트림 URL. 있으면 비디오와 MergingMediaSource 로 합쳐 싱크 재생한다. */
    audioUrl: String? = null,
    /** v0.9.5: 스트림을 감지한 페이지 URL/User-Agent (Referer·Origin·User-Agent 헤더용) */
    requestContext: StreamRequestContext = StreamRequestContext(),
    subtitleFile: File? = null,
    subtitleSizeFraction: Float = 0.06f,
    subtitleEnabled: Boolean = true,
    subtitleOffsetSec: Float = 0f,
    onPlaybackPosition: ((Long) -> Unit)? = null,
    useExternalSubtitle: Boolean = false,
    /** true 면 스피커 출력만 0(무음)으로 두고 자막만 표시한다. */
    muted: Boolean = false,
    /** v0.8.9: ExoPlayer 가 디코딩하는 PCM 을 TeeAudioProcessor 로 가로채 실시간 자막을 만든다. */
    livePcmEnabled: Boolean = false,
    /** v0.8.9: 좌상단 HUD 에 표시할 실시간 자막 상태 문구 (듣는 중... / 번역 중... / 오류). */
    liveStatusText: String? = null,
    liveStatusIsError: Boolean = false,
    /** v0.9.3: 16kHz 모노 PCM (재사용 버퍼, 샘플 수). 호출이 끝나기 전에 소비해야 한다. */
    onPcmSamples16k: ((FloatArray, Int) -> Unit)? = null,
    /** v0.9.3: PCM 캡처 실제 on/off (재생 중 && 자막 ON && PCM 자막 ON) 알림. */
    onPcmCaptureActive: ((Boolean) -> Unit)? = null,
    /** v0.9.3: 최근 시청/이어보기 — 새 미디어 로드 시 시작할 위치(ms). 0 이면 처음부터. */
    startPositionMs: Long = 0L,
    /** v0.9.3: 같은 URL 을 처음부터 다시 재생할 때 증가하는 토큰(강제 재로드). */
    restartToken: Int = 0,
    /** v0.9.3: 백그라운드 오디오 유지 옵션(오디오 포커스 해제 + WAKE_MODE_NETWORK). */
    keepAudioInBackground: Boolean = false,
    /** v0.9.3: 자막 스타일(글자 크기·배경 투명도·세로 위치). */
    subtitleStyle: SubtitleStyleConfig = SubtitleStyleConfig.DEFAULT,
    /** v0.9.3: 미디어 길이 콜백. */
    onDuration: ((Long) -> Unit)? = null,
    /** v0.9.3: 재생 위치 저장 콜백(주기적 + dispose 시). */
    onSavePosition: ((Long, Long) -> Unit)? = null,
    /** v0.9.6: 재생 위치가 크게 점프(사용자 시크)했을 때 알림 — 대기 중인 문맥 초기화용. */
    onSeek: ((Long) -> Unit)? = null,
    /** v0.9.11: 재생 오류 카드의 [🐞 로그] 버튼 — 앱 로그 패널을 연다. */
    onOpenLog: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var isFullscreen by remember { mutableStateOf(false) }

    // v0.8.9: TeeAudioProcessor 로 디코딩 PCM 을 가로채는 sink.
    // (볼륨 0 이어도 AudioProcessor 로 들어오는 원본 PCM 은 그대로 들어온다.)
    val pcmSamplesState = rememberUpdatedState(onPcmSamples16k)
    val pcmActiveState = rememberUpdatedState(onPcmCaptureActive)
    val seekCallbackState = rememberUpdatedState(onSeek)
    val speedState = rememberUpdatedState(speed)
    val pcmTap = remember {
        ExoPcmAudioTap(onSamples16k = { samples, length -> pcmSamplesState.value?.invoke(samples, length) })
    }
    val renderersFactory = remember {
        object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf<AudioProcessor>(TeeAudioProcessor(pcmTap)))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }
    }

    val player = remember {
        ExoPlayer.Builder(context, renderersFactory).build().apply {
            playWhenReady = true
            volume = if (muted) 0f else 1f
        }
    }
    // v0.9.5: 현재 로드에 쓰인 헤더 포함 MediaSourceFactory (합체 실패 시 단일 스트림 폴백에서도 재사용)
    val currentSourceFactory = remember { mutableStateOf<DefaultMediaSourceFactory?>(null) }

    // v0.9.1: 비어 있거나 유효하지 않은 URL 은 ExoPlayer 에 넘기지 않는다.
    val safeUrl = url.trim()
    val urlValid = MediaUrlUtils.isValidPlaybackUrl(safeUrl)
    // v0.9.0: 분리 오디오 스트림이 같은 미디어 그룹의 오디오 전용 URL 이면 합쳐 재생한다.
    // v0.9.1: 유효하지 않은 오디오 URL·비디오와 같은 URL 은 합체 대상에서 제외한다.
    val effectiveAudioUrl = remember(safeUrl, audioUrl) {
        MediaUrlUtils.pairAudioUrl(safeUrl, audioUrl)
            ?.takeIf { MediaUrlUtils.isValidPlaybackUrl(it) && it.trim() != safeUrl }
    }

    // 오프셋이 적용된 임시 SRT 파일 (리스너 폴백에서도 읽으므로 리스너보다 먼저 선언한다)
    var adjustedSrtFile by remember { mutableStateOf<File?>(null) }

    // v0.9.1: Player.Listener 콜백·오류 폴백에서 최신 파라미터를 읽기 위한 상태
    val safeUrlState = rememberUpdatedState(safeUrl)
    // v0.9.1: 합체(MergingMediaSource) 재생 중인지 / 이미 단일 스트림 폴백을 시도했는지
    val mergedInUse = remember { mutableStateOf(false) }
    val fallbackAttempted = remember { mutableStateOf(false) }

    // v0.9.0: 오디오 트랙 진단 — 재생 중인데 선택된 C.TRACK_TYPE_AUDIO 트랙이 0개면 배지/로그로 알린다.
    var audioTrackMissing by remember { mutableStateOf(false) }
    var hasSelectedAudioTrack by remember { mutableStateOf<Boolean?>(null) }
    var audioMissingLogged by remember { mutableStateOf(false) }

    // v0.9.11: 재생 오류 진단 카드 · 원탭 재시도 · 일시 오류 자동 재시도 1회.
    var playbackFailure by remember { mutableStateOf<PlaybackDiagnosis?>(null) }
    var playbackErrorCode by remember { mutableStateOf<String?>(null) }
    var playbackErrorHttp by remember { mutableStateOf<Int?>(null) }
    var autoRetryUsed by remember { mutableStateOf(0) }
    var retrying by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableStateOf(0) }
    var pendingRetryDelayMs by remember { mutableStateOf(0L) }
    var skipMergeOnce by remember { mutableStateOf(false) }

    // v0.8.9: 재생 중일 때만 PCM 을 수집한다. 일시정지·자막 OFF·화면 이탈 시 수집/STT 를 멈춘다.
    var isPlaying by remember { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                // v0.9.1: 리스너 콜백에서 예외가 나면 메인 스레드가 죽어 앱이 크래시하므로 방어한다.
                try {
                    isPlaying = playing
                    if (playing && hasSelectedAudioTrack == false) {
                        audioTrackMissing = true
                        if (!audioMissingLogged) {
                            audioMissingLogged = true
                            LogBus.log("ExoPcm", "오디오 트랙 없음")
                        }
                    }
                } catch (t: Throwable) {
                    LogBus.log("ExoPlayer", "onIsPlayingChanged 처리 예외: ${t.message ?: t.javaClass.simpleName}")
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                try {
                    val hasAudio = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                    hasSelectedAudioTrack = hasAudio
                    if (hasAudio) {
                        audioTrackMissing = false
                        audioMissingLogged = false
                    } else if (player.isPlaying) {
                        audioTrackMissing = true
                        if (!audioMissingLogged) {
                            audioMissingLogged = true
                            LogBus.log("ExoPcm", "오디오 트랙 없음")
                        }
                    }
                } catch (t: Throwable) {
                    LogBus.log("ExoPlayer", "onTracksChanged 처리 예외: ${t.message ?: t.javaClass.simpleName}")
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                try {
                    // v0.9.11: 재생이 실제로 시작되면(READY) 오류 카드·재시도 상태를 초기화한다.
                    if (playbackState == Player.STATE_READY) {
                        if (playbackFailure != null) LogBus.log("ExoPlayer", "재생 복구됨 — 오류 카드 닫음")
                        playbackFailure = null
                        retrying = false
                        autoRetryUsed = 0
                    }
                } catch (t: Throwable) {
                    LogBus.log("ExoPlayer", "onPlaybackStateChanged 처리 예외: ${t.message ?: t.javaClass.simpleName}")
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // v0.9.1: MergingMediaSource 로 합체 재생 중 오류가 나면 크래시 대신 단일 스트림으로 1회 폴백한다.
                // v0.9.5: HTTP 오류면 실제 상태 코드(403/404/410 등)와 문제 URL 을 함께 로그로 남긴다.
                // v0.9.11: PlaybackDiagnostics 로 분류해 플레이어 위 오류 카드(원인·안내·다시 시도)를 띄우고,
                //          네트워크·타임아웃·429·5xx 같은 일시 오류는 1.4초 뒤 자동으로 1회 재시도한다.
                try {
                    val invalid = findInvalidResponseCode(error)
                    val diagnosis = PlaybackDiagnostics.diagnose(
                        errorCodeName = error.errorCodeName,
                        httpCode = invalid?.responseCode,
                        message = error.message
                    )
                    LogBus.log("ExoPlayer", "재생 오류 — " + PlaybackDiagnostics.logLine(diagnosis, error.errorCodeName, invalid?.responseCode, error.message))
                    if (invalid != null) {
                        LogBus.log("ExoPlayer", "재생 오류 URL: ${invalid.dataSpec.uri}")
                    }
                    playbackErrorCode = error.errorCodeName
                    playbackErrorHttp = invalid?.responseCode
                    if (mergedInUse.value && !fallbackAttempted.value) {
                        fallbackAttempted.value = true
                        mergedInUse.value = false
                        val u = safeUrlState.value
                        if (MediaUrlUtils.isValidPlaybackUrl(u)) {
                            LogBus.log(
                                "ExoPlayer",
                                "합체 재생 실패 → 단일 스트림 폴백: ${MediaUrlUtils.displayName(u)}"
                            )
                            retrying = true
                            playbackFailure = null
                            pendingRetryDelayMs = 0L
                            skipMergeOnce = true
                            reloadNonce++
                        } else {
                            playbackFailure = diagnosis
                            retrying = false
                        }
                    } else if (PlaybackDiagnostics.shouldAutoRetry(diagnosis, autoRetryUsed)) {
                        autoRetryUsed++
                        retrying = true
                        playbackFailure = null
                        pendingRetryDelayMs = PlaybackDiagnostics.AUTO_RETRY_DELAY_MS
                        reloadNonce++
                        LogBus.log("ExoPlayer", "일시 오류 자동 재시도 예약 (${autoRetryUsed}/${PlaybackDiagnostics.MAX_AUTO_RETRIES}) — ${diagnosis.badge}")
                    } else {
                        playbackFailure = diagnosis
                        retrying = false
                    }
                } catch (t: Throwable) {
                    LogBus.log("ExoPlayer", "재생 오류 폴백 처리 실패: ${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
        try {
            player.addListener(listener)
            if (player.isPlaying) isPlaying = true
        } catch (t: Throwable) {
            LogBus.log("ExoPlayer", "플레이어 리스너 등록 실패: ${t.message ?: t.javaClass.simpleName}")
        }
        onDispose {
            try { player.removeListener(listener) } catch (_: Throwable) {}
        }
    }
    val pcmCaptureActive = livePcmEnabled && subtitleEnabled && isPlaying
    LaunchedEffect(pcmCaptureActive) {
        pcmTap.setCapturing(pcmCaptureActive)
        pcmActiveState.value?.invoke(pcmCaptureActive)
        if (pcmCaptureActive) {
            LogBus.log("ExoPcm", "PCM 실시간 자막 캡처 시작")
        }
    }

    // v0.9.3: 백그라운드 오디오 유지 옵션 — 오디오 포커스를 놓고도 계속 재생 + 화면 꺼짐 대비 wake mode
    LaunchedEffect(keepAudioInBackground, player) {
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
            player.setAudioAttributes(attrs, PlaybackFeaturePolicy.exoHandleAudioFocus(keepAudioInBackground))
            if (PlaybackFeaturePolicy.useWakeMode(keepAudioInBackground)) {
                player.setWakeMode(C.WAKE_MODE_NETWORK)
            } else {
                player.setWakeMode(C.WAKE_MODE_NONE)
            }
        } catch (t: Throwable) {
            LogBus.log("ExoPlayer", "백그라운드 오디오 옵션 적용 실패: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    // 무음 자막 모드: 스피커(플레이어) 볼륨만 0으로 만든다. 기기 미디어 볼륨과 무관하게 자막은 스트림 STT 로 생성된다.
    LaunchedEffect(muted, keepAudioInBackground) {
        try {
            player.volume = PlaybackFeaturePolicy.effectiveVolume(keepAudioInBackground, muted)
        } catch (t: Throwable) {
            LogBus.log("ExoPlayer", "볼륨 적용 실패: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    // onPlaybackPosition 람다가 매 리컴포지션마다 새로 만들어져도 폴링 루프가 재시작되지 않게 한다.
    val positionCallback by rememberUpdatedState(onPlaybackPosition)
    val durationCallback by rememberUpdatedState(onDuration)
    val savePositionCallback by rememberUpdatedState(onSavePosition)
    val startPositionState = rememberUpdatedState(startPositionMs)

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
    val loadKey = safeUrl + "\u0000" + (effectiveAudioUrl ?: "") + "\u0000" + restartToken
    LaunchedEffect(safeUrl, effectiveAudioUrl, adjustedSrtFile, subtitleEnabled, useExternalSubtitle, restartToken, reloadNonce) {
        // v0.9.11: 자동 재시도는 짧게 기다렸다가 다시 연결한다.
        val retryDelay = pendingRetryDelayMs
        if (retryDelay > 0L) {
            pendingRetryDelayMs = 0L
            LogBus.log("ExoPlayer", "재시도 대기 ${retryDelay}ms 후 재연결")
            kotlinx.coroutines.delay(retryDelay)
        }
        // 재시도가 합체 폴백이면 이번 한 번은 단일 스트림으로 바로 연다(무한 폴백 방지).
        val skipMergingThisLoad = skipMergeOnce
        skipMergeOnce = false
        // 새 미디어 로드: 오디오 트랙 진단 상태 초기화
        hasSelectedAudioTrack = null
        audioTrackMissing = false
        audioMissingLogged = false
        if (!skipMergingThisLoad) {
            fallbackAttempted.value = false
            mergedInUse.value = false
        }

        // v0.9.1: 빈 URL·공백·지원하지 않는 스킴은 로드하지 않고 로그만 남긴다(크래시 방지).
        if (!urlValid) {
            LogBus.log("ExoPlayer", "재생 URL 없음/유효하지 않음 → 로드 건너뜀: ${url.take(60)}")
            loadedUrl.value = null
            return@LaunchedEffect
        }

        try {
            val videoItem = buildPlayerMediaItem(safeUrl, adjustedSrtFile, subtitleEnabled, useExternalSubtitle)
            // 같은 영상에서 자막/오프셋만 바뀔 때는 재생 위치를 유지한다.
            val sameUrl = loadedUrl.value == loadKey
            if (!sameUrl) {
                // v0.9.11: 다른 스트림으로 넘어가면 이전 오류 카드를 닫는다.
                playbackFailure = null
                retrying = false
                autoRetryUsed = 0
            }
            val keepPosition = try {
                if (sameUrl) player.currentPosition else 0L
            } catch (_: Throwable) {
                0L
            }

            // v0.9.5: WebView 가 미디어 스트림을 감지할 때의 페이지 URL/UA + CookieManager 쿠키를
            // HttpDataSource 요청 헤더(Referer·Origin·User-Agent·Cookie)로 붙인다 → CDN 403 방지.
            val contextMatchesStream = requestContext.streamUrl != null &&
                (requestContext.streamUrl == safeUrl || requestContext.streamUrl == effectiveAudioUrl)
            val cookie = try {
                val cm = CookieManager.getInstance()
                StreamHeaderPolicy.mergeCookies(
                    cm.getCookie(safeUrl),
                    effectiveAudioUrl?.let { cm.getCookie(it) }
                )
            } catch (_: Throwable) {
                null
            }
            val headers = StreamHeaderPolicy.headersFor(
                context = requestContext,
                isContextForCurrentStream = contextMatchesStream,
                cookie = cookie,
                fallbackUserAgent = WebUrlUtils.userAgent(false)
            )
            val httpFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(30_000)
                .setDefaultRequestProperties(StreamHeaderPolicy.dataSourceProperties(headers))
            StreamHeaderPolicy.userAgentOf(headers)?.let { ua -> httpFactory.setUserAgent(ua) }
            val sourceFactory = DefaultMediaSourceFactory(httpFactory)
            currentSourceFactory.value = sourceFactory
            if (!sameUrl) {
                LogBus.log(
                    "ExoPlayer",
                    "스트림 요청 헤더: UA=${if (headers[StreamHeaderPolicy.HEADER_USER_AGENT]?.isNotBlank() == true) "설정" else "기본"}, " +
                        "Referer=${headers[StreamHeaderPolicy.HEADER_REFERER]?.take(90) ?: "없음"}, " +
                        "Origin=${headers[StreamHeaderPolicy.HEADER_ORIGIN] ?: "없음"}, " +
                        "Cookie=${if (headers[StreamHeaderPolicy.HEADER_COOKIE] != null) "있음" else "없음"}"
                )
            }

            var merged = false
            if (!skipMergingThisLoad && effectiveAudioUrl != null && MediaUrlUtils.isValidPlaybackUrl(effectiveAudioUrl)) {
                // v0.9.0: 비디오 전용 + 오디오 전용 분리 스트림을 MergingMediaSource 로 합쳐 싱크 재생.
                // v0.9.1: 생성·설정·로드 실패 시 크래시하지 않고 단일 스트림으로 폴백한다.
                try {
                    val videoSource = sourceFactory.createMediaSource(videoItem)
                    val audioSource = sourceFactory.createMediaSource(
                        MediaItem.Builder().setUri(effectiveAudioUrl).build()
                    )
                    val merging = MergingMediaSource(videoSource, audioSource)
                    player.setMediaSource(merging)
                    merged = true
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    LogBus.log(
                        "ExoPlayer",
                        "합체 재생 실패 → 단일 스트림 폴백: ${t.message ?: t.javaClass.simpleName}"
                    )
                    try {
                        player.stop()
                        player.clearMediaItems()
                    } catch (_: Throwable) {
                    }
                    merged = false
                }
            }
            if (merged) {
                if (!sameUrl) {
                    LogBus.log(
                        "ExoPlayer",
                        "분리 영상+오디오 합체 재생: ${MediaUrlUtils.displayName(safeUrl)} + ${MediaUrlUtils.displayName(effectiveAudioUrl ?: "")}"
                    )
                }
            } else {
                try {
                    // v0.9.5: 헤더가 적용된 MediaSourceFactory 로 HLS/DASH/MP4 모두 로드한다.
                    player.setMediaSource(sourceFactory.createMediaSource(videoItem))
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    LogBus.log("ExoPlayer", "미디어 로드 실패(단일 스트림): ${t.message ?: t.javaClass.simpleName}")
                    return@LaunchedEffect
                }
            }
            mergedInUse.value = merged
            try {
                player.prepare()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                LogBus.log("ExoPlayer", "prepare 실패: ${t.message ?: t.javaClass.simpleName}")
            }
            try {
                if (sameUrl && keepPosition > 0) {
                    player.seekTo(keepPosition)
                } else if (!sameUrl) {
                    // v0.9.3: 최근 시청/이어보기 시작 위치
                    val startPos = startPositionState.value.coerceAtLeast(0L)
                    if (startPos > 0L) {
                        player.seekTo(startPos)
                        LogBus.log("ExoPlayer", "이어보기 위치로 시크: ${ResumePolicy.formatClock(startPos)}")
                    }
                }
            } catch (t: Throwable) {
                LogBus.log("ExoPlayer", "seekTo 실패: ${t.message ?: t.javaClass.simpleName}")
            }
            try {
                player.play()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                LogBus.log("ExoPlayer", "play 실패: ${t.message ?: t.javaClass.simpleName}")
            }
            loadedUrl.value = loadKey
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            LogBus.log("ExoPlayer", "미디어 로드 예외: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    LaunchedEffect(speed) {
        try {
            // 4.0x 까지 피치 유지(pitch=1.0) 배속을 그대로 ExoPlayer 에 전달한다.
            player.playbackParameters = PlaybackParameters(speed.coerceIn(0.25f, 4.0f), 1.0f)
        } catch (t: Throwable) {
            LogBus.log("ExoPlayer", "배속 적용 실패: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    // 재생 위치 콜백 (100ms 폴링) + v0.9.3 길이 콜백/이어보기 주기 저장
    LaunchedEffect(player) {
        var lastDurationMs = -1L
        var lastSavedMs = -1L
        var lastPollPosMs = -1L
        var lastPollAtMs = 0L
        while (true) {
            try {
                val pos = player.currentPosition
                val nowRealtimeMs = android.os.SystemClock.elapsedRealtime()
                // v0.9.6: 경과 시간과 배속으로 설명되지 않는 큰 위치 점프 = 사용자 시크 → 문맥 초기화 알림
                if (lastPollPosMs >= 0L) {
                    val elapsed = (nowRealtimeMs - lastPollAtMs).coerceAtLeast(0L)
                    val expectedMax = (elapsed * speedState.value.coerceAtLeast(1f)).toLong() + 800L
                    val delta = kotlin.math.abs(pos - lastPollPosMs)
                    if (delta > maxOf(1_500L, expectedMax)) {
                        try {
                            seekCallbackState.value?.invoke(pos)
                        } catch (_: Throwable) {
                        }
                        LogBus.log("ExoPlayer", "시크 감지 → 문맥 초기화 (${pos}ms)")
                    }
                }
                lastPollPosMs = pos
                lastPollAtMs = nowRealtimeMs
                positionCallback?.invoke(pos)
                val durRaw = try { player.duration } catch (_: Throwable) { C.TIME_UNSET }
                val dur = if (durRaw == C.TIME_UNSET || durRaw < 0L) 0L else durRaw
                if (dur > 0L && dur != lastDurationMs) {
                    lastDurationMs = dur
                    durationCallback?.invoke(dur)
                }
                if (pos > 0L && kotlin.math.abs(pos - lastSavedMs) >= ResumePolicy.SAVE_STEP_MS) {
                    lastSavedMs = pos
                    savePositionCallback?.invoke(pos, dur)
                }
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
                // v0.9.3: 화면을 벗어나는 순간에도 재생 위치를 저장한다.
                val pos = player.currentPosition
                val durRaw = player.duration
                val dur = if (durRaw == C.TIME_UNSET || durRaw < 0L) 0L else durRaw
                savePositionCallback?.invoke(pos, dur)
            } catch (_: Throwable) {}
            try {
                pcmTap.setCapturing(false)
                pcmActiveState.value?.invoke(false)
            } catch (_: Exception) {}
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

                    // 자막 텍스트: 고대비 흰색 + 드롭 섀도, 배경은 딥 다크 글래스. (v0.9.3 스타일 반영)
                    val st = subtitleStyle.normalized()
                    subtitleView?.setStyle(
                        CaptionStyleCompat(
                            AndroidColor.WHITE,
                            AndroidColor.argb(st.backgroundAlpha(), 8, 13, 28),
                            AndroidColor.TRANSPARENT,
                            CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                            AndroidColor.WHITE,
                            null
                        )
                    )
                    subtitleView?.setFractionalTextSize(subtitleSizeFraction * st.fontScale)
                    subtitleView?.setBottomPaddingFraction(st.bottomPaddingFraction())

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
                val st = subtitleStyle.normalized()
                view.subtitleView?.setFractionalTextSize(subtitleSizeFraction * st.fontScale)
                view.subtitleView?.setBottomPaddingFraction(st.bottomPaddingFraction())
                try {
                    view.subtitleView?.setStyle(
                        CaptionStyleCompat(
                            AndroidColor.WHITE,
                            AndroidColor.argb(st.backgroundAlpha(), 8, 13, 28),
                            AndroidColor.TRANSPARENT,
                            CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
                            AndroidColor.WHITE,
                            null
                        )
                    )
                } catch (_: Throwable) {}
            }
        )

        // v0.9.1: 유효하지 않은 URL 이면 PlayerView 대신 안전 안내를 띄운다.
        if (!urlValid) {
            Text(
                text = "재생할 수 없는 스트림 주소입니다",
                color = SPalette.TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // 반투명 다크 캡슐 HUD 배지 (오디오 없음 경고 / 무음 자막 모드 / 실시간 자막 상태 / 현재 배속 / 재연결 중)
        val showLiveStatus = liveStatusText != null &&
            !(audioTrackMissing && liveStatusText.startsWith("🎧"))
        if (mutedHud != null || speedHud != null || showLiveStatus || audioTrackMissing || retrying) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 10.dp, top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (audioTrackMissing) {
                    GlassBadge(
                        text = "⚠ 오디오 없음",
                        tint = Color(0xFFFCA5A5),
                        dotColor = SPalette.LiveRed,
                        background = Color(0x990B1126),
                        fontSize = 11
                    )
                }
                if (mutedHud != null) {
                    GlassBadge(
                        text = mutedHud,
                        tint = Color(0xFFFECACA),
                        dotColor = SPalette.LiveRed,
                        background = Color(0x990B1126),
                        fontSize = 11
                    )
                }
                if (showLiveStatus && liveStatusText != null) {
                    GlassBadge(
                        text = liveStatusText,
                        tint = if (liveStatusIsError) Color(0xFFFCA5A5) else Color(0xFFBAE6FD),
                        dotColor = if (liveStatusIsError) SPalette.LiveRed else SPalette.Sky,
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
                if (retrying) {
                    GlassBadge(
                        text = PlaybackDiagnostics.retryingLabel(autoRetryUsed),
                        tint = Color(0xFFFDE68A),
                        dotColor = SPalette.Amber,
                        dotAlpha = liveDotAlphaOrStatic(),
                        background = Color(0x990B1126),
                        fontSize = 11
                    )
                }
            }
        }

        // v0.9.11: 재생 오류 진단 카드 — 원인·해결 안내·원탭 다시 시도·로그 열기.
        val failure = playbackFailure
        if (failure != null && urlValid) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x99040A16)),
                contentAlignment = Alignment.Center
            ) {
                SPlayerGlassCard(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(20.dp),
                    gradient = UiStyle.errorCardGradient().map { Color(it) },
                    borderColors = listOf(Color(0x88FB7185), Color(0x22FB7185)),
                    elevation = 14.dp,
                    spotColor = SPalette.LiveRed,
                    contentPadding = PaddingValues(16.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "⚠ 재생 오류",
                            color = Color(UiStyle.ERROR_TEXT),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.weight(1f)
                        )
                        GlassBadge(
                            text = failure.badge,
                            tint = Color(UiStyle.ERROR_TEXT),
                            background = Color(0x33FB7185),
                            borderColor = Color(0x66FB7185),
                            fontSize = 9,
                            horizontalPadding = 7.dp,
                            verticalPadding = 2.dp
                        )
                    }
                    Spacer(Modifier.height(7.dp))
                    Text(
                        failure.title,
                        color = SPalette.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        failure.hint,
                        color = SPalette.TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                    if (!playbackErrorCode.isNullOrBlank() || playbackErrorHttp != null) {
                        Spacer(Modifier.height(5.dp))
                        val codeLine = buildString {
                            append("코드: ")
                            append(playbackErrorCode?.takeIf { it.isNotBlank() } ?: failure.category.name)
                            playbackErrorHttp?.let { append(" · HTTP $it") }
                        }
                        Text(
                            codeLine,
                            color = SPalette.TextTertiary,
                            fontSize = 9.sp,
                            maxLines = 1
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (failure.retryable) {
                            GradientPillButton(
                                text = PlaybackDiagnostics.retryButtonLabel(0),
                                onClick = {
                                    LogBus.log("ExoPlayer", "사용자 다시 시도 (${failure.badge})")
                                    playbackFailure = null
                                    retrying = true
                                    autoRetryUsed = 0
                                    pendingRetryDelayMs = 0L
                                    skipMergeOnce = false
                                    reloadNonce++
                                },
                                height = 40.dp,
                                fontSize = 12
                            )
                        }
                        if (onOpenLog != null) {
                            GhostPillButton(
                                text = "🐞 로그",
                                onClick = onOpenLog,
                                height = 36.dp,
                                fontSize = 11
                            )
                        }
                        GhostPillButton(
                            text = "닫기",
                            onClick = { playbackFailure = null },
                            height = 36.dp,
                            fontSize = 11
                        )
                    }
                }
            }
        }
    }
}

/** HUD 재연결 배지용 은은한 고정 알파(무한 애니메이션 없이도 시인성 확보). */
private fun liveDotAlphaOrStatic(): Float = 0.85f

/**
 * v0.9.5: PlaybackException 원인 체인에서 HttpDataSource.InvalidResponseCodeException 을 찾는다.
 * (HTTP 403/404/410 등 실제 응답 코드를 로그에 남기기 위함)
 */
private fun findInvalidResponseCode(error: Throwable?): HttpDataSource.InvalidResponseCodeException? {
    var cur: Throwable? = error
    var depth = 0
    while (cur != null && depth < 8) {
        if (cur is HttpDataSource.InvalidResponseCodeException) return cur
        cur = cur.cause
        depth++
    }
    return null
}

/**
 * v0.9.1: ExoPlayer 에 넘길 MediaItem 을 만든다. 외부 자막 설정이 실패해도 본 영상 로드는 막지 않는다.
 */
private fun buildPlayerMediaItem(
    url: String,
    srt: File?,
    subtitleEnabled: Boolean,
    useExternalSubtitle: Boolean
): MediaItem {
    val builder = MediaItem.Builder().setUri(url)
    try {
        // v0.9.2: DASH(.mpd) 매니페스트는 MIME 힌트를 명시해 DashMediaSource 로 라우팅한다.
        MediaUrlUtils.playbackMimeHint(url)?.let { mime -> builder.setMimeType(mime) }
    } catch (t: Throwable) {
        LogBus.log("ExoPlayer", "MIME 힌트 적용 실패: ${t.message ?: t.javaClass.simpleName}")
    }
    try {
        if (!useExternalSubtitle && subtitleEnabled && srt != null && srt.exists()) {
            val subtitle = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(srt))
                .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                .setLanguage("ko")
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            builder.setSubtitleConfigurations(listOf(subtitle))
        }
    } catch (t: Throwable) {
        LogBus.log("ExoPlayer", "외부 자막 설정 실패: ${t.message ?: t.javaClass.simpleName}")
    }
    return builder.build()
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
