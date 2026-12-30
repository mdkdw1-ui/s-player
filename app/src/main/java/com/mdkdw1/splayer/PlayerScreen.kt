package com.mdkdw1.splayer

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.webkit.WebView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.*
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(vm: PlayerViewModel = viewModel()) {
    val ctx = LocalContext.current

    val mode by vm.mode.collectAsState()
    val speed by vm.speed.collectAsState()
    val subtitle by vm.subtitle.collectAsState()
    val videoUrl by vm.videoUrl.collectAsState()
    val loadUrl by vm.loadUrl.collectAsState()
    val urlInput by vm.urlInput.collectAsState()
    val videoFound by vm.videoFound.collectAsState()
    val modelStatus by vm.modelStatus.collectAsState()
    val captureOn by vm.captureOn.collectAsState()
    val logs by LogBus.lines.collectAsState()
    val whisperModel by vm.whisperModel.collectAsState()
    val senseVoice by vm.senseVoice.collectAsState()
    val sttState by vm.sttState.collectAsState()
    val sourceLang by vm.sourceLang.collectAsState()
    val detectedLang by vm.detectedLang.collectAsState()
    val modelFolderReady by vm.modelFolderReady.collectAsState()
    val modelFolderName by vm.modelFolderName.collectAsState()
    val subtitleSize by vm.subtitleSize.collectAsState()
    val subtitleEnabled by vm.subtitleEnabled.collectAsState()
    val history by vm.history.collectAsState()
    val bookmarks by vm.bookmarks.collectAsState()
    val desktopUA by vm.desktopUA.collectAsState()
    val webViewReloadKey by vm.webViewReloadKey.collectAsState()
    val subtitleOffset by vm.subtitleOffset.collectAsState()
    val subtitleTrack by vm.subtitleTrack.collectAsState()
    val playbackPositionState = vm.playbackPositionMs.collectAsState()
    val streamingStt by vm.streamingStt.collectAsState()
    val speedCorrection by vm.speedCorrection.collectAsState()
    val externalLiveOn by vm.externalLiveOn.collectAsState()
    val silentSubtitleMode by vm.silentSubtitleMode.collectAsState()
    val detectedMediaUrl by vm.detectedMediaUrl.collectAsState()
    val audioTrackUrl by vm.audioTrackUrl.collectAsState()
    val videoRevealSignal by vm.videoRevealSignal.collectAsState()
    val liveCaption by vm.liveCaption.collectAsState()
    val pcmLiveEnabled by vm.pcmLiveEnabled.collectAsState()
    // ===== v0.9.3 신규 상태 =====
    val subtitleStyle by vm.subtitleStyle.collectAsState()
    val watchHistory by vm.watchHistory.collectAsState()
    val resumeStartPositionMs by vm.resumeStartPositionMs.collectAsState()
    val resumeBannerMs by vm.resumeBannerMs.collectAsState()
    val playRestartToken by vm.playRestartToken.collectAsState()
    val transcriptEntries by vm.transcriptEntries.collectAsState()
    val pipEnabled by vm.pipEnabled.collectAsState()
    val backgroundAudioEnabled by vm.backgroundAudioEnabled.collectAsState()
    // v0.9.5: 스트림 요청 컨텍스트(Referer/Origin/UA) · 내장 브라우저 광고 차단 ON/OFF
    val streamRequestContext by vm.streamRequestContext.collectAsState()
    val adBlockEnabled by vm.adBlockEnabled.collectAsState()
    val sentenceContextEnabled by vm.sentenceContextEnabled.collectAsState()
    // v0.9.9: 번역 방식(하이브리드/온라인/로컬)
    val translationMode by vm.translationMode.collectAsState()

    // v0.8.9: 무음/로컬 모드에서 실시간 자막 파이프라인이 작동 중임을 보여주는 상태 배지 문구
    val liveStatusText = if (pcmLiveEnabled || liveCaption.active) {
        WebLayoutPolicy.liveCaptionBadgeText(liveCaption.stage, liveCaption.message)
    } else null
    val liveStatusIsError = WebLayoutPolicy.isLiveCaptionError(liveCaption.stage)

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webCanGoBack by remember { mutableStateOf(false) }
    var webCanGoForward by remember { mutableStateOf(false) }
    var langMenuOpen by remember { mutableStateOf(false) }
    var whisperMenuOpen by remember { mutableStateOf(false) }
    var senseVoiceDialogOpen by remember { mutableStateOf(false) }
    var logPanelOpen by remember { mutableStateOf(false) }
    var sttPanelOpen by remember { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var cachePanelOpen by remember { mutableStateOf(false) }
    var sourceLangMenuOpen by remember { mutableStateOf(false) }
    var historyPanelOpen by remember { mutableStateOf(false) }
    var bookmarkPanelOpen by remember { mutableStateOf(false) }
    // v0.9.3: 자막 스타일/최근 시청/대본 내보내기 다이얼로그
    var styleDialogOpen by remember { mutableStateOf(false) }
    var recentDialogOpen by remember { mutableStateOf(false) }
    var transcriptDialogOpen by remember { mutableStateOf(false) }
    // v0.9.14: 자막 대본 검색어
    var transcriptQuery by remember { mutableStateOf("") }
    // v0.8.7~0.8.8: 웹·로컬 모두 히어로 카드·배속 슬라이더·옵션 칩/자막 패널은 기본 접힘 (상단 ⚙ / ⋮ 로만 펼침)
    var webToolsExpanded by remember { mutableStateOf(WebLayoutPolicy.WEB_TOOLS_DEFAULT_EXPANDED) }

    // v0.8.8: playMediaInApp()/LOCAL 전환 시 STT 결과 패널·펼친 도구를 닫아 ExoPlayerBox 영상이 바로 보이게 한다.
    LaunchedEffect(videoRevealSignal) {
        if (videoRevealSignal > 0) {
            sttPanelOpen = false
            webToolsExpanded = false
        }
    }
    // 원탭 외부 자막/오디오 캡처 시작 과정(오버레이 → RECORD_AUDIO → 알림 → MediaProjection)이 진행 중인지
    var pendingCaptureFlow by remember { mutableStateOf<CaptureFlow?>(null) }
    var notificationsAsked by remember { mutableStateOf(false) }

    val showToast: (String) -> Unit = { msg ->
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    // v0.9.3: 대본 내보내기/공유 헬퍼
    val shareExported: (java.io.File?, TranscriptFormat) -> Unit = { file, fmt ->
        if (file == null) {
            showToast("내보낼 자막이 없습니다")
        } else {
            val intent = TranscriptFileStore.buildShareIntent(ctx, file, fmt)
            if (intent == null) {
                showToast("공유 준비 실패")
            } else {
                try {
                    ctx.startActivity(android.content.Intent.createChooser(intent, "자막 공유 (${file.name})"))
                } catch (e: Exception) {
                    LogBus.log("UI", "대본 공유 실패: ${e.message}")
                    showToast("공유할 앱이 없습니다")
                }
            }
        }
    }
    val exportSrtSave: () -> Unit = {
        val f = vm.exportTranscriptSrt()
        showToast(if (f != null) "SRT 저장: ${f.name}" else "내보낼 자막이 없습니다")
    }
    val exportTxtSave: () -> Unit = {
        val f = vm.exportTranscriptTxt()
        showToast(if (f != null) "TXT 저장: ${f.name}" else "내보낼 자막이 없습니다")
    }
    val exportSrtShare: () -> Unit = { shareExported(vm.exportTranscriptSrt(), TranscriptFormat.SRT) }
    val exportTxtShare: () -> Unit = { shareExported(vm.exportTranscriptTxt(), TranscriptFormat.TXT) }
    val enterPipNow: () -> Unit = {
        if (!pipEnabled) {
            showToast("PIP 옵션을 먼저 켜세요")
        } else if (!PipHelper.canEnterNow(ctx, PipHelper.fromContext(ctx))) {
            showToast(PlaybackFeaturePolicy.pipUnsupportedText())
        } else if (PipHelper.enter(PipHelper.fromContext(ctx))) {
            showToast("PIP 모드로 전환")
        } else {
            showToast("PIP 전환 실패")
        }
    }

    // 권한 게이트: ① 오버레이 → ② RECORD_AUDIO(필수) → ③ 알림(13+, 선택) → ④ MediaProjection.
    // 런처 콜백들이 다음 단계를 이어 부르므로 먼저 변수로 선언하고 아래에서 연결한다.
    var continueCaptureGate: (CaptureFlow?, Boolean) -> Unit = { _, _ -> }

    val captureLauncher = rememberCapturePermissionLauncher(
        onGranted = { code, data ->
            val flow = pendingCaptureFlow
            pendingCaptureFlow = null
            when (flow) {
                CaptureFlow.EXTERNAL_LIVE -> vm.startExternalLive(code, data)
                CaptureFlow.CAPTURE_ONLY -> vm.startCapture(code, data)
                null -> {
                    LogBus.log("CAP", "MediaProjection 승인 — 대기 중인 흐름이 없어 캡처만 시작")
                    vm.startCapture(code, data)
                }
            }
        },
        onDenied = {
            pendingCaptureFlow = null
            LogBus.log("CAP", "MediaProjection(화면·오디오 캡처) 권한 거부됨")
            showToast("화면·오디오 캡처 권한이 필요합니다")
        }
    )

    // ② RECORD_AUDIO 런타임 권한 요청 결과. 거부하면 로그·토스트·플로팅 상태 배지로 안내하고 중단.
    val recordAudioLauncher = rememberRecordAudioPermissionLauncher { granted ->
        if (granted) {
            LogBus.log("CAP", "RECORD_AUDIO 권한 허용됨 → 다음 단계 진행")
            continueCaptureGate(null, false)
        } else {
            pendingCaptureFlow = null
            val msg = CaptureGate.deniedMessage(CaptureGateStep.BLOCKED_NO_RECORD_AUDIO)
                ?: "RECORD_AUDIO 권한이 거부됨"
            LogBus.log("CAP", msg)
            FloatingSubtitleService.setStatus("권한 필요")
            showToast("마이크(RECORD_AUDIO) 권한을 허용해야 시스템 소리를 캡처할 수 있습니다")
        }
    }

    // ③ Android 13+ 알림 권한. 거부돼도 캡처는 계속 진행한다.
    val notificationLauncher = rememberNotificationPermissionLauncher { granted ->
        if (!granted) {
            LogBus.log("CAP", "알림(POST_NOTIFICATIONS) 권한 미허용 — 알림 없이 오디오 캡처를 계속합니다")
        }
        continueCaptureGate(null, true)
    }

    val overlayLauncher = rememberOverlayPermissionLauncher { granted ->
        if (granted) {
            if (pendingCaptureFlow != null) {
                // 오버레이 권한을 얻은 뒤 RECORD_AUDIO → MediaProjection 승인으로 이어진다.
                continueCaptureGate(null, false)
            } else {
                FloatingSubtitleService.start(ctx)
            }
        } else {
            val flow = pendingCaptureFlow
            pendingCaptureFlow = null
            if (flow != null) {
                val msg = CaptureGate.deniedMessage(CaptureGateStep.WAIT_OVERLAY) ?: "오버레이 권한이 거부됨"
                LogBus.log("CAP", msg)
                showToast("다른 앱 위에 표시(오버레이) 권한이 필요합니다")
            } else {
                LogBus.log("UI", "오버레이 권한 거부됨")
            }
        }
    }

    continueCaptureGate = gate@{ flowArg, notificationsAlreadyAsked ->
        val flow = flowArg ?: pendingCaptureFlow ?: return@gate
        val snapshot = currentPermissionSnapshot(ctx)
        val step = CaptureGate.nextStep(
            snapshot = snapshot,
            sdkInt = Build.VERSION.SDK_INT,
            notificationsAsked = notificationsAlreadyAsked || notificationsAsked
        )
        LogBus.log("CAP", "권한 게이트 ${CaptureGate.flowSummary(flow)} → $step")
        when (step) {
            CaptureGateStep.WAIT_OVERLAY ->
                overlayLauncher.launch(OverlayPermissionHelper.buildSettingsIntent(ctx))
            CaptureGateStep.WAIT_RECORD_AUDIO ->
                recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
            CaptureGateStep.WAIT_NOTIFICATIONS -> {
                notificationsAsked = true
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            CaptureGateStep.LAUNCH_PROJECTION ->
                captureLauncher.launch(buildCaptureIntent(ctx))
            CaptureGateStep.BLOCKED_NO_RECORD_AUDIO -> {
                pendingCaptureFlow = null
                val msg = CaptureGate.deniedMessage(step) ?: "RECORD_AUDIO 권한이 거부됨"
                LogBus.log("CAP", msg)
                FloatingSubtitleService.setStatus("권한 필요")
                showToast("마이크(RECORD_AUDIO) 권한을 허용해야 시스템 소리를 캡처할 수 있습니다")
            }
        }
    }

    // 원탭 외부 브라우저/앱 실시간 자막: 오버레이 권한 → RECORD_AUDIO → MediaProjection → 플로팅 자막창
    val beginExternalLive: () -> Unit = {
        pendingCaptureFlow = CaptureFlow.EXTERNAL_LIVE
        notificationsAsked = false
        continueCaptureGate(CaptureFlow.EXTERNAL_LIVE, false)
    }

    // 상단 메뉴의 오디오 캡처 시작(플로팅 창 없이 캡처만): 같은 권한 게이트를 거친다.
    val beginAudioCapture: () -> Unit = {
        pendingCaptureFlow = CaptureFlow.CAPTURE_ONLY
        notificationsAsked = false
        continueCaptureGate(CaptureFlow.CAPTURE_ONLY, false)
    }

    // SAF 폴더 선택
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            vm.setModelFolder(uri)
            LogBus.log("UI", "폴더 지정: $uri")
        }
    }

    // 파일 선택 (로컬 STT)
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            vm.runLocalFileStreaming(uri)
            sttPanelOpen = true
        }
    }

    val liveDotAlpha = rememberLiveDotAlpha()
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(SPalette.BgDeep, SPalette.BgMid, SPalette.BgDeep)))
    ) {
        // v0.9.8: 펼친 설정(도구) 패널은 화면 높이의 일부만 차지하고 세로 스크롤된다.
        // 작은 화면·가로 모드에서도 자막 스타일·최근 시청·재생 옵션·SenseVoice·배속·자막 컨트롤이 잘리지 않는다.
        val settingsScrollState = rememberScrollState()
        val settingsMaxHeight = WebLayoutPolicy.expandedSettingsMaxHeight(maxHeight.value).dp
        LaunchedEffect(webToolsExpanded, sttPanelOpen) {
            if (!webToolsExpanded || sttPanelOpen) settingsScrollState.scrollTo(0)
        }
    Column(modifier = Modifier.fillMaxSize()) {
        val webMode = mode == PlayerMode.WEBVIEW

        // 공용 "더보기" 드롭다운 (로컬 모드 TopAppBar · 웹 모드 초슬림 헤더에서 같은 메뉴를 연다)
        val moreMenuContent: @Composable () -> Unit = {
                    DropdownMenu(
                        expanded = moreMenuOpen,
                        onDismissRequest = { moreMenuOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Whisper: ${whisperModel.model.displayName}") },
                            onClick = { whisperMenuOpen = true; moreMenuOpen = false }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "🎧 오프라인 STT: " + when {
                                        senseVoice.verifying -> "검증 중"
                                        senseVoice.downloading -> "다운로드 ${(senseVoice.progress * 100).toInt()}%"
                                        senseVoice.installed -> "SenseVoice ✓"
                                        else -> "모델 다운로드"
                                    }
                                )
                            },
                            onClick = { senseVoiceDialogOpen = true; moreMenuOpen = false }
                        )
                        DropdownMenuItem(
                            text = { Text(if (adBlockEnabled) "🛡️ 광고차단 ON (누르면 끄기)" else "🛡️ 광고차단 OFF (누르면 켜기)") },
                            onClick = { vm.toggleAdBlock(); moreMenuOpen = false }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (sentenceContextEnabled) "🔗 문맥 이어 번역 ON (누르면 끄기)"
                                    else "🔗 문맥 이어 번역 OFF (누르면 켜기)"
                                )
                            },
                            onClick = { vm.toggleSentenceContext(); moreMenuOpen = false }
                        )
                        // v0.9.8: 자막 표시 모드(원문+번역 → 번역만 → 원문만 순환)
                        DropdownMenuItem(
                            text = { Text("🔤 자막 표시: ${subtitleStyle.normalized().displayMode.label} (누르면 변경)") },
                            onClick = { vm.cycleSubtitleDisplayMode(); moreMenuOpen = false }
                        )
                        DropdownMenuItem(
                            text = { Text("언어: ${modelStatus.language.displayName}") },
                            onClick = { langMenuOpen = true; moreMenuOpen = false }
                        )
                        if (mode == PlayerMode.WEBVIEW) {
                            DropdownMenuItem(
                                text = { Text("↻ 새로고침") },
                                onClick = { webViewRef?.reload(); moreMenuOpen = false }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(if (logPanelOpen) "로그 닫기" else "로그 보기") },
                            onClick = { logPanelOpen = !logPanelOpen; moreMenuOpen = false }
                        )
                        DropdownMenuItem(
                            text = { Text("캐시 목록") },
                            onClick = { cachePanelOpen = true; moreMenuOpen = false }
                        )
                        // ===== v0.9.3: 최근 시청 · 자막 스타일 · 대본 내보내기 · PIP/백오디오 =====
                        DropdownMenuItem(
                            text = { Text("🕘 최근 시청·이어보기 (${watchHistory.size})") },
                            onClick = { recentDialogOpen = true; moreMenuOpen = false }
                        )
                        DropdownMenuItem(
                            text = { Text("🎨 자막 스타일") },
                            onClick = { styleDialogOpen = true; moreMenuOpen = false }
                        )
                        DropdownMenuItem(
                            text = { Text("📄 자막 대본 내보내기 (${transcriptEntries.size}줄)") },
                            onClick = { transcriptDialogOpen = true; moreMenuOpen = false }
                        )
                        DropdownMenuItem(
                            text = { Text(PlaybackFeaturePolicy.pipChipLabel(pipEnabled)) },
                            onClick = { vm.togglePip(); moreMenuOpen = false }
                        )
                        if (pipEnabled) {
                            DropdownMenuItem(
                                text = { Text("🪟 지금 PIP 전환") },
                                onClick = { moreMenuOpen = false; enterPipNow() }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(PlaybackFeaturePolicy.backgroundAudioChipLabel(backgroundAudioEnabled)) },
                            onClick = { vm.toggleBackgroundAudio(); moreMenuOpen = false }
                        )
                        HorizontalDivider()
                        if (mode == PlayerMode.WEBVIEW) {
                            // ===== 웹 모드: 바로가기·URL 복사·북마크·UA·웹 도구 토글은 이 메뉴에서만 펼친다 =====
                            WebUrlUtils.SHORTCUTS.forEach { shortcut ->
                                DropdownMenuItem(
                                    text = { Text("${shortcut.label}  ·  ${shortcut.url.substringAfter("//")}") },
                                    onClick = {
                                        vm.onUrlInputChange(shortcut.url)
                                        vm.navigateToInput()
                                        moreMenuOpen = false
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("📋 URL 복사") },
                                onClick = {
                                    try {
                                        val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText("S-Player URL", urlInput))
                                        showToast("URL 복사됨")
                                    } catch (e: Exception) {
                                        LogBus.log("UI", "URL 복사 실패: ${e.message}")
                                    }
                                    moreMenuOpen = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(if (WebLayoutPolicy.isBookmarked(urlInput, bookmarks.map { it.url })) "⭐ 북마크 해제" else "☆ 북마크 추가") },
                                onClick = {
                                    vm.toggleBookmark(urlInput, "")
                                    moreMenuOpen = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("⭐ 북마크 목록 (${bookmarks.size})") },
                                onClick = { bookmarkPanelOpen = true; moreMenuOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text("📜 방문 기록 (${history.size})") },
                                onClick = { historyPanelOpen = true; moreMenuOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text(if (desktopUA) "🌐 데스크톱 UA (ON)" else "📱 모바일 UA (OFF)") },
                                onClick = { vm.toggleDesktopUA(); moreMenuOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text(if (webToolsExpanded) "▾ 웹 도구 접기 (배속·외부 자막)" else "⚙ 웹 도구 펼치기 (배속·외부 자막)") },
                                onClick = { webToolsExpanded = !webToolsExpanded; moreMenuOpen = false }
                            )
                            if (urlInput.isNotBlank()) {
                                DropdownMenuItem(
                                    text = { Text("📝 URL STT (전체)") },
                                    onClick = { vm.runUrlStt(urlInput); sttPanelOpen = true; moreMenuOpen = false }
                                )
                                DropdownMenuItem(
                                    text = { Text("▶ URL STT (스트리밍)") },
                                    onClick = { vm.runUrlSttStreaming(urlInput); sttPanelOpen = true; moreMenuOpen = false }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("📁 파일 STT") },
                                onClick = { filePicker.launch(arrayOf("audio/*", "video/*")); moreMenuOpen = false }
                            )
                        } else {
                            // v0.8.8: 로컬(무음 자막) 모드 — 대형 도구는 이 메뉴나 상단 ⚙ 로만 펼친다
                            DropdownMenuItem(
                                text = { Text(if (webToolsExpanded) "▾ 도구 접기 (배속·자막)" else "⚙ 도구 펼치기 (배속·자막)") },
                                onClick = { webToolsExpanded = !webToolsExpanded; moreMenuOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text("📁 파일 STT") },
                                onClick = { filePicker.launch(arrayOf("audio/*", "video/*")); moreMenuOpen = false }
                            )
                            if (urlInput.isNotBlank()) {
                                DropdownMenuItem(
                                    text = { Text("📝 URL STT (전체)") },
                                    onClick = { vm.runUrlStt(urlInput); sttPanelOpen = true; moreMenuOpen = false }
                                )
                                DropdownMenuItem(
                                    text = { Text("▶ URL STT (스트리밍)") },
                                    onClick = { vm.runUrlSttStreaming(urlInput); sttPanelOpen = true; moreMenuOpen = false }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("📜 방문 기록") },
                                onClick = { historyPanelOpen = true; moreMenuOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text("⭐ 북마크") },
                                onClick = { bookmarkPanelOpen = true; moreMenuOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text(if (desktopUA) "🌐 데스크톱 UA (ON)" else "📱 모바일 UA (OFF)") },
                                onClick = { vm.toggleDesktopUA(); moreMenuOpen = false }
                            )
                            DropdownMenuItem(
                                text = { Text(if (WebPrefs.isBookmarked(ctx, urlInput)) "⭐ 북마크 제거" else "☆ 북마크 추가") },
                                onClick = {
                                    vm.toggleBookmark(urlInput, "")
                                    moreMenuOpen = false
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(if (captureOn) "캡처 중지" else "캡처 시작") },
                            onClick = {
                                if (captureOn) vm.stopCapture()
                                else beginAudioCapture()
                                moreMenuOpen = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(if (FloatingSubtitleService.isRunning) "플로팅 자막 끄기" else "플로팅 자막 켜기") },
                            onClick = {
                                if (FloatingSubtitleService.isRunning) {
                                    FloatingSubtitleService.stop(ctx)
                                } else if (OverlayPermissionHelper.canDrawOverlays(ctx)) {
                                    FloatingSubtitleService.start(ctx)
                                } else {
                                    pendingCaptureFlow = null
                                    overlayLauncher.launch(OverlayPermissionHelper.buildSettingsIntent(ctx))
                                }
                                moreMenuOpen = false
                            }
                        )
                    }
        }

        if (!webMode) {
        // ===== v0.8.8 로컬(무음 자막) 모드 상단 바 =====
        // 대형 카드·배속 슬라이더·자막 패널은 기본 접힘(⚙/⋮) — 앱바 1줄 + 초슬림 1줄 컨트롤 바만 남겨
        // ExoPlayerBox 영상이 화면의 80% 이상을 차지한다.
        TopAppBar(
            modifier = Modifier.background(Brush.verticalGradient(UiStyle.chromeGradient().map { Color(it) })),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = Color.Transparent,
                titleContentColor = SPalette.TextPrimary,
                navigationIconContentColor = SPalette.TextSecondary,
                actionIconContentColor = SPalette.TextSecondary
            ),
            title = {
                Text(
                    when {
                        sttState.running -> "S-Player STT ${sttState.percent}%"
                        captureOn -> "S-Player ●REC"
                        else -> "S-Player (로컬)"
                    },
                    maxLines = 1
                )
            },
            actions = {
                // v0.8.8: 무음 모드/플레이어에서 언제든 원탭으로 앱 내 웹(WEBVIEW) 복귀
                GradientPillButton(
                    text = WebLayoutPolicy.webReturnLabel(),
                    onClick = { vm.setMode(PlayerMode.WEBVIEW) },
                    modifier = Modifier.padding(end = 4.dp),
                    height = 34.dp,
                    fontSize = 12
                )
                // 도구 펼침(⚙/▾): 히어로·모델 폴더·Whisper 배너·배속 슬라이더·자막 컨트롤 패널
                SlimWebIconButton(
                    label = WebLayoutPolicy.toolsToggleLabel(webToolsExpanded),
                    contentDescription = if (webToolsExpanded) "도구 접기" else "도구 펼치기",
                    onClick = { webToolsExpanded = !webToolsExpanded },
                    active = webToolsExpanded,
                    size = 34.dp,
                    fontSize = 14
                )
                Spacer(Modifier.width(4.dp))
                // 실시간 로그 패널 바로 열기/닫기 (더보기 메뉴에도 있음)
                SlimWebIconButton(
                    label = "🐞",
                    contentDescription = if (logPanelOpen) "로그 닫기" else "로그 보기",
                    onClick = { logPanelOpen = !logPanelOpen },
                    active = logPanelOpen,
                    size = 34.dp,
                    fontSize = 12
                )
                Spacer(Modifier.width(4.dp))
                // 더보기 (파일 STT·URL STT·도구 펼침 등)
                Box {
                    SlimWebIconButton(
                        label = "⋮",
                        contentDescription = "더보기",
                        onClick = { moreMenuOpen = true },
                        size = 34.dp,
                        fontSize = 15
                    )
                    moreMenuContent()
                }
                Spacer(Modifier.width(6.dp))
            }
        )
        // v0.9.11: 상단 크롬 하단 헤어라인 (다크 시네마틱 톤 구분)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(
                    Brush.horizontalGradient(
                        listOf(Color(0x00A5B4FC), Color(0x66A5B4FC), Color(0x2238BDF8), Color(0x00FFFFFF))
                    )
                )
        )

        // ===== v0.8.8 로컬 모드 초슬림 1줄 컨트롤 바(38dp) =====
        // [자막 ON/OFF] [🔇 무음 ON/OFF] [⚡ 배속 순환] [🌐 웹으로] (+ STT 상태)
        if (WebLayoutPolicy.showLocalCompactBar(isLocalMode = !webMode, sttPanelOpen = sttPanelOpen)) {
            LocalCompactControlBar(
                subtitleEnabled = subtitleEnabled,
                onToggleSubtitle = { vm.toggleSubtitle() },
                silentSubtitleMode = silentSubtitleMode,
                onToggleSilent = { vm.toggleSilentSubtitleMode() },
                speed = speed,
                onCycleSpeed = { vm.setSpeed(WebLayoutPolicy.cycleSpeedPreset(speed)) },
                sttRunning = sttState.running,
                sttPercent = sttState.percent,
                sttSegments = sttState.segments.size,
                onOpenStt = { sttPanelOpen = true },
                onBackToWeb = { vm.setMode(PlayerMode.WEBVIEW) },
                onOpenStyle = { styleDialogOpen = true },
                displayMode = subtitleStyle.normalized().displayMode,
                onCycleDisplayMode = { vm.cycleSubtitleDisplayMode() },
                liveStatusText = liveStatusText,
                liveStatusIsError = liveStatusIsError
            )
        }
        } else {
            // ===== v0.8.7 웹 모드 전용 초슬림 상단 웹 바 (헤더 1줄 + 주소/탐색 1줄) =====
            // 히어로 카드·배속 슬라이더·옵션 칩은 기본 접힘 → 웹 화면이 화면의 85% 이상을 차지한다.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(UiStyle.chromeGradient().map { Color(it) }))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(RoundedCornerShape(50))
                            .background(
                                when {
                                    externalLiveOn || sttState.running -> SPalette.LiveGreen
                                    captureOn -> SPalette.LiveRed
                                    videoFound -> SPalette.Amber
                                    else -> SPalette.TextTertiary
                                }
                            )
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            sttState.running -> "S-Player STT ${sttState.percent}%"
                            captureOn -> "S-Player ●REC"
                            videoFound -> "S-Player ● 영상 감지"
                            else -> "S-Player (웹)"
                        },
                        color = SPalette.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    if (externalLiveOn) {
                        Spacer(Modifier.width(6.dp))
                        GlassBadge(
                            text = "LIVE",
                            tint = SPalette.LiveGreen,
                            dotColor = SPalette.LiveGreen,
                            dotAlpha = liveDotAlpha,
                            background = Color(0x4D052E22),
                            borderColor = Color(0x6634D399),
                            fontSize = 9,
                            horizontalPadding = 6.dp,
                            verticalPadding = 1.dp
                        )
                    }
                }
                SlimWebIconButton(
                    label = WebLayoutPolicy.toolsToggleLabel(webToolsExpanded),
                    contentDescription = if (webToolsExpanded) "웹 도구 접기" else "웹 도구 펼치기",
                    onClick = { webToolsExpanded = !webToolsExpanded },
                    active = webToolsExpanded,
                    size = 34.dp,
                    fontSize = 14
                )
                Spacer(Modifier.width(4.dp))
                SlimWebIconButton(
                    label = "🐞",
                    contentDescription = if (logPanelOpen) "로그 닫기" else "로그 보기",
                    onClick = { logPanelOpen = !logPanelOpen },
                    active = logPanelOpen,
                    size = 34.dp,
                    fontSize = 12
                )
                Spacer(Modifier.width(4.dp))
                Box {
                    SlimWebIconButton(
                        label = "⋮",
                        contentDescription = "더보기",
                        onClick = { moreMenuOpen = true },
                        size = 34.dp,
                        fontSize = 15
                    )
                    moreMenuContent()
                }
            }

            if (WebLayoutPolicy.showSlimAddressBar(isWebMode = webMode, sttPanelOpen = sttPanelOpen)) {
                val bookmarked = WebLayoutPolicy.isBookmarked(urlInput, bookmarks.map { it.url })
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SlimWebIconButton(
                        label = "◀",
                        contentDescription = "뒤로",
                        onClick = { webViewRef?.let { wv -> if (wv.canGoBack()) wv.goBack() } },
                        enabled = webCanGoBack,
                        size = 34.dp,
                        fontSize = 12
                    )
                    SlimWebIconButton(
                        label = "▶",
                        contentDescription = "앞으로",
                        onClick = { webViewRef?.let { wv -> if (wv.canGoForward()) wv.goForward() } },
                        enabled = webCanGoForward,
                        size = 34.dp,
                        fontSize = 12
                    )
                    SlimAddressField(
                        value = urlInput,
                        onValueChange = { vm.onUrlInputChange(it) },
                        onGo = { vm.navigateToInput() },
                        showVideoStatusDot = WebLayoutPolicy.showVideoStatusDot(webMode, videoFound, sttState.running),
                        modifier = Modifier.weight(1f)
                    )
                    SlimWebIconButton(
                        label = "↻",
                        contentDescription = "새로고침",
                        onClick = { webViewRef?.reload() },
                        size = 34.dp,
                        fontSize = 14
                    )
                    SlimWebIconButton(
                        label = WebLayoutPolicy.bookmarkStarSymbol(bookmarked),
                        contentDescription = if (bookmarked) "북마크 해제" else "북마크 추가",
                        onClick = {
                            if (urlInput.isNotBlank()) {
                                vm.toggleBookmark(urlInput, "")
                                showToast(if (bookmarked) "북마크 해제" else "북마크 추가")
                            }
                        },
                        tint = if (bookmarked) SPalette.Amber else SPalette.TextSecondary,
                        active = bookmarked,
                        size = 34.dp,
                        fontSize = 14
                    )
                    // v0.9.5: 광고 차단 ON/OFF 원탭 토글
                    SlimWebIconButton(
                        label = "🛡️",
                        contentDescription = if (adBlockEnabled) "광고 차단 끄기" else "광고 차단 켜기",
                        onClick = {
                            val next = !adBlockEnabled
                            vm.setAdBlockEnabled(next)
                            showToast("광고차단 ${if (next) "ON" else "OFF"}")
                        },
                        tint = if (adBlockEnabled) SPalette.LiveGreen else SPalette.TextTertiary,
                        active = adBlockEnabled,
                        size = 34.dp,
                        fontSize = 12
                    )
                    SlimWebIconButton(
                        label = if (externalLiveOn) "●" else "🎙️",
                        contentDescription = if (externalLiveOn) "이 화면 실시간 자막 중지" else "이 화면 실시간 자막",
                        onClick = { if (externalLiveOn) vm.stopCapture() else beginExternalLive() },
                        tint = if (externalLiveOn) SPalette.LiveGreen else SPalette.TextSecondary,
                        active = externalLiveOn,
                        size = 34.dp,
                        fontSize = 13
                    )
                }
                // v0.9.11: 상단 웹 크롬 하단 헤어라인
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color(0x00A5B4FC), Color(0x55A5B4FC), Color(0x2238BDF8), Color(0x00FFFFFF))
                            )
                        )
                )
            }
        }


        // Whisper 모델 서브메뉴
        DropdownMenu(
            expanded = whisperMenuOpen,
            onDismissRequest = { whisperMenuOpen = false }
        ) {
            WhisperModel.values().forEach { m ->
                val installed = remember(m) {
                    m.isCloud || WhisperModelDownloader.isInstalled(ctx, m)
                }
                DropdownMenuItem(
                    text = { Text("${m.displayName} (${m.sizeMb}MB)${if (installed) " ✓" else ""}") },
                    onClick = { vm.selectWhisperModel(m); whisperMenuOpen = false }
                )
            }
        }

        // 언어 서브메뉴
        DropdownMenu(
            expanded = langMenuOpen,
            onDismissRequest = { langMenuOpen = false }
        ) {
            SttLanguage.values().forEach { lang ->
                DropdownMenuItem(
                    text = { Text("${lang.displayName} (${lang.approxMb}MB)") },
                    onClick = { vm.selectLanguage(lang); langMenuOpen = false }
                )
            }
        }

        // (v0.8.7) 미디어 스트림 감지 안내는 레이아웃을 밀지 않는 1줄 플로팅 캡슐 배너로 이동 (Box 내부)
        // STT 진행률 (실행 중) — v0.8.8: 로컬 모드 기본 화면에서는 숨기고(제목줄 STT % 표시) 도구 펼침 시에만 노출
        AnimatedVisibility(
            visible = sttState.running && (webMode || WebLayoutPolicy.showExpandedControls(webMode, webToolsExpanded, sttPanelOpen))
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                LinearProgressIndicator(
                    progress = { sttState.percent / 100f },
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)),
                    color = SPalette.IndigoLight,
                    trackColor = Color(0x333B4A78)
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "[${sttState.stage}] ${sttState.message}",
                    fontSize = 11.sp,
                    color = SPalette.TextSecondary
                )
            }
        }

        // ===== v0.9.8: 펼침 설정(도구) 패널 전체를 세로 스크롤 컨테이너로 묶는다 =====
        // 히어로(외부 자막) · 자막 스타일 · 최근 시청 · 재생 옵션 · Whisper/SenseVoice · 웹 탐색 칩 · 배속 · 자막 컨트롤
        if (WebLayoutPolicy.showExpandedControls(webMode, webToolsExpanded, sttPanelOpen)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = settingsMaxHeight)
                .verticalScroll(settingsScrollState)
        ) {
        // ===== 외부 브라우저/앱 실시간 자막 바로 시작 (그라디언트 히어로 패널) =====
        // 웹 모드에서는 기본 숨김 — 상단 ⚙(또는 ⋮) 웹 도구 펼침 시에만 크게 표시
        SPlayerPanel(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            shape = RoundedCornerShape(22.dp),
            gradient = SPalette.HeroGradient,
            borderColors = listOf(Color(0x66A5B4FC), Color(0x2638BDF8)),
            elevation = 14.dp,
            spotColor = SPalette.Indigo,
            contentPadding = PaddingValues(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "🌐 외부 브라우저/앱 실시간 자막",
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = SPalette.TextPrimary,
                    maxLines = 2,
                    modifier = Modifier.weight(1f)
                )
                if (externalLiveOn) {
                    PulseStatusBadge(text = "LIVE", tint = SPalette.LiveGreen, fontSize = 11)
                } else {
                    GlassBadge(
                        text = "대기",
                        tint = SPalette.TextTertiary,
                        background = Color(0x33000000),
                        borderColor = Color(0x33A5B4FC),
                        fontSize = 10
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "크롬·유튜브·OTT 등을 켜 둔 채 버튼 한 번만 누르면 다른 앱 위에 실시간 번역 자막을 띄웁니다.",
                style = MaterialTheme.typography.bodySmall,
                color = SPalette.TextSecondary
            )

            if (externalLiveOn) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassBadge(
                        text = "🌐 ${sourceLang.displayName}",
                        tint = Color(0xFFE0F2FE),
                        background = Color(0x4020A6D6),
                        borderColor = Color(0x5538BDF8),
                        fontSize = 11
                    )
                    val speedText = UiStyle.correctionCapsuleText(speedCorrection)
                    val speedActive = SpeedCorrection.isActive(speedCorrection)
                    GlassBadge(
                        text = "⚡ $speedText",
                        tint = if (speedActive) Color(0xFFFDE68A) else SPalette.TextSecondary,
                        background = if (speedActive) Color(0x40F59E0B) else Color(0x33000000),
                        borderColor = if (speedActive) Color(0x66FBBF24) else Color(0x33A5B4FC),
                        fontSize = 11
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            PanelSectionLabel("인식 언어")
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    SttSourceLang.AUTO,
                    SttSourceLang.ENGLISH,
                    SttSourceLang.CHINESE,
                    SttSourceLang.JAPANESE
                ).forEach { lang ->
                    GlassSelectChip(
                        selected = sourceLang == lang,
                        onClick = { vm.setSourceLang(lang) },
                        label = lang.displayName.replace(" 감지", ""),
                        fontSize = 11
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            PanelSectionLabel("배속 보정 — 외부 영상 배속을 1.0x로 되돌림")
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SpeedCorrection.PRESETS.forEach { preset ->
                    val selected = kotlin.math.abs(speedCorrection - preset) < 0.01f
                    GlassSelectChip(
                        selected = selected,
                        onClick = { vm.setSpeedCorrection(preset) },
                        label = if (preset <= 1.0f) "1.0x" else "${SpeedCorrection.label(preset)} 보정",
                        fontSize = 11
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            GradientPillButton(
                text = if (externalLiveOn) "● 외부 실시간 자막 실행 중 · 다시 시작"
                else "▶ 외부 브라우저/앱 실시간 자막 바로 시작",
                onClick = { beginExternalLive() },
                modifier = Modifier.fillMaxWidth(),
                fontSize = 13,
                height = 48.dp
            )
            if (externalLiveOn) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "● 실행 중 · 자막 창이 다른 앱 위에 떠 있습니다",
                        fontSize = 11.sp,
                        color = SPalette.TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(6.dp))
                    GhostPillButton(
                        text = "로그",
                        onClick = { logPanelOpen = true },
                        height = 30.dp,
                        fontSize = 11
                    )
                    Spacer(Modifier.width(6.dp))
                    GhostPillButton(
                        text = "중지",
                        onClick = { vm.stopCapture() },
                        tint = Color(0xFFFCA5A5),
                        height = 30.dp,
                        fontSize = 11
                    )
                }
            }
        }

        // ===== v0.9.3 신규 도구 카드: 자막 스타일 · 최근 시청 이어보기 · 재생 옵션 =====
        if (WebLayoutPolicy.showExpandedControls(webMode, webToolsExpanded, sttPanelOpen)) {
            SubtitleStyleCard(
                style = subtitleStyle,
                sentenceContextEnabled = sentenceContextEnabled,
                onFontScale = { vm.setSubtitleFontScale(it) },
                onCycleFontScale = { vm.cycleSubtitleFontScale() },
                onBackgroundOpacity = { vm.setSubtitleBackgroundOpacity(it) },
                onCycleBackground = { vm.cycleSubtitleBackgroundOpacity() },
                onCyclePosition = { vm.cycleSubtitlePosition() },
                onCycleMaxLines = { vm.cycleSubtitleMaxLines() },
                onCycleDisplayMode = { vm.cycleSubtitleDisplayMode() },
                onApplyPreset = { vm.applySubtitlePreset(it) },
                onToggleSentenceContext = { vm.toggleSentenceContext() },
                onReset = { vm.resetSubtitleStyle() },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            )
            // v0.9.9: 번역 방식 선택 칩(하이브리드/온라인/로컬) + ML Kit 모델 상태 한 줄
            TranslationModeCard(
                mode = translationMode,
                sourceLangCode = sourceLang.code,
                onSelect = { vm.setTranslationMode(it) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            )
            RecentWatchCard(
                history = watchHistory,
                onPlay = { entry -> vm.playWatchEntry(entry, restart = false) },
                onRestart = { entry -> vm.playWatchEntry(entry, restart = true) },
                onRemove = { entry -> vm.removeWatchEntry(entry.url) },
                onClear = { vm.clearWatchHistory() },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            )
            PlaybackOptionsCard(
                pipEnabled = pipEnabled,
                backgroundAudioEnabled = backgroundAudioEnabled,
                onTogglePip = { vm.togglePip() },
                onToggleBackgroundAudio = { vm.toggleBackgroundAudio() },
                onEnterPipNow = { enterPipNow() },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        // ===== 모델 저장 폴더 미지정 안내 (v0.8.8: 로컬 모드도 기본 숨김 — ⚙/⋮ 펼침 시에만) =====
        // v0.9.1: 기본 모델 Groq Large-v3(클라우드)는 로컬 저장 폴더가 필요 없으므로
        // 로컬 모델을 선택했을 때만 폴더 지정 안내를 띄운다.
        if (!whisperModel.model.isCloud && !modelFolderReady && WebLayoutPolicy.showExpandedControls(webMode, webToolsExpanded, sttPanelOpen)) {
            SPlayerPanel(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                gradient = listOf(Color(0xFF2A2113), Color(0xFF14100B)),
                borderColors = listOf(Color(0x66FBBF24), Color(0x1FFBBF24)),
                elevation = 8.dp,
                spotColor = SPalette.Amber
            ) {
                Text(
                    "모델 저장 폴더를 선택하세요",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = SPalette.TextPrimary
                )
                Text(
                    "Download/SPlayer 폴더 권장 (PC에서 접근 가능)",
                    style = MaterialTheme.typography.bodySmall,
                    color = SPalette.TextSecondary
                )
                Spacer(Modifier.height(8.dp))
                GradientPillButton(
                    text = "📂 폴더 선택",
                    onClick = { folderPicker.launch(null) },
                    height = 40.dp,
                    fontSize = 12
                )
            }
        }

        // ===== Whisper 모델 미설치 배너 (클라우드는 스킵 · v0.8.8: 기본 숨김 — ⚙/⋮ 펼침 시에만) =====
        if (!whisperModel.model.isCloud && modelFolderReady && !whisperModel.installed &&
            WebLayoutPolicy.showExpandedControls(webMode, webToolsExpanded, sttPanelOpen)
        ) {
            SPlayerPanel(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                contentPadding = PaddingValues(13.dp)
            ) {
                Text(
                    "Whisper ${whisperModel.model.displayName} 모델 (${whisperModel.model.sizeMb}MB)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = SPalette.TextPrimary
                )
                Text(
                    whisperModel.model.description + if (whisperModel.model.recommended) " ⭐ 권장" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = SPalette.TextSecondary
                )
                Text(
                    "저장 위치: $modelFolderName",
                    style = MaterialTheme.typography.labelSmall,
                    color = SPalette.TextTertiary
                )
                Spacer(Modifier.height(8.dp))
                if (whisperModel.downloading) {
                    LinearProgressIndicator(
                        progress = { whisperModel.progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = SPalette.IndigoLight,
                        trackColor = Color(0x333B4A78)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text("다운로드 ${(whisperModel.progress * 100).toInt()}%", color = SPalette.TextSecondary, fontSize = 11.sp)
                } else {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GradientPillButton(
                            text = "다운로드",
                            onClick = { vm.downloadWhisperModel() },
                            height = 38.dp,
                            fontSize = 12
                        )
                        GhostPillButton(
                            text = "폴더 변경",
                            onClick = { folderPicker.launch(null) },
                            height = 34.dp,
                            fontSize = 11
                        )
                        whisperModel.error?.let {
                            Text(it, color = Color(0xFFFCA5A5), fontSize = 10.sp)
                        }
                    }
                }
            }
        }

        // ===== v0.9.5: SenseVoice 오프라인 STT + Silero VAD 카드 (펼침 도구에서만) =====
        if (WebLayoutPolicy.showExpandedControls(webMode, webToolsExpanded, sttPanelOpen)) {
            SenseVoiceCard(
                status = senseVoice,
                onSelectAuto = { vm.setSttEngineMode(SttEngineMode.AUTO) },
                onSelectOffline = { vm.setSttEngineMode(SttEngineMode.OFFLINE) },
                onDownload = { vm.downloadSenseVoiceModel() },
                onCancel = { vm.cancelSenseVoiceDownload() },
                onVerify = { vm.verifySenseVoiceModel() },
                onDelete = { vm.deleteSenseVoiceModel() },
                onOpenDialog = { senseVoiceDialogOpen = true },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }

        // ===== 웹 도구 펼침 시: 탐색 칩·바로가기 칩 (기본 접힘, ⚙ / ⋮ 로만 펼침) =====
        if (webMode && webToolsExpanded && !sttPanelOpen) {
            // ===== 웹 탐색 바: 뒤로 / 앞으로 / 새로고침 / 데스크톱 모드 / URL 복사 =====
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassSelectChip(
                    selected = webCanGoBack,
                    onClick = { webViewRef?.let { wv -> if (wv.canGoBack()) wv.goBack() } },
                    label = "◀ 뒤로",
                    fontSize = 11,
                    height = 30.dp
                )
                GlassSelectChip(
                    selected = webCanGoForward,
                    onClick = { webViewRef?.let { wv -> if (wv.canGoForward()) wv.goForward() } },
                    label = "앞으로 ▶",
                    fontSize = 11,
                    height = 30.dp
                )
                GlassSelectChip(
                    selected = false,
                    onClick = { webViewRef?.reload() },
                    label = "↻ 새로고침",
                    fontSize = 11,
                    height = 30.dp
                )
                GlassSelectChip(
                    selected = desktopUA,
                    onClick = { vm.toggleDesktopUA() },
                    label = if (desktopUA) "🖥 데스크톱 ON" else "📱 모바일",
                    fontSize = 11,
                    height = 30.dp
                )
                // v0.9.5: 광고 차단 ON/OFF 칩
                GlassSelectChip(
                    selected = adBlockEnabled,
                    onClick = { vm.toggleAdBlock() },
                    label = if (adBlockEnabled) "🛡️ 광고차단 ON" else "🛡️ 광고차단 OFF",
                    fontSize = 11,
                    height = 30.dp
                )
                // v0.9.6: 문맥 이어 번역 ON/OFF 칩
                GlassSelectChip(
                    selected = sentenceContextEnabled,
                    onClick = { vm.toggleSentenceContext() },
                    label = if (sentenceContextEnabled) "🔗 문맥이어 ON" else "🔗 문맥이어 OFF",
                    fontSize = 11,
                    height = 30.dp
                )
                GlassSelectChip(
                    selected = false,
                    onClick = {
                        try {
                            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("S-Player URL", urlInput))
                            showToast("URL 복사됨")
                        } catch (e: Exception) {
                            LogBus.log("UI", "URL 복사 실패: ${e.message}")
                        }
                    },
                    label = "📋 URL 복사",
                    fontSize = 11,
                    height = 30.dp
                )
                // 🎙️ 앱 내 웹에서 원탭 실시간 자막 (기존 권한 게이트 beginExternalLive 경유)
                GlassSelectChip(
                    selected = externalLiveOn,
                    onClick = { if (externalLiveOn) vm.stopCapture() else beginExternalLive() },
                    label = if (externalLiveOn) "● 이 화면 자막 LIVE" else "🎙️ 이 화면 자막",
                    fontSize = 11,
                    height = 30.dp
                )
                // v0.9.3: PIP · 백그라운드 오디오 · 자막 스타일 빠른 설정
                GlassSelectChip(
                    selected = pipEnabled,
                    onClick = { vm.togglePip() },
                    label = PlaybackFeaturePolicy.pipChipLabel(pipEnabled),
                    fontSize = 11,
                    height = 30.dp
                )
                GlassSelectChip(
                    selected = backgroundAudioEnabled,
                    onClick = { vm.toggleBackgroundAudio() },
                    label = PlaybackFeaturePolicy.backgroundAudioChipLabel(backgroundAudioEnabled),
                    fontSize = 11,
                    height = 30.dp
                )
                // v0.9.8: 자막 표시 모드 빠른 순환(원문+번역 → 번역만 → 원문만)
                GlassSelectChip(
                    selected = subtitleStyle.normalized().displayMode == SubtitleDisplayMode.DUAL,
                    onClick = { vm.cycleSubtitleDisplayMode() },
                    label = "🔤 ${subtitleStyle.normalized().displayMode.label}",
                    fontSize = 11,
                    height = 30.dp
                )
                GlassSelectChip(
                    selected = false,
                    onClick = { styleDialogOpen = true },
                    label = "🎨 자막 스타일",
                    fontSize = 11,
                    height = 30.dp
                )
                GlassSelectChip(
                    selected = false,
                    onClick = { recentDialogOpen = true },
                    label = "🕘 최근 시청 (${watchHistory.size})",
                    fontSize = 11,
                    height = 30.dp
                )
            }

            // ===== 자주 가는 사이트 원탭 바로가기 칩 =====
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("바로가기", fontSize = 10.sp, color = SPalette.TextTertiary)
                WebUrlUtils.SHORTCUTS.forEach { shortcut ->
                    GlassSelectChip(
                        selected = false,
                        onClick = {
                            vm.onUrlInputChange(shortcut.url)
                            vm.navigateToInput()
                        },
                        label = shortcut.label,
                        fontSize = 10,
                        height = 28.dp
                    )
                }
                if (externalLiveOn) {
                    Text(
                        "● 이 화면 자막 실행 중 · 플로팅 자막창이 위에 떠 있습니다",
                        fontSize = 10.sp,
                        color = SPalette.LiveGreen
                    )
                }
            }
        }

        // 배속 슬라이더 (웹·로컬 모두 기본 숨김 — ⚙ 도구 펼침 + STT 패널 닫힘 시에만 표시)
        if (WebLayoutPolicy.showExpandedControls(webMode, webToolsExpanded, sttPanelOpen)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("%.2fx".format(speed), style = MaterialTheme.typography.labelMedium, color = SPalette.TextSecondary)
            Slider(
                value = speed,
                onValueChange = { vm.setSpeed(it) },
                valueRange = 0.25f..4.0f,
                steps = 14,
                colors = SliderDefaults.colors(
                    thumbColor = SPalette.IndigoLight,
                    activeTrackColor = SPalette.Indigo,
                    inactiveTrackColor = Color(0x333B4A78)
                ),
                modifier = Modifier.weight(1f)
            )
            Text("4x", style = MaterialTheme.typography.labelMedium, color = SPalette.TextSecondary)
        }

        }

        // ===== 자막 컨트롤 (플레이어 모드 + 도구 펼침 시에만. 기본 화면은 초슬림 1줄 컨트롤 바가 대신한다) =====
        if (mode == PlayerMode.LOCAL && WebLayoutPolicy.showExpandedControls(webMode, webToolsExpanded, sttPanelOpen)) {
            SPlayerPanel(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                contentPadding = PaddingValues(10.dp),
                elevation = 8.dp
            ) {
                // 자막 크기 슬라이더
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("자막", fontSize = 11.sp, color = SPalette.TextSecondary, modifier = Modifier.width(28.dp))
                    Slider(
                        value = subtitleSize,
                        onValueChange = { vm.setSubtitleSize(it) },
                        valueRange = 0.03f..0.12f,
                        colors = SliderDefaults.colors(
                            thumbColor = SPalette.IndigoLight,
                            activeTrackColor = SPalette.Indigo,
                            inactiveTrackColor = Color(0x333B4A78)
                        ),
                        modifier = Modifier.weight(1f).height(28.dp)
                    )
                    Text("크기", fontSize = 9.sp, color = SPalette.TextTertiary, modifier = Modifier.padding(start = 4.dp))
                }

                // 자막 ON/OFF + 배속 프리셋
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // 자막 토글
                    GlassSelectChip(
                        selected = subtitleEnabled,
                        onClick = { vm.toggleSubtitle() },
                        label = if (subtitleEnabled) "자막 ON" else "자막 OFF",
                        fontSize = 10,
                        height = 30.dp
                    )
                    Spacer(Modifier.width(6.dp))

                    // 배속 프리셋 (가로 스크롤로 잘림 방지)
                    Row(
                        modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(0.5f, 1.0f, 1.5f, 2.0f, 3.0f, 4.0f).forEach { preset ->
                            val selected = kotlin.math.abs(speed - preset) < 0.05f
                            GlassSelectChip(
                                selected = selected,
                                onClick = { vm.setSpeed(preset) },
                                label = "${preset}x",
                                fontSize = 10,
                                height = 28.dp
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                // 무음 자막 모드: 스피커 소리(플레이어 볼륨)만 끄고 스트림 원음 STT 자막 표시
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    GlassSelectChip(
                        selected = silentSubtitleMode,
                        onClick = { vm.toggleSilentSubtitleMode() },
                        label = if (silentSubtitleMode) "🔇 무음 자막 모드 ON" else "🔇 무음 자막 모드",
                        fontSize = 10,
                        height = 30.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (silentSubtitleMode) "스피커 소리 끄고 자막만 표시 (볼륨 0 OK)"
                        else "볼륨 0에서도 스트림 자막 보기",
                        fontSize = 9.sp,
                        color = SPalette.TextTertiary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        } // v0.9.8 설정 스크롤 Column 끝
        } // if (showExpandedControls) 끝

        // 본문 영역
        // 현재 재생 시간에 맞는 자막 (오버레이용)
        // 재생 위치가 100ms 마다 갱신되어도 실제 자막이 바뀔 때만 리컴포지션되도록 derivedStateOf 를 쓴다.
        val cueResult by remember(subtitleTrack, subtitleOffset, speed) {
            derivedStateOf {
                SpeedSubtitleHelper.findActiveCue(
                    track = subtitleTrack,
                    positionMs = playbackPositionState.value,
                    offsetSec = subtitleOffset,
                    playbackSpeed = speed,
                    speedAdaptive = true
                )
            }
        }
        val currentLiveCue = cueResult.current
        val nextLiveCue = cueResult.nextPreview

        LaunchedEffect(currentLiveCue, nextLiveCue, speed) {
            if (FloatingSubtitleService.isRunning && currentLiveCue != null) {
                FloatingSubtitleService.updateCue(
                    original = currentLiveCue.original,
                    translated = currentLiveCue.translated,
                    nextPreview = nextLiveCue?.translated?.ifBlank { nextLiveCue.original },
                    playbackSpeed = speed,
                    isFinal = true,
                    replacesPrevious = currentLiveCue.mergedFromPrevious
                )
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (sttPanelOpen) {
                // STT 결과 패널
                Column(modifier = Modifier.fillMaxSize().background(Color(0xFF0B1126))) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // 왼쪽 정보/액션 묶음은 가로 스크롤로 줄이고, 닫기 버튼은 오른쪽에 항상 고정한다.
                        Row(
                            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("STT 결과 (${sttState.segments.size})", color = Color.White, fontSize = 13.sp, maxLines = 1)
                            // === 엔진 뱃지 ===
                            sttState.engine?.let { eng ->
                                Spacer(Modifier.width(6.dp))
                                val (label, color) = when (eng) {
                                    "textra" -> "NICT" to Color(0xFF7CB9E8)
                                    "google" -> "Google" to Color(0xFFF4B400)
                                    "cache" -> "캐시" to Color(0xFF9E9E9E)
                                    "original" -> "원문" to Color(0xFF9E9E9E)
                                    else -> eng to Color(0xFF9E9E9E)
                                }
                                Box(
                                    modifier = Modifier
                                        .background(color.copy(alpha = 0.3f), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(label, color = Color.White, fontSize = 10.sp)
                                }
                            }
                            Spacer(Modifier.width(4.dp))

                            // 언어 선택 드롭다운
                            Box {
                                TextButton(onClick = { sourceLangMenuOpen = true }) {
                                    val label = if (sourceLang == SttSourceLang.AUTO && detectedLang != null) {
                                        "자동($detectedLang)"
                                    } else {
                                        sourceLang.displayName
                                    }
                                    Text(label, fontSize = 11.sp, color = Color(0xFFB0D0FF))
                                }
                                DropdownMenu(
                                    expanded = sourceLangMenuOpen,
                                    onDismissRequest = { sourceLangMenuOpen = false }
                                ) {
                                    SttSourceLang.values().forEach { lang ->
                                        DropdownMenuItem(
                                            text = { Text("${lang.displayName} (${lang.code})") },
                                            onClick = {
                                                vm.setSourceLang(lang)
                                                sourceLangMenuOpen = false
                                            }
                                        )
                                    }
                                }
                            }

                            if (sttState.running || sttState.segments.isNotEmpty() || transcriptEntries.isNotEmpty()) {
                                Spacer(Modifier.width(4.dp))
                                CapsuleTextButton("📄 대본", onClick = { transcriptDialogOpen = true }, tint = SPalette.Mint)
                            }
                            if (!sttState.running && sttState.srtPath != null) {
                                Spacer(Modifier.width(4.dp))
                                CapsuleTextButton("공유", onClick = {
                                    val f = java.io.File(sttState.srtPath!!)
                                    if (f.exists()) {
                                        try {
                                            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                                type = "application/x-subrip"
                                                putExtra(
                                                    android.content.Intent.EXTRA_STREAM,
                                                    androidx.core.content.FileProvider.getUriForFile(
                                                        ctx,
                                                        "${ctx.packageName}.fileprovider",
                                                        f
                                                    )
                                                )
                                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            ctx.startActivity(android.content.Intent.createChooser(intent, "자막 공유"))
                                        } catch (e: Exception) {
                                            LogBus.log("UI", "공유 실패: ${e.message}")
                                        }
                                    }
                                })
                                Spacer(Modifier.width(4.dp))
                                CapsuleTextButton("▶ 재생", onClick = {
                                    vm.playLastStream()
                                    sttPanelOpen = false
                                }, tint = SPalette.TextPrimary)
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        CapsuleTextButton("✕", onClick = { vm.clearStt(); sttPanelOpen = false }, tint = SPalette.TextSecondary)
                        Spacer(Modifier.width(6.dp))
                        // v0.8.8: 영상으로 돌아가는 닫기 버튼 (항상 고정·눈에 띄게)
                        GradientPillButton(
                            text = WebLayoutPolicy.sttPanelCloseLabel(),
                            onClick = { sttPanelOpen = false },
                            height = 30.dp,
                            fontSize = 11
                        )
                    }
                    LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                        items(sttState.segments) { seg ->
                            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                                Text("[${seg.startMs / 1000}s - ${seg.endMs / 1000}s]", color = Color.Gray, fontSize = 10.sp)
                                if (seg.original.isNotBlank()) {
                                    Text(seg.original, color = Color(0xFFB0D0FF), fontSize = 12.sp)
                                }
                                Text(seg.translated, color = Color.White, fontSize = 14.sp)
                            }
                            HorizontalDivider(color = Color(0xFF333333))
                        }
                    }
                }
            } else {
                when (mode) {
                    PlayerMode.LOCAL -> {
                        // v0.9.1: 비어 있거나 유효하지 않은 URL 은 ExoPlayerBox 로 넘기지 않고 안전 안내를 보여준다.
                        val safeVideoUrl = videoUrl.trim()
                        val safeAudioUrl = audioTrackUrl?.trim()?.takeIf {
                            it.isNotEmpty() && it != safeVideoUrl && MediaUrlUtils.isValidPlaybackUrl(it)
                        }
                        if (MediaUrlUtils.isValidPlaybackUrl(safeVideoUrl)) {
                            ExoPlayerBox(
                                url = safeVideoUrl,
                                speed = speed,
                                audioUrl = safeAudioUrl,
                                requestContext = streamRequestContext,
                                subtitleFile = sttState.srtPath?.let { java.io.File(it) },
                                subtitleSizeFraction = subtitleSize,
                                subtitleEnabled = subtitleEnabled,
                                subtitleOffsetSec = subtitleOffset,
                                onPlaybackPosition = { vm.updatePlaybackPosition(it) },
                                useExternalSubtitle = streamingStt || subtitleTrack.isNotEmpty(),
                                muted = silentSubtitleMode,
                                livePcmEnabled = pcmLiveEnabled && subtitleEnabled,
                                liveStatusText = liveStatusText,
                                liveStatusIsError = liveStatusIsError,
                                onPcmSamples16k = { samples, length -> vm.onPcmSamples16k(samples, length) },
                                onPcmCaptureActive = { active -> vm.onPcmCaptureState(active) },
                                startPositionMs = resumeStartPositionMs,
                                restartToken = playRestartToken,
                                keepAudioInBackground = backgroundAudioEnabled,
                                subtitleStyle = subtitleStyle,
                                onDuration = { vm.onDurationChanged(it) },
                                onSavePosition = { pos, dur -> vm.saveCurrentPlaybackPosition(safeVideoUrl, pos, dur) },
                                onSeek = { vm.onPlaybackSeek() },
                                onOpenLog = { logPanelOpen = true },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "재생할 스트림 주소가 없습니다",
                                    color = SPalette.TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                    PlayerMode.WEBVIEW -> WebViewBox(
                        loadUrl = loadUrl,
                        speed = speed,
                        desktopUA = desktopUA,
                        reloadKey = webViewReloadKey,
                        onCaption = { text ->
                            vm.updateSubtitle(SubtitleCue(original = text, translated = "[번역] $text"))
                        },
                        onAudioChunk = { vm.onAudioChunk(it) },
                        onVideoFound = { vm.setVideoFound(it) },
                        onUrlChanged = {
                            vm.onWebViewUrlChanged(it)
                            vm.addHistory(it, "")
                        },
                        onLog = { vm.onJsLog(it) },
                        onWebViewReady = { webViewRef = it },
                        onMediaUrl = { url, pageUrl, ua -> vm.onMediaUrlDetected(url, pageUrl, ua) },
                        adBlockEnabled = adBlockEnabled,
                        onNavStateChanged = { canBack, canForward ->
                            webCanGoBack = canBack
                            webCanGoForward = canForward
                        },
                        keepAudioInBackground = backgroundAudioEnabled,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // ===== 라이브 자막 오버레이 (재생 중 실시간 자막) — v0.9.3 스타일 적용 =====
                // 타임라인 자막이 준비돼 있으면 그 자막으로, 없으면 실시간 엔진 자막 큐를 한 겹만 그린다.
                if (subtitleEnabled && currentLiveCue != null) {
                    SubtitleOverlay(
                        cue = SubtitleCue(
                            original = currentLiveCue.original,
                            translated = currentLiveCue.translated,
                            isFinal = true
                        ),
                        style = subtitleStyle,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    SubtitleOverlay(cue = subtitle, style = subtitleStyle, modifier = Modifier.fillMaxSize())
                }

                // ===== v0.9.3: 이어보기 중 배너 (저장 위치에서 재생 중일 때) =====
                if (mode == PlayerMode.LOCAL && resumeBannerMs > 0L && !sttPanelOpen) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 46.dp)
                            .shadow(8.dp, RoundedCornerShape(50), clip = false, ambientColor = Color.Black, spotColor = SPalette.Sky)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xD90B1126))
                            .border(1.dp, Color(0x6638BDF8), RoundedCornerShape(50))
                            .padding(start = 12.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            UiStyle.resumeBadgeText(resumeBannerMs),
                            color = Color(0xFFE0F2FE),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Spacer(Modifier.width(6.dp))
                        CapsuleTextButton("처음부터", onClick = { vm.restartCurrentPlayback() }, tint = SPalette.Amber)
                    }
                }

                // ===== v0.8.7: 미디어 스트림 감지 — 레이아웃을 밀지 않는 1줄 플로팅 캡슐 배너 =====
                if (WebLayoutPolicy.showMediaCapsule(webMode, detectedMediaUrl, sttPanelOpen)) {
                    val mediaUrl = detectedMediaUrl!!
                    MediaCapsuleBanner(
                        onSilent = {
                            try { vm.playMediaInApp(mediaUrl, silent = true) }
                            catch (t: Throwable) { LogBus.log("UI", "무음 자막 클릭 처리 예외: ${t.message}") }
                        },
                        onPlay = {
                            try { vm.playMediaInApp(mediaUrl, silent = false) }
                            catch (t: Throwable) { LogBus.log("UI", "재생 클릭 처리 예외: ${t.message}") }
                        },
                        onDismiss = { vm.clearDetectedMediaUrl() },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                    )
                }
            }
        }

        // STT 미니바 (웹 모드 전용 — v0.8.8 로컬 모드는 초슬림 컨트롤 바의 STT 칩으로 표시해 영상 영역을 침범하지 않는다)
        if (webMode && (sttState.running || sttState.segments.isNotEmpty()) && !sttPanelOpen) {
            SPlayerPanel(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                contentPadding = PaddingValues(10.dp),
                elevation = 8.dp
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("[${sttState.stage}]", fontSize = 11.sp, color = SPalette.TextSecondary)
                            sttState.engine?.let { eng ->
                                Spacer(Modifier.width(4.dp))
                                val label = when (eng) {
                                    "textra" -> "NICT"
                                    "google" -> "Google"
                                    "cache" -> "캐시"
                                    "original" -> "원문"
                                    else -> eng
                                }
                                val c = when (eng) {
                                    "textra" -> Color(0xFF7CB9E8)
                                    "google" -> Color(0xFFF4B400)
                                    else -> Color(0xFFA8B6D4)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(c.copy(alpha = 0.25f))
                                        .padding(horizontal = 6.dp, vertical = 1.dp)
                                ) {
                                    Text(label, color = Color.White, fontSize = 9.sp)
                                }
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(sttState.message, fontSize = 11.sp, color = SPalette.TextPrimary, maxLines = 1)
                        }
                        if (sttState.running) {
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { sttState.percent / 100f },
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)),
                                color = SPalette.IndigoLight,
                                trackColor = Color(0x333B4A78)
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    GhostPillButton(
                        text = "보기",
                        onClick = { sttPanelOpen = true },
                        height = 30.dp,
                        fontSize = 11
                    )
                }
            }
        }

        // 로그 패널 (상단 앱바 🐞 버튼 · 더보기 → 로그 보기 · 히어로 패널 [로그] 버튼으로 열기)
        if (logPanelOpen) {
            val logListState = rememberLazyListState()
            // 새 로그가 찍히면 항상 맨 아래(최신) 로그로 자동 스크롤
            LaunchedEffect(logs.size) {
                if (logs.isNotEmpty()) logListState.scrollToItem(logs.lastIndex)
            }
            Column(
                modifier = Modifier.fillMaxWidth().height(240.dp).background(Color(0xF20B1126))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("로그 (${logs.size}줄)", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        try {
                            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val text = LogBus.copyText(logs)
                            clipboard.setPrimaryClip(ClipData.newPlainText("S-Player Logs", text))
                            android.widget.Toast.makeText(ctx, "로그 전체 복사됨 (${logs.size}줄)", android.widget.Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            LogBus.log("UI", "복사 실패: ${e.message}")
                        }
                    }) { Text("📋 전체 복사", fontSize = 12.sp) }
                    TextButton(onClick = { LogBus.clear() }) { Text("지우기", fontSize = 12.sp) }
                    TextButton(onClick = { logPanelOpen = false }) { Text("닫기", fontSize = 12.sp) }
                }
                if (logs.isEmpty()) {
                    Text(
                        "로그 없음",
                        color = SPalette.TextTertiary,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                } else {
                    LazyColumn(
                        state = logListState,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp)
                    ) {
                        items(logs) { line ->
                            Text(
                                line,
                                color = Color(0xFFB0FFB0),
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(vertical = 1.dp)
                            )
                        }
                    }
                }
            }
        }
        }
    }

    // 방문 기록 다이얼로그
    if (historyPanelOpen) {
        AlertDialog(
            onDismissRequest = { historyPanelOpen = false },
            title = { Text("📜 방문 기록 (${history.size})") },
            text = {
                if (history.isEmpty()) {
                    Text("기록 없음")
                } else {
                    // v0.9.8: 작은 화면·가로 모드에서도 다이얼로그 안에서 스크롤되게 최대 높이만 제한한다.
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                        items(history) { h ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        vm.onUrlInputChange(h.url)
                                        vm.navigateToInput()
                                        historyPanelOpen = false
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(h.title, fontSize = 12.sp, maxLines = 1)
                                    Text(h.url, fontSize = 9.sp, color = Color.Gray, maxLines = 1)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.clearHistory(); historyPanelOpen = false }) {
                    Text("전체 삭제")
                }
            },
            dismissButton = {
                TextButton(onClick = { historyPanelOpen = false }) { Text("닫기") }
            }
        )
    }

    // 북마크 다이얼로그
    if (bookmarkPanelOpen) {
        AlertDialog(
            onDismissRequest = { bookmarkPanelOpen = false },
            title = { Text("⭐ 북마크 (${bookmarks.size})") },
            text = {
                if (bookmarks.isEmpty()) {
                    Text("북마크 없음")
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                        items(bookmarks) { b ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable {
                                            vm.onUrlInputChange(b.url)
                                            vm.navigateToInput()
                                            bookmarkPanelOpen = false
                                        }
                                ) {
                                    Text(b.title, fontSize = 12.sp, maxLines = 1)
                                    Text(b.url, fontSize = 9.sp, color = Color.Gray, maxLines = 1)
                                }
                                TextButton(onClick = { vm.removeBookmark(b.url) }) {
                                    Text("삭제", fontSize = 10.sp)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { bookmarkPanelOpen = false }) { Text("닫기") }
            }
        )
    }

    // 캐시 목록 다이얼로그
    if (cachePanelOpen) {
        val cacheFiles = remember { SubtitleCache.listAll(ctx) }
        AlertDialog(
            onDismissRequest = { cachePanelOpen = false },
            title = { Text("자막 캐시 (${cacheFiles.size})") },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    items(cacheFiles) { f ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(f.name, fontSize = 11.sp)
                                Text("${f.length() / 1024}KB", fontSize = 9.sp, color = Color.Gray)
                            }
                            TextButton(onClick = {
                                SubtitleCache.delete(ctx, f)
                                cachePanelOpen = false
                            }) {
                                Text("삭제", fontSize = 11.sp)
                            }
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { SubtitleCache.clearAll(ctx); cachePanelOpen = false }) {
                    Text("전체 삭제")
                }
            },
            dismissButton = {
                TextButton(onClick = { cachePanelOpen = false }) {
                    Text("닫기")
                }
            }
        )
    }

    // ===== v0.9.5: SenseVoice 오프라인 STT 다이얼로그 (모드 선택·모델 다운로드/검증/삭제) =====
    if (senseVoiceDialogOpen) {
        AlertDialog(
            onDismissRequest = { senseVoiceDialogOpen = false },
            title = { Text("🎧 오프라인 STT (SenseVoice + VAD)") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SenseVoicePanelContent(
                        status = senseVoice,
                        onSelectAuto = { vm.setSttEngineMode(SttEngineMode.AUTO) },
                        onSelectOffline = { vm.setSttEngineMode(SttEngineMode.OFFLINE) },
                        onDownload = { vm.downloadSenseVoiceModel() },
                        onCancel = { vm.cancelSenseVoiceDownload() },
                        onVerify = { vm.verifySenseVoiceModel() },
                        onDelete = { vm.deleteSenseVoiceModel() },
                        compact = false
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { senseVoiceDialogOpen = false }) { Text("닫기") }
            }
        )
    }

    // ===== v0.9.3: 자막 스타일 다이얼로그 =====
    if (styleDialogOpen) {
        AlertDialog(
            onDismissRequest = { styleDialogOpen = false },
            title = { Text("🎨 자막 스타일") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SubtitleStyleControls(
                        style = subtitleStyle,
                        sentenceContextEnabled = sentenceContextEnabled,
                        onFontScale = { vm.setSubtitleFontScale(it) },
                        onCycleFontScale = { vm.cycleSubtitleFontScale() },
                        onBackgroundOpacity = { vm.setSubtitleBackgroundOpacity(it) },
                        onCycleBackground = { vm.cycleSubtitleBackgroundOpacity() },
                        onCyclePosition = { vm.cycleSubtitlePosition() },
                        onCycleMaxLines = { vm.cycleSubtitleMaxLines() },
                        onCycleDisplayMode = { vm.cycleSubtitleDisplayMode() },
                        onApplyPreset = { vm.applySubtitlePreset(it) },
                        onToggleSentenceContext = { vm.toggleSentenceContext() },
                        onReset = { vm.resetSubtitleStyle() }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { styleDialogOpen = false }) { Text("닫기") }
            }
        )
    }

    // ===== v0.9.3: 최근 시청·이어보기 다이얼로그 =====
    if (recentDialogOpen) {
        AlertDialog(
            onDismissRequest = { recentDialogOpen = false },
            title = { Text("🕘 최근 시청 (${watchHistory.size})") },
            text = {
                if (watchHistory.isEmpty()) {
                    Text("최근 시청 기록이 없습니다\n앱 내 플레이어로 영상을 보면 자동 저장됩니다.")
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                        items(watchHistory) { entry ->
                            RecentWatchRow(
                                entry = entry,
                                onPlay = {
                                    vm.playWatchEntry(entry, restart = false)
                                    recentDialogOpen = false
                                },
                                onRestart = {
                                    vm.playWatchEntry(entry, restart = true)
                                    recentDialogOpen = false
                                },
                                onRemove = { vm.removeWatchEntry(entry.url) }
                            )
                            HorizontalDivider(color = Color(0x223B4A78))
                        }
                    }
                }
            },
            confirmButton = {
                if (watchHistory.isNotEmpty()) {
                    TextButton(onClick = { vm.clearWatchHistory() }) { Text("전체 삭제") }
                } else {
                    TextButton(onClick = { recentDialogOpen = false }) { Text("닫기") }
                }
            },
            dismissButton = {
                if (watchHistory.isNotEmpty()) {
                    TextButton(onClick = { recentDialogOpen = false }) { Text("닫기") }
                }
            }
        )
    }

    // ===== v0.9.3: 자막 대본(타임라인) 내보내기 다이얼로그 =====
    if (transcriptDialogOpen) {
        AlertDialog(
            onDismissRequest = { transcriptDialogOpen = false },
            title = { Text("📄 자막 대본 (${transcriptEntries.size}줄)") },
            text = {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CapsuleTextButton("💾 SRT 저장", onClick = exportSrtSave, tint = SPalette.Mint)
                        CapsuleTextButton("📤 SRT 공유", onClick = exportSrtShare, tint = SPalette.Sky)
                        CapsuleTextButton("💾 TXT 저장", onClick = exportTxtSave, tint = SPalette.Mint)
                        CapsuleTextButton("📤 TXT 공유", onClick = exportTxtShare, tint = SPalette.Sky)
                    }
                    Spacer(Modifier.height(8.dp))
                    // v0.9.14: 대본 검색 — 원문·번역에서 찾고 일치 부분을 노랗게 표시한다
                    val tq = transcriptQuery.trim()
                    val shownTranscript = TranscriptSearch.filter(transcriptEntries, tq)
                    BasicTextField(
                        value = transcriptQuery,
                        onValueChange = { transcriptQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                        cursorBrush = SolidColor(SPalette.Mint),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF1B2436), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        decorationBox = { inner ->
                            Box {
                                if (transcriptQuery.isEmpty()) {
                                    Text("대본 검색 (원문·번역)", color = Color(0xFF7C8DA8), fontSize = 12.sp)
                                }
                                inner()
                            }
                        }
                    )
                    val transSummary = TranscriptSearch.summary(shownTranscript.size, transcriptEntries.size, tq)
                    if (transSummary.isNotEmpty()) {
                        Text(
                            transSummary,
                            color = Color(0xFF7C8DA8),
                            fontSize = 10.sp,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    if (transcriptEntries.isEmpty()) {
                        Text("아직 기록된 자막이 없습니다\n재생 중 자막이 나오면 타임라인이 쌓입니다.")
                    } else if (shownTranscript.isEmpty() && tq.isNotEmpty()) {
                        Text("검색 결과가 없습니다 · 다른 검색어를 입력해 보세요", color = Color(0xFF9E9E9E), fontSize = 12.sp)
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                            items(shownTranscript) { e ->
                                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                                    Text(
                                        "[${ResumePolicy.formatClock(e.startMs)} - ${ResumePolicy.formatClock(e.endMs)}]",
                                        color = Color.Gray,
                                        fontSize = 9.sp
                                    )
                                    if (e.original.isNotBlank()) {
                                        Text(highlightTranscript(e.original, tq), color = Color(0xFFB0D0FF), fontSize = 11.sp)
                                    }
                                    if (e.translated.isNotBlank()) {
                                        Text(highlightTranscript(e.translated, tq), color = Color.White, fontSize = 13.sp)
                                    }
                                }
                                HorizontalDivider(color = Color(0xFF333333))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { transcriptDialogOpen = false }) { Text("닫기") }
            },
            dismissButton = {
                if (transcriptEntries.isNotEmpty()) {
                    TextButton(onClick = { vm.clearTranscript() }) { Text("대본 지우기") }
                }
            }
        )
    }
}

// ============================================================================
// v0.9.9 번역 방식 설정 카드 — 하이브리드(기본) / 온라인 / 로컬 + ML Kit 모델 상태
// ============================================================================

@Composable
private fun TranslationModeCard(
    mode: TranslationMode,
    sourceLangCode: String,
    onSelect: (TranslationMode) -> Unit,
    modifier: Modifier = Modifier
) {
    var modelStatus by remember(sourceLangCode) { mutableStateOf("ML Kit 상태 확인 중…") }
    var edgeStatus by remember { mutableStateOf(HybridTranslationPolicy.edgeHealthLabel(false, 0L)) }
    var edgeOpen by remember { mutableStateOf(false) }
    var cacheStatus by remember {
        mutableStateOf(HybridTranslationPolicy.cacheStatsLabel(0, TranslationCache.DEFAULT_MAX_ENTRIES, 0, 0))
    }
    var cacheSize by remember { mutableStateOf(0) }

    fun refreshEngineStats() {
        val cache = Translator.cache
        cacheSize = cache.size()
        val open = EdgeTranslator.isCircuitOpen()
        edgeOpen = open
        edgeStatus = HybridTranslationPolicy.edgeHealthLabel(open, EdgeTranslator.cooldownRemainingMs())
        cacheStatus = HybridTranslationPolicy.cacheStatsLabel(cache.size(), cache.capacity, cache.hits(), cache.misses())
    }

    LaunchedEffect(sourceLangCode) {
        while (true) {
            modelStatus = try {
                LocalMlKitTranslator.statusLine(sourceLangCode, "ko")
            } catch (_: Throwable) {
                "ML Kit 상태 확인 불가"
            }
            refreshEngineStats()
            delay(1500L)
        }
    }
    SPlayerGlassCard(
        modifier = modifier,
        contentPadding = PaddingValues(13.dp),
        elevation = 8.dp,
        spotColor = SPalette.Sky
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "🌐 번역 방식",
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                color = SPalette.TextPrimary,
                modifier = Modifier.weight(1f)
            )
            GlassBadge(
                text = when (mode) {
                    TranslationMode.HYBRID -> "⚡ 로컬 즉시 → Edge/Google"
                    TranslationMode.ONLINE -> "☁ Edge → Google"
                    TranslationMode.LOCAL -> "📱 ML Kit 로컬"
                },
                tint = SPalette.Sky,
                background = Color(0x3338BDF8),
                borderColor = Color(0x5538BDF8),
                fontSize = 9,
                horizontalPadding = 7.dp,
                verticalPadding = 2.dp
            )
        }
        Spacer(Modifier.height(6.dp))
        GradientDivider(modifier = Modifier.padding(bottom = 6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TranslationMode.entries.forEach { m ->
                val label = when (m) {
                    TranslationMode.HYBRID -> "⚡ 하이브리드"
                    TranslationMode.ONLINE -> "☁ 온라인"
                    TranslationMode.LOCAL -> "📱 로컬"
                }
                GlassSelectChip(
                    selected = mode == m,
                    onClick = { onSelect(m) },
                    label = label,
                    fontSize = 11,
                    height = 34.dp
                )
            }
            if (cacheSize > 0) {
                GhostPillButton(
                    text = "🧹 캐시 비우기",
                    onClick = {
                        Translator.clearCache()
                        LogBus.log("VM", "번역 캐시 비움 (${cacheSize}개)")
                        refreshEngineStats()
                    },
                    height = 34.dp,
                    fontSize = 10
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            when (mode) {
                TranslationMode.HYBRID -> "1차: 기기 내 ML Kit 즉시 표시 → 2차: Edge(실패 시 Google)로 제자리 교체"
                TranslationMode.ONLINE -> "Edge 무료 번역 → 실패 시 Google, 그래도 실패하면 로컬 ML Kit 폴백"
                TranslationMode.LOCAL -> "기기 내 ML Kit 번역만 사용(미설치·실패 시에만 온라인 폴백)"
            },
            color = SPalette.TextTertiary,
            fontSize = 9.sp,
            lineHeight = 12.sp
        )
        Spacer(Modifier.height(5.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (edgeOpen) SPalette.Amber else SPalette.LiveGreen)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                edgeStatus,
                color = if (edgeOpen) Color(0xFFFDE68A) else SPalette.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            modelStatus,
            fontSize = 10.sp,
            color = SPalette.TextSecondary,
            maxLines = 1
        )
        Text(
            cacheStatus,
            fontSize = 10.sp,
            color = SPalette.TextTertiary,
            maxLines = 1
        )
    }
}

// ============================================================================
// v0.9.3 신규 UI 컴포넌트 — 자막 스타일 · 최근 시청 · 재생 옵션
// ============================================================================

/** 자막 스타일 설정 컨트롤 (카드·다이얼로그 공용). */
@Composable
private fun SubtitleStyleControls(
    style: SubtitleStyleConfig,
    sentenceContextEnabled: Boolean = true,
    onFontScale: (Float) -> Unit,
    onCycleFontScale: () -> Unit,
    onBackgroundOpacity: (Float) -> Unit,
    onCycleBackground: () -> Unit,
    onCyclePosition: () -> Unit,
    onCycleMaxLines: () -> Unit,
    onCycleDisplayMode: () -> Unit,
    onApplyPreset: (SubtitlePreset) -> Unit = {},
    onToggleSentenceContext: () -> Unit = {},
    onReset: () -> Unit
) {
    val st = style.normalized()
    // v0.9.13: 자막 프리셋 한 방 적용 — 지금 설정과 같은 프리셋 칩은 선택 상태로 보인다.
    val activePreset = st.activePreset()
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SubtitlePreset.entries.forEach { preset ->
            GlassSelectChip(
                selected = activePreset == preset,
                onClick = { onApplyPreset(preset) },
                label = preset.label,
                fontSize = 10,
                height = 30.dp
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    // 1줄: 표시 모드(원문+번역→번역만→원문만) · 문맥 이어 번역 · 위치 · 줄 수
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassSelectChip(
            selected = st.displayMode == SubtitleDisplayMode.DUAL,
            onClick = onCycleDisplayMode,
            label = "🔤 ${st.displayMode.label}",
            fontSize = 10,
            height = 30.dp
        )
        GlassSelectChip(
            selected = sentenceContextEnabled,
            onClick = onToggleSentenceContext,
            label = if (sentenceContextEnabled) "🔗 문맥 이어 번역 ON" else "🔗 문맥 이어 번역 OFF",
            fontSize = 10,
            height = 30.dp
        )
        GlassSelectChip(
            selected = false,
            onClick = onCyclePosition,
            label = "📍 ${st.positionLabel()}",
            fontSize = 10,
            height = 30.dp
        )
        GlassSelectChip(
            selected = false,
            onClick = onCycleMaxLines,
            label = "≡ ${st.maxLinesLabel()}",
            fontSize = 10,
            height = 30.dp
        )
    }
    Spacer(Modifier.height(6.dp))
    // 글자 크기
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GlassSelectChip(
            selected = false,
            onClick = onCycleFontScale,
            label = "Aa ${st.fontScaleLabel()}",
            fontSize = 10,
            height = 30.dp
        )
        Slider(
            value = st.fontScale,
            onValueChange = onFontScale,
            valueRange = SubtitleStyleConfig.MIN_FONT_SCALE..SubtitleStyleConfig.MAX_FONT_SCALE,
            colors = SliderDefaults.colors(
                thumbColor = SPalette.IndigoLight,
                activeTrackColor = SPalette.Indigo,
                inactiveTrackColor = Color(0x333B4A78)
            ),
            modifier = Modifier.weight(1f).height(32.dp)
        )
    }
    // 배경 투명도
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        GlassSelectChip(
            selected = false,
            onClick = onCycleBackground,
            label = "배경 ${st.backgroundLabel()}",
            fontSize = 10,
            height = 30.dp
        )
        Slider(
            value = st.backgroundOpacity,
            onValueChange = onBackgroundOpacity,
            valueRange = SubtitleStyleConfig.MIN_BACKGROUND_OPACITY..SubtitleStyleConfig.MAX_BACKGROUND_OPACITY,
            colors = SliderDefaults.colors(
                thumbColor = SPalette.Teal,
                activeTrackColor = SPalette.Teal,
                inactiveTrackColor = Color(0x333B4A78)
            ),
            modifier = Modifier.weight(1f).height(32.dp)
        )
    }
    Spacer(Modifier.height(4.dp))
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            UiStyle.subtitleStyleSummary(st),
            color = SPalette.TextTertiary,
            fontSize = 9.sp,
            modifier = Modifier.weight(1f),
            maxLines = 2
        )
        GhostPillButton(text = "초기화", onClick = onReset, height = 28.dp, fontSize = 10)
    }
}

/** v0.9.3 자막 스타일 카드 (도구 펼침 시 표시). */
@Composable
private fun SubtitleStyleCard(
    style: SubtitleStyleConfig,
    sentenceContextEnabled: Boolean = true,
    onFontScale: (Float) -> Unit,
    onCycleFontScale: () -> Unit,
    onBackgroundOpacity: (Float) -> Unit,
    onCycleBackground: () -> Unit,
    onCyclePosition: () -> Unit,
    onCycleMaxLines: () -> Unit,
    onCycleDisplayMode: () -> Unit,
    onApplyPreset: (SubtitlePreset) -> Unit = {},
    onToggleSentenceContext: () -> Unit = {},
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    SPlayerGlassCard(modifier = modifier) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "🎨 자막 스타일",
                color = SPalette.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.weight(1f)
            )
            GlassBadge(
                text = style.normalized().dualLabel(),
                tint = SPalette.Mint,
                background = Color(0x3334D399),
                borderColor = Color(0x5534D399),
                fontSize = 9,
                horizontalPadding = 7.dp,
                verticalPadding = 2.dp
            )
        }
        Spacer(Modifier.height(6.dp))
        GradientDivider(modifier = Modifier.padding(bottom = 6.dp))
        SubtitleStyleControls(
            style = style,
            sentenceContextEnabled = sentenceContextEnabled,
            onFontScale = onFontScale,
            onCycleFontScale = onCycleFontScale,
            onBackgroundOpacity = onBackgroundOpacity,
            onCycleBackground = onCycleBackground,
            onCyclePosition = onCyclePosition,
            onCycleMaxLines = onCycleMaxLines,
            onCycleDisplayMode = onCycleDisplayMode,
            onApplyPreset = onApplyPreset,
            onToggleSentenceContext = onToggleSentenceContext,
            onReset = onReset
        )
    }
}

/** v0.9.3 최근 시청 항목 한 줄. */
@Composable
private fun RecentWatchRow(
    entry: WatchEntry,
    onPlay: () -> Unit,
    onRestart: () -> Unit,
    onRemove: () -> Unit
) {
    val resumable = ResumePolicy.shouldResume(entry.positionMs, entry.durationMs)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f).clickable(onClick = onPlay)
            ) {
                Text(
                    entry.displayTitle(),
                    color = SPalette.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    entry.summaryLabel(),
                    color = SPalette.TextSecondary,
                    fontSize = 10.sp,
                    maxLines = 1
                )
            }
            Spacer(Modifier.width(4.dp))
            CapsuleTextButton(if (resumable) "▶ 이어보기" else "▶ 재생", onClick = onPlay, tint = SPalette.Sky)
            Spacer(Modifier.width(4.dp))
            CapsuleTextButton("↺", onClick = onRestart, tint = SPalette.TextSecondary)
            Spacer(Modifier.width(4.dp))
            CapsuleTextButton("✕", onClick = onRemove, tint = SPalette.TextSecondary)
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { entry.progressFraction() },
            modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(50)),
            color = SPalette.Sky,
            trackColor = Color(0x333B4A78)
        )
    }
}

/** v0.9.3 최근 시청·이어보기 카드. */
@Composable
private fun RecentWatchCard(
    history: List<WatchEntry>,
    onPlay: (WatchEntry) -> Unit,
    onRestart: (WatchEntry) -> Unit,
    onRemove: (WatchEntry) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    SPlayerGlassCard(modifier = modifier) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "🕘 최근 시청 · 이어보기",
                color = SPalette.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.weight(1f)
            )
            GlassBadge(
                text = "${history.size}개",
                tint = SPalette.Sky,
                background = Color(0x3338BDF8),
                borderColor = Color(0x5538BDF8),
                fontSize = 9,
                horizontalPadding = 7.dp,
                verticalPadding = 2.dp
            )
            if (history.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                CapsuleTextButton("전체 삭제", onClick = onClear, tint = SPalette.Amber)
            }
        }
        Spacer(Modifier.height(4.dp))
        GradientDivider(modifier = Modifier.padding(bottom = 4.dp))
        if (history.isEmpty()) {
            Text(
                "앱 내 플레이어로 본 영상이 여기에 쌓이고, 놓은 지점부터 이어볼 수 있습니다.",
                color = SPalette.TextTertiary,
                fontSize = 10.sp
            )
        } else {
            history.take(4).forEach { entry ->
                RecentWatchRow(
                    entry = entry,
                    onPlay = { onPlay(entry) },
                    onRestart = { onRestart(entry) },
                    onRemove = { onRemove(entry) }
                )
            }
            if (history.size > 4) {
                Text(
                    "⋮ 더보기에서 전체 ${history.size}개 보기",
                    color = SPalette.TextTertiary,
                    fontSize = 9.sp
                )
            }
        }
    }
}

/** v0.9.3 PIP · 백그라운드 오디오 유지 옵션 카드. */
@Composable
private fun PlaybackOptionsCard(
    pipEnabled: Boolean,
    backgroundAudioEnabled: Boolean,
    onTogglePip: () -> Unit,
    onToggleBackgroundAudio: () -> Unit,
    onEnterPipNow: () -> Unit,
    modifier: Modifier = Modifier
) {
    SPlayerGlassCard(modifier = modifier) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "⚙️ 재생 옵션 · PIP / 백그라운드 오디오",
                color = SPalette.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.weight(1f)
            )
            GlassBadge(
                text = PlaybackFeaturePolicy.optionsSummary(pipEnabled, backgroundAudioEnabled),
                tint = SPalette.TextSecondary,
                background = Color(0x33000000),
                borderColor = Color(0x33A5B4FC),
                fontSize = 9,
                horizontalPadding = 7.dp,
                verticalPadding = 2.dp
            )
        }
        Spacer(Modifier.height(6.dp))
        GradientDivider(modifier = Modifier.padding(bottom = 6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassSelectChip(
                selected = pipEnabled,
                onClick = onTogglePip,
                label = PlaybackFeaturePolicy.pipChipLabel(pipEnabled),
                fontSize = 10,
                height = 30.dp
            )
            if (pipEnabled) {
                GhostPillButton(
                    text = "지금 PIP 전환",
                    onClick = onEnterPipNow,
                    tint = SPalette.Sky,
                    height = 30.dp,
                    fontSize = 10
                )
            }
            GlassSelectChip(
                selected = backgroundAudioEnabled,
                onClick = onToggleBackgroundAudio,
                label = PlaybackFeaturePolicy.backgroundAudioChipLabel(backgroundAudioEnabled),
                fontSize = 10,
                height = 30.dp
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            PlaybackFeaturePolicy.pipStatusText(pipEnabled),
            color = SPalette.TextTertiary,
            fontSize = 9.sp
        )
        Text(
            PlaybackFeaturePolicy.backgroundAudioStatusText(backgroundAudioEnabled),
            color = SPalette.TextTertiary,
            fontSize = 9.sp
        )
    }
}


// ============================================================================
// v0.8.8 로컬(무음 자막) 플레이어 풀사이즈용 초슬림 1줄 컨트롤 바
// ============================================================================

/**
 * 로컬 모드에서 항상 보이는 38dp 1줄 컨트롤 바.
 * [자막 ON/OFF] [🔇 무음 ON/OFF] [⚡ 배속 순환] [🌐 웹으로] + (STT 실행 중이면) [📝 STT n%].
 * 가로 스크롤로 좌우 잘림을 막으며 세로 두께는 [WebLayoutPolicy.LOCAL_COMPACT_BAR_HEIGHT_DP] 로 고정한다.
 */
@Composable
private fun LocalCompactControlBar(
    subtitleEnabled: Boolean,
    onToggleSubtitle: () -> Unit,
    silentSubtitleMode: Boolean,
    onToggleSilent: () -> Unit,
    speed: Float,
    onCycleSpeed: () -> Unit,
    sttRunning: Boolean,
    sttPercent: Int,
    sttSegments: Int,
    onOpenStt: () -> Unit,
    onBackToWeb: () -> Unit,
    onOpenStyle: () -> Unit = {},
    displayMode: SubtitleDisplayMode = SubtitleDisplayMode.DUAL,
    onCycleDisplayMode: () -> Unit = {},
    liveStatusText: String? = null,
    liveStatusIsError: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(WebLayoutPolicy.LOCAL_COMPACT_BAR_HEIGHT_DP.dp)
            .background(Color(0x990B1226))
            .padding(horizontal = 8.dp)
            .horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        GlassSelectChip(
            selected = subtitleEnabled,
            onClick = onToggleSubtitle,
            label = WebLayoutPolicy.localSubtitleToggleLabel(subtitleEnabled),
            fontSize = 10,
            height = 30.dp
        )
        GlassSelectChip(
            selected = silentSubtitleMode,
            onClick = onToggleSilent,
            label = WebLayoutPolicy.localSilentToggleLabel(silentSubtitleMode),
            fontSize = 10,
            height = 30.dp
        )
        GlassSelectChip(
            selected = false,
            onClick = onCycleSpeed,
            label = WebLayoutPolicy.localSpeedChipLabel(speed),
            fontSize = 10,
            height = 30.dp
        )
        GradientPillButton(
            text = WebLayoutPolicy.localWebReturnChipLabel(),
            onClick = onBackToWeb,
            height = 30.dp,
            fontSize = 10
        )
        // v0.9.8: 자막 표시 모드 빠른 순환(원문+번역 → 번역만 → 원문만)
        GlassSelectChip(
            selected = displayMode == SubtitleDisplayMode.DUAL,
            onClick = onCycleDisplayMode,
            label = "🔤 ${displayMode.label}",
            fontSize = 10,
            height = 30.dp
        )
        // v0.9.3: 자막 스타일 빠른 열기 (높이 38dp 유지 — 가로 스크롤 안에서만 늘어남)
        GlassSelectChip(
            selected = false,
            onClick = onOpenStyle,
            label = "🎨 스타일",
            fontSize = 10,
            height = 30.dp
        )
        if (liveStatusText != null) {
            PulseStatusBadge(
                text = liveStatusText,
                tint = if (liveStatusIsError) Color(0xFFFCA5A5) else Color(0xFFBAE6FD),
                active = !liveStatusIsError,
                fontSize = 10
            )
        }
        if (sttRunning || sttSegments > 0) {
            GlassSelectChip(
                selected = sttRunning,
                onClick = onOpenStt,
                label = WebLayoutPolicy.localSttChipLabel(sttRunning, sttPercent, sttSegments),
                fontSize = 10,
                height = 30.dp
            )
        }
    }
}

// ============================================================================
// v0.8.7 앱 내 웹 풀사이즈·스크롤 개선용 초슬림 웹 바 컴포넌트
// ============================================================================

/** 초슬림 웹 바 아이콘 버튼(30~32dp) — Material IconButton(48dp)보다 작아 상단 크롬을 줄인다. */
@Composable
private fun SlimWebIconButton(
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    tint: Color = SPalette.TextSecondary,
    size: Dp = 32.dp,
    fontSize: Int = 13
) {
    val shape = RoundedCornerShape(50)
    // v0.9.11: 슬림 바에서도 터치 영역 최소 34dp 보장
    val touchSize = UiStyle.effectiveTouchDp(size.value, UiStyle.COMPACT_TOUCH_DP).dp
    Box(
        modifier = modifier
            .size(touchSize)
            .clip(shape)
            .background(
                when {
                    active -> Color(0x554F46E5)
                    enabled -> Color(0x26FFFFFF)
                    else -> Color(0x0AFFFFFF)
                }
            )
            .border(1.dp, if (active) Color(0x66A5B4FC) else Color(0x26A5B4FC), shape)
            .clickable(enabled = enabled, onClickLabel = contentDescription, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> SPalette.TextTertiary.copy(alpha = 0.35f)
                active -> SPalette.TextPrimary
                else -> tint
            },
            fontSize = fontSize.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

/** 1줄 슬림 주소/검색 입력칸 (34dp). 영상 감지 시 앞에 작은 상태 점을 띄운다. */
@Composable
private fun SlimAddressField(
    value: String,
    onValueChange: (String) -> Unit,
    onGo: () -> Unit,
    modifier: Modifier = Modifier,
    showVideoStatusDot: Boolean = false
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .height(36.dp)
            .clip(shape)
            .background(Color(0xB3101A36))
            .border(1.dp, Color(0x553B4A78), shape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showVideoStatusDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(SPalette.LiveGreen)
            )
            Spacer(Modifier.width(5.dp))
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = SPalette.TextPrimary, fontSize = 12.sp),
            cursorBrush = SolidColor(SPalette.IndigoLight),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go
            ),
            keyboardActions = KeyboardActions(onGo = { onGo() }),
            modifier = Modifier.weight(1f),
            decorationBox = { innerTextField ->
                if (value.isEmpty()) {
                    Text(
                        WebLayoutPolicy.addressPlaceholder(),
                        color = SPalette.TextTertiary,
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
                innerTextField()
            }
        )
    }
}

/** 미디어 스트림 감지 1줄 플로팅 캡슐: 🎬 스트림 감지 · [🔇 무음 자막] [▶ 재생] [✕] */
@Composable
private fun MediaCapsuleBanner(
    onSilent: () -> Unit,
    onPlay: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = modifier
            .shadow(10.dp, shape, clip = false, ambientColor = Color.Black, spotColor = SPalette.Sky)
            .clip(shape)
            .background(Color(0xEB0B1226))
            .border(1.dp, Color(0x8038BDF8), shape)
            .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            WebLayoutPolicy.mediaCapsuleTitle(),
            color = SPalette.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Spacer(Modifier.width(8.dp))
        CapsuleTextButton(WebLayoutPolicy.mediaCapsuleSilentLabel(), onSilent, tint = SPalette.Sky)
        Spacer(Modifier.width(4.dp))
        CapsuleTextButton(WebLayoutPolicy.mediaCapsulePlayLabel(), onPlay, tint = SPalette.TextPrimary)
        Spacer(Modifier.width(4.dp))
        CapsuleTextButton("✕", onDismiss, tint = SPalette.TextSecondary)
    }
}

@Composable
private fun CapsuleTextButton(
    text: String,
    onClick: () -> Unit,
    tint: Color = SPalette.TextPrimary
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .height(UiStyle.effectiveTouchDp(26f, 30).dp)
            .clip(shape)
            .background(Color(0x33FFFFFF))
            .border(1.dp, Color(0x40A5B4FC), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = tint, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/**
 * v0.9.14: 대본 검색어와 일치하는 부분을 노랗게 표시한 AnnotatedString.
 * 검색어가 없거나 일치하는 곳이 없으면 원문 그대로.
 */
private fun highlightTranscript(
    text: String,
    query: String,
    markBackground: Color = Color(0xFFFDE047),
    markText: Color = Color(0xFF0F172A)
): AnnotatedString {
    val ranges = TranscriptSearch.highlightRanges(text, query)
    if (ranges.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        var pos = 0
        for (r in ranges) {
            if (r.first > pos) append(text.substring(pos, r.first))
            withStyle(SpanStyle(background = markBackground, color = markText, fontWeight = FontWeight.SemiBold)) {
                append(text.substring(r.first, r.last + 1))
            }
            pos = r.last + 1
        }
        if (pos < text.length) append(text.substring(pos))
    }
}
