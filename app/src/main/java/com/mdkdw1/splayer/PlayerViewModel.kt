package com.mdkdw1.splayer

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mdkdw1.splayer.audio.AudioPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PlayerMode { LOCAL, WEBVIEW }

data class SubtitleCue(
    val original: String = "",
    val translated: String = "",
    val isFinal: Boolean = false
)

data class ModelStatus(
    val language: SttLanguage = SttLanguage.KOREAN,
    val installed: Boolean = false,
    val downloading: Boolean = false,
    val progress: Float = 0f,
    val error: String? = null
)

data class SttState(
    val running: Boolean = false,
    val stage: String = "",
    val percent: Int = 0,
    val message: String = "",
    val segments: List<SubtitlePipeline.Segment> = emptyList(),
    val srtPath: String? = null,
    val engine: String? = null   // "textra", "google", "cache", "original"
)

/** v0.8.9: ExoPlayer PCM 실시간 자막 상태 (UI 배지용). */
data class LiveCaptionState(
    val active: Boolean = false,
    val stage: String = "",     // listening / transcribing / translating / error / idle
    val message: String = ""
)

data class WhisperModelStatus(
    // v0.9.1: 기본 Whisper 모델 = Groq Large-v3 (클라우드라 설치 상태가 항상 true).
    val model: WhisperModel = WhisperModel.DEFAULT,
    val installed: Boolean = true,
    val downloading: Boolean = false,
    val progress: Float = 0f,
    val error: String? = null
)

/** v0.9.5: SenseVoice 오프라인 STT + Silero VAD 모델 상태/UI 표시용. */
data class SenseVoiceStatus(
    val installed: Boolean = false,
    val modelReady: Boolean = false,
    val vadReady: Boolean = false,
    val mode: SttEngineMode = SttEngineMode.AUTO,
    val downloading: Boolean = false,
    val verifying: Boolean = false,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES,
    val stage: String = "",
    val installedBytes: Long = 0L,
    val partialBytes: Long = 0L,
    val error: String? = null,
    val verifyMessage: String? = null,
    /** v0.9.11: WorkManager 가 같은 다운로드를 자동 재시도한 횟수(0 = 첫 시도). */
    val attempt: Int = 0
)

class PlayerViewModel(app: Application) : AndroidViewModel(app) {

    // ===== 모드/재생 =====
    private val _mode = MutableStateFlow(PlayerMode.WEBVIEW)
    val mode: StateFlow<PlayerMode> = _mode

    private val _speed = MutableStateFlow(1.0f)
    val speed: StateFlow<Float> = _speed

    private val _subtitle = MutableStateFlow(SubtitleCue())
    val subtitle: StateFlow<SubtitleCue> = _subtitle

    private val _videoFound = MutableStateFlow(false)
    val videoFound: StateFlow<Boolean> = _videoFound

    private val _captureOn = MutableStateFlow(false)
    val captureOn: StateFlow<Boolean> = _captureOn

    private val _rawLevel = MutableStateFlow(0f)
    val rawLevel: StateFlow<Float> = _rawLevel

    private val _outLevel = MutableStateFlow(0f)
    val outLevel: StateFlow<Float> = _outLevel

    private val _videoUrl = MutableStateFlow(
        "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"
    )
    val videoUrl: StateFlow<String> = _videoUrl

    private val _currentUrl = MutableStateFlow("https://edition.cnn.com/")
    val currentUrl: StateFlow<String> = _currentUrl

    private val _urlInput = MutableStateFlow(_currentUrl.value)
    val urlInput: StateFlow<String> = _urlInput

    private val _loadUrl = MutableStateFlow(_currentUrl.value)
    val loadUrl: StateFlow<String> = _loadUrl

    private val _modelStatus = MutableStateFlow(ModelStatus())
    val modelStatus: StateFlow<ModelStatus> = _modelStatus

    private val _whisperModel = MutableStateFlow(WhisperModelStatus())
    val whisperModel: StateFlow<WhisperModelStatus> = _whisperModel

    // v0.9.5: SenseVoice 오프라인 STT 모델/엔진 모드 상태
    private val _senseVoice = MutableStateFlow(SenseVoiceStatus())
    val senseVoice: StateFlow<SenseVoiceStatus> = _senseVoice

    private var senseVoiceJob: Job? = null
    // v0.9.10: SenseVoice 다운로드는 WorkManager 가 소유(앱이 백그라운드/재시작돼도 유지) — 상태만 관찰한다.
    private var senseVoiceWorkObserver: Job? = null
    private var senseVoiceWorkPhase: SenseVoiceDownloadPolicy.Phase = SenseVoiceDownloadPolicy.Phase.IDLE

    private val _sttState = MutableStateFlow(SttState())
    val sttState: StateFlow<SttState> = _sttState

    private val _lastStreamInfo = MutableStateFlow<StreamResult?>(null)
    val lastStreamInfo: StateFlow<StreamResult?> = _lastStreamInfo

    // ===== 자막 설정 =====
    private val _subtitleSize = MutableStateFlow(0.06f)   // 0.03 ~ 0.12
    val subtitleSize: StateFlow<Float> = _subtitleSize

    private val _subtitleEnabled = MutableStateFlow(true)
    val subtitleEnabled: StateFlow<Boolean> = _subtitleEnabled

    // 자막 싱크 오프셋 (초 단위, -3.0 ~ +3.0)
    private val _subtitleOffset = MutableStateFlow(0f)
    val subtitleOffset: StateFlow<Float> = _subtitleOffset

    // ===== 외부 브라우저/앱 배속 재생 역배속 보정 (1.0x ~ 4.0x) =====
    private val _speedCorrection = MutableStateFlow(SpeedCorrection.current)
    val speedCorrection: StateFlow<Float> = _speedCorrection

    // ===== 외부 브라우저/앱 원탭 라이브 자막 모드 실행 상태 =====
    private val _externalLiveOn = MutableStateFlow(false)
    val externalLiveOn: StateFlow<Boolean> = _externalLiveOn

    // ===== 무음 자막 모드(스피커 소리 끄고 스트림 원음 기반 자막만 보기) =====
    private val _silentSubtitleMode = MutableStateFlow(false)
    val silentSubtitleMode: StateFlow<Boolean> = _silentSubtitleMode

    // ===== WebView 에서 감지된 미디어 스트림 URL (.m3u8 / .mp4 등) =====
    private val _detectedMediaUrl = MutableStateFlow<String?>(null)
    val detectedMediaUrl: StateFlow<String?> = _detectedMediaUrl

    // v0.9.5: 미디어 스트림 감지 시점의 페이지 URL/User-Agent (ExoPlayer Referer/Origin/UA 헤더용)
    private val _streamRequestContext = MutableStateFlow(StreamRequestContext())
    val streamRequestContext: StateFlow<StreamRequestContext> = _streamRequestContext

    // v0.9.5: 내장 웹 브라우저 광고 차단 ON/OFF (기본 ON)
    private val _adBlockEnabled = MutableStateFlow(true)
    val adBlockEnabled: StateFlow<Boolean> = _adBlockEnabled

    // v0.9.6: 문맥 이어 번역 ON/OFF (기본 ON) — 미완결 문장 + 다음 발화를 합쳐 재번역
    private val _sentenceContextEnabled = MutableStateFlow(true)
    val sentenceContextEnabled: StateFlow<Boolean> = _sentenceContextEnabled

    // v0.9.9: 번역 방식 — 하이브리드(로컬 즉시 1차 → Edge/Google 2차 교체) 기본
    private val _translationMode = MutableStateFlow(TranslationMode.HYBRID)
    val translationMode: StateFlow<TranslationMode> = _translationMode

    // v0.9.0: 분리 오디오 전용 스트림 URL (/a/, a1.mp4, .m4a 등). 비디오와 페어링해 합쳐 재생한다.
    private val _detectedAudioUrl = MutableStateFlow<String?>(null)
    val detectedAudioUrl: StateFlow<String?> = _detectedAudioUrl

    // v0.9.0: 앱 내 플레이어에서 현재 영상과 합쳐 재생할 분리 오디오 URL (ExoPlayerBox audioUrl).
    private val _audioTrackUrl = MutableStateFlow<String?>(null)
    val audioTrackUrl: StateFlow<String?> = _audioTrackUrl

    // v0.8.8: playMediaInApp()/LOCAL 전환 시 영상이 바로 보이도록 STT 결과 패널·도구 펼침을 닫는 신호.
    private val _videoRevealSignal = MutableStateFlow(0)
    val videoRevealSignal: StateFlow<Int> = _videoRevealSignal

    // v0.8.9: ExoPlayer TeeAudioProcessor 실시간 PCM 자막 on/off 및 상태
    private val _pcmLiveEnabled = MutableStateFlow(false)
    val pcmLiveEnabled: StateFlow<Boolean> = _pcmLiveEnabled

    private val _liveCaption = MutableStateFlow(LiveCaptionState())
    val liveCaption: StateFlow<LiveCaptionState> = _liveCaption

    // ===== 실시간 자막 트랙 (오버레이용) =====
    private val _subtitleTrack = MutableStateFlow<List<SubtitlePipeline.Segment>>(emptyList())
    val subtitleTrack: StateFlow<List<SubtitlePipeline.Segment>> = _subtitleTrack

    private val _playbackPositionMs = MutableStateFlow(0L)
    val playbackPositionMs: StateFlow<Long> = _playbackPositionMs

    private val _streamingStt = MutableStateFlow(false)
    val streamingStt: StateFlow<Boolean> = _streamingStt

    // ===== 웹 편의성 상태 =====
    private val _history = MutableStateFlow<List<WebPrefs.HistoryItem>>(emptyList())
    val history: StateFlow<List<WebPrefs.HistoryItem>> = _history

    private val _bookmarks = MutableStateFlow<List<WebPrefs.BookmarkItem>>(emptyList())
    val bookmarks: StateFlow<List<WebPrefs.BookmarkItem>> = _bookmarks

    private val _desktopUA = MutableStateFlow(false)
    val desktopUA: StateFlow<Boolean> = _desktopUA

    private val _webViewReloadKey = MutableStateFlow(0)
    val webViewReloadKey: StateFlow<Int> = _webViewReloadKey

    // 소스 언어 (STT 입력 언어)
    private val _sourceLang = MutableStateFlow(SttSourceLang.AUTO)
    val sourceLang: StateFlow<SttSourceLang> = _sourceLang

    // 모델 저장 폴더 상태
    private val _modelFolderReady = MutableStateFlow(false)
    val modelFolderReady: StateFlow<Boolean> = _modelFolderReady

    private val _modelFolderName = MutableStateFlow("(미지정)")
    val modelFolderName: StateFlow<String> = _modelFolderName

    // 감지된 언어 (자동 감지 시 표시용)
    private val _detectedLang = MutableStateFlow<String?>(null)
    val detectedLang: StateFlow<String?> = _detectedLang

    // ===== v0.9.3: 자막 스타일 커스터마이징 =====
    private val _subtitleStyle = MutableStateFlow(SubtitleStyleConfig.DEFAULT)
    val subtitleStyle: StateFlow<SubtitleStyleConfig> = _subtitleStyle

    // ===== v0.9.3: 최근 시청 / 이어보기 =====
    private val _watchHistory = MutableStateFlow<List<WatchEntry>>(emptyList())
    val watchHistory: StateFlow<List<WatchEntry>> = _watchHistory

    private val _resumeStartPositionMs = MutableStateFlow(0L)
    val resumeStartPositionMs: StateFlow<Long> = _resumeStartPositionMs

    // v0.9.3: 이어보기 배너용(재생 시작 시 복원한 지점 — 재생 중 진행해도 배너 문구는 유지)
    private val _resumeBannerMs = MutableStateFlow(0L)
    val resumeBannerMs: StateFlow<Long> = _resumeBannerMs

    // 같은 URL 을 '처음부터 다시 재생' 할 때 ExoPlayerBox 를 강제로 다시 로드하는 토큰
    private val _playRestartToken = MutableStateFlow(0)
    val playRestartToken: StateFlow<Int> = _playRestartToken

    // ===== v0.9.3: 대본(실시간 자막 타임라인) 세션 =====
    private val transcriptSession = TranscriptSession()
    private val _transcriptEntries = MutableStateFlow<List<TranscriptEntry>>(emptyList())
    val transcriptEntries: StateFlow<List<TranscriptEntry>> = _transcriptEntries
    private var pipelineTranscriptCursorMs = 0L

    // ===== v0.9.3: PIP / 백그라운드 오디오 유지 =====
    private val _pipEnabled = MutableStateFlow(false)
    val pipEnabled: StateFlow<Boolean> = _pipEnabled

    private val _backgroundAudioEnabled = MutableStateFlow(false)
    val backgroundAudioEnabled: StateFlow<Boolean> = _backgroundAudioEnabled

    private var currentDurationMs: Long = 0L
    private var currentMediaTitle: String = ""
    private var lastSavedPositionMs: Long = -1L
    private var lastPositionSaveAt: Long = 0L
    private var lastStyleLogAt: Long = 0L

    @Volatile
    private var pipeline: TranslationPipeline? = null

    // v0.8.9: ExoPlayer 디코딩 PCM → VAD 청킹 → Groq STT → 번역 → 자막
    // v0.9.5: SenseVoice 모델 설치/삭제 시 엔진을 재생성하므로 오디오 스레드와의 안전한 공유를 위해 @Volatile
    @Volatile
    private var pcmEngine: ExoPcmSubtitleEngine? = null

    // 플로팅 자막창 버튼 등 다른 화면에서 배속 보정이 바뀌면 VM 상태/엔진에 즉시 반영
    private val speedListener: (Float) -> Unit = { v ->
        _speedCorrection.value = v
        pipeline?.setSpeedCorrection(v)
        FloatingSubtitleService.syncSpeedCorrection(v)
    }

    // v0.9.8: 플로팅 자막창의 표시 모드 버튼(원문+번역/번역만/원문만)으로 저장값이 바뀌면
    // 앱 내 플레이어 오버레이·설정까지 즉시 따라오게 한다.
    private val styleListener: (SubtitleStyleConfig) -> Unit = { cfg ->
        try {
            if (_subtitleStyle.value != cfg) {
                _subtitleStyle.value = cfg
                FloatingSubtitleService.syncSubtitleStyle(cfg)
            }
        } catch (_: Throwable) {
        }
    }

    // 세그먼트 버퍼
    private val segmentBuffer = mutableListOf<SubtitlePipeline.Segment>()
    private var lastEmitAt = 0L
    private val emitThrottleMs = 300L

    // v0.9.1: WebView shouldInterceptRequest / JS 브리지 등 다중 스레드에서 들어오는 스트림 감지를
    // 직렬화하는 락. _detectedMediaUrl / _detectedAudioUrl 의 읽기-변경-쓰기를 보호한다.
    private val mediaDetectLock = Any()

    init {
        // 저장된 역배속 보정 값을 먼저 복원한 뒤 파이프라인을 만든다.
        _speedCorrection.value = StretchPrefs.load(app)
        SpeedCorrection.addListener(speedListener)
        // v0.9.8: 플로팅 창에서 바뀐 표시 모드도 앱 내 오버레이/설정에 즉시 반영
        SubtitleStylePrefs.addListener(styleListener)
        // v0.9.3: 자막 스타일 · 최근 시청 · PIP/백오디오 설정 복원
        try {
            _subtitleStyle.value = SubtitleStylePrefs.load(app)
            _watchHistory.value = ResumePrefs.getAll(app)
            _pipEnabled.value = WebPrefs.isPipEnabled(app)
            _backgroundAudioEnabled.value = WebPrefs.isBackgroundAudioEnabled(app)
            _adBlockEnabled.value = WebPrefs.isAdBlockEnabled(app)
            _sentenceContextEnabled.value = SubtitleStylePrefs.isSentenceContextEnabled(app)
            _translationMode.value = SubtitleStylePrefs.loadTranslationMode(app)
        } catch (t: Throwable) {
            LogBus.log("VM", "v0.9.3 설정 복원 실패: ${t.message ?: t.javaClass.simpleName}")
        }
        refreshModelStatus()
        refreshWhisperStatus()
        refreshSenseVoiceStatus()
        observeSenseVoiceDownloadWork()
        refreshModelFolder()
        refreshWebData()
        LogBus.log("VM", "init")
        // v0.9.1: 이전 실행이 미처리 예외로 죽었다면 저장된 크래시 로그를 읽어 🐞 로그에 남기고 삭제한다.
        try {
            CrashLog.consumeAndLog(app.filesDir)
        } catch (e: Throwable) {
            LogBus.log("VM", "크래시 로그 복구 실패: ${e.message}")
        }

        AudioCaptureService.onSamples = { samples, rate ->
            pipeline?.push(samples, sampleRate = rate)
        }
        AudioCaptureService.onRawLevel = { _rawLevel.value = it }
        AudioCaptureService.onLevel = { _outLevel.value = it }

        // v0.8.9: ExoPlayer 무음 자막 모드 실시간 PCM 자막 엔진 (볼륨 0 이어도 원본 PCM 수집)
        createPcmEngine()
    }

    /**
     * v0.9.5: ExoPlayer PCM 실시간 자막 엔진 생성.
     * SenseVoice 모델 설치/삭제 뒤에는 Silero VAD 힌트를 새로 연결하기 위해 엔진을 다시 만든다.
     */
    private fun createPcmEngine() {
        val wasActive = pcmEngine?.isActive == true
        try {
            pcmEngine?.close()
        } catch (_: Throwable) {
        }
        val engine = ExoPcmSubtitleEngine(
            sourceLangCode = { _sourceLang.value.code },
            targetLangCode = { "ko" },
            onStatus = { stage, message ->
                _liveCaption.update { it.copy(stage = stage, message = message) }
                // v0.9.3: 플로팅 자막창 헤더에도 실시간 엔진 상태를 피드백한다.
                FloatingSubtitleService.updateLiveStage(stage, message)
            },
            onResult = { original, translated, isFinal ->
                _subtitle.value = SubtitleCue(original, translated, isFinal)
            },
            onSegment = { seg -> addSegment(seg) },
            onLanguageDetected = { lang -> _detectedLang.value = lang },
            localFallback = { wavBytes, lang -> localWhisperFallback(wavBytes, lang) },
            positionProvider = { _playbackPositionMs.value },
            // v0.9.5: SenseVoice 오프라인 자동 폴백 + Silero VAD 힌트
            senseVoiceInstalled = { _senseVoice.value.installed },
            senseVoiceTranscribe = { samples, lang ->
                SenseVoiceRuntime.transcribe(getApplication(), samples, lang)
            },
            sttModeProvider = { _senseVoice.value.mode },
            vadHintFactory = { SileroVadHint.createIfAvailable(getApplication()) },
            sentenceContextEnabled = { _sentenceContextEnabled.value },
            hybridRunner = HybridTranslator.runner,
            translationModeProvider = { _translationMode.value }
        )
        pcmEngine = engine
        if (wasActive) {
            try {
                engine.setActive(true)
            } catch (_: Throwable) {
            }
        }
    }

    /** SenseVoice 모델 설치/삭제 후 VAD 힌트와 오프라인 인식기를 새로 연결한다. */
    private fun refreshEnginesForSenseVoice() {
        try {
            createPcmEngine()
            createPipeline(_modelStatus.value.language)
        } catch (e: Throwable) {
            LogBus.log("VM", "SenseVoice 엔진 재초기화 실패: ${e.message}")
        }
    }

    // ============ v0.8.9 ExoPlayer PCM 실시간 자막 ============
    /** ExoPlayer 오디오 스레드에서 16kHz 모노 PCM 버퍼를 받는다(버퍼는 호출 동안만 유효). */
    fun onPcmSamples16k(samples: FloatArray, length: Int = samples.size) {
        pcmEngine?.pushSamples(samples, length)
    }

    /** ExoPlayerBox 의 PCM 캡처 상태(재생 중 && 자막 ON && PCM 자막 ON)가 바뀔 때 호출. */
    fun onPcmCaptureState(active: Boolean) {
        pcmEngine?.setActive(active)
        _liveCaption.update {
            it.copy(
                active = active,
                stage = if (active) "listening" else "idle",
                message = if (active) it.message else ""
            )
        }
        LogBus.log("VM", "PCM 실시간 자막 캡처 ${if (active) "시작" else "중지"}")
    }

    /** Groq 실패 시 로컬 Whisper 모델이 설치돼 있으면 오프라인 폴백으로 청크를 인식한다. */
    private suspend fun localWhisperFallback(wavBytes: ByteArray, language: String): String? {
        val app = getApplication<Application>()
        val selected = _whisperModel.value.model
        val model = if (!selected.isCloud && WhisperModelDownloader.isInstalled(app, selected)) {
            selected
        } else {
            WhisperModel.values().firstOrNull { !it.isCloud && WhisperModelDownloader.isInstalled(app, it) }
        }
        if (model == null) return null
        val cached = WhisperModelStorage.copyToCache(app, model) ?: return null
        val tmp = java.io.File(AudioPaths.audioDir(app), "live_pcm_${System.currentTimeMillis()}.wav")
        return try {
            tmp.writeBytes(wavBytes)
            val sb = StringBuilder()
            val threads = Runtime.getRuntime().availableProcessors().coerceAtMost(8)
            val ok = WhisperBridge.transcribe(
                modelPath = cached.absolutePath,
                wavPath = tmp.absolutePath,
                language = language,
                threads = threads,
                callback = object : WhisperBridge.SegmentCallback {
                    override fun onSegment(startMs: Long, endMs: Long, text: String) {
                        val t = text.trim()
                        if (t.isNotEmpty()) {
                            if (sb.isNotEmpty()) sb.append(' ')
                            sb.append(t)
                        }
                    }
                    override fun onProgress(percent: Int) {}
                    override fun onComplete() {}
                    override fun onLog(msg: String) { LogBus.log("JNI", msg) }
                }
            )
            if (ok) sb.toString().trim().ifEmpty { null } else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            LogBus.log("PCM-STT", "로컬 Whisper 폴백 예외: ${e.message}")
            null
        } finally {
            try { tmp.delete() } catch (_: Throwable) {}
        }
    }

    // ============ Whisper 모델 ============
    fun refreshWhisperStatus() {
        val status = _whisperModel.value
        val m = status.model
        val installed = if (m.isCloud) true else WhisperModelDownloader.isInstalled(getApplication(), m)
        _whisperModel.update { it.copy(installed = installed, error = null) }
    }

    fun selectWhisperModel(model: WhisperModel) {
        if (_whisperModel.value.downloading) {
            LogBus.log("VM", "다운로드 중에는 모델을 변경할 수 없음")
            return
        }
        _whisperModel.update { it.copy(model = model, progress = 0f, error = null) }
        refreshWhisperStatus()
    }

    fun downloadWhisperModel() {
        val m = _whisperModel.value.model
        if (m.isCloud) {
            LogBus.log("VM", "클라우드 모델은 다운로드 불필요")
            return
        }
        if (_whisperModel.value.downloading) return
        _whisperModel.update { it.copy(downloading = true, progress = 0f, error = null) }
        viewModelScope.launch {
            val ok = try {
                WhisperModelDownloader.download(getApplication(), m) { p ->
                    _whisperModel.update { if (it.model == m) it.copy(progress = p.coerceIn(0f, 1f)) else it }
                }
            } catch (e: Exception) {
                LogBus.log("VM", "모델 다운로드 예외: ${e.message}")
                false
            }
            _whisperModel.update {
                if (ok) it.copy(downloading = false, installed = true, progress = 1f, error = null)
                else it.copy(downloading = false, error = it.error ?: "다운로드 실패")
            }
        }
    }

    // ============ v0.9.5 SenseVoice 오프라인 STT + Silero VAD ============
    fun refreshSenseVoiceStatus() {
        val app = getApplication<Application>()
        val st = try {
            SenseVoiceModelManager.state(app)
        } catch (_: Throwable) {
            SenseVoiceModelManager.ModelState()
        }
        val mode = try {
            SenseVoicePrefs.getMode(app)
        } catch (_: Throwable) {
            SttEngineMode.AUTO
        }
        _senseVoice.update {
            it.copy(
                installed = st.installed,
                modelReady = st.modelReady,
                vadReady = st.vadReady,
                mode = mode,
                installedBytes = st.totalInstalledBytes,
                partialBytes = st.partialBytes
            )
        }
    }

    fun setSttEngineMode(mode: SttEngineMode) {
        val app = getApplication<Application>()
        SenseVoicePrefs.setMode(app, mode)
        val installed = _senseVoice.value.installed
        _senseVoice.update {
            it.copy(
                mode = mode,
                error = if (mode == SttEngineMode.OFFLINE && !installed)
                    "SenseVoice 모델 미설치 — [오프라인 STT 모델 다운로드] 후 사용 가능 (지금은 Groq 로 동작)"
                else null
            )
        }
        LogBus.log("VM", "STT 엔진 모드: ${mode.displayName}")
    }

    /** 다운로드 시작/이어받기. WorkManager 고유 작업(KEEP)으로 등록해 중복 실행과 백그라운드 중단을 막는다. */
    fun downloadSenseVoiceModel() {
        val app = getApplication<Application>()
        val current = _senseVoice.value
        if (SenseVoiceDownloadPolicy.shouldIgnoreStart(current.downloading, senseVoiceWorkPhase == SenseVoiceDownloadPolicy.Phase.RUNNING || senseVoiceWorkPhase == SenseVoiceDownloadPolicy.Phase.ENQUEUED)) return
        if (current.installed && !current.verifying) {
            refreshSenseVoiceStatus()
            return
        }
        if (current.verifying) return
        val st = SenseVoiceModelManager.state(app)
        _senseVoice.update {
            it.copy(
                downloading = true,
                progress = SenseVoiceDownloadPolicy.fallbackFraction(st.partialBytes, st.totalInstalledBytes),
                downloadedBytes = st.partialBytes,
                totalBytes = SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES,
                stage = if (st.partialBytes > 0L) "이어받기 준비 중..." else "다운로드 준비 중...",
                partialBytes = st.partialBytes,
                error = null,
                verifyMessage = null,
                attempt = 0
            )
        }
        SenseVoiceDownloadWork.enqueue(app)
        LogBus.log("VM", "SenseVoice WorkManager 다운로드 요청 (partial=${SenseVoiceModelSpec.formatMb(st.partialBytes)})")
    }

    fun cancelSenseVoiceDownload() {
        val app = getApplication<Application>()
        SenseVoiceDownloadWork.cancel(app)
        _senseVoice.update {
            it.copy(
                downloading = false,
                stage = if (it.partialBytes > 0L) "다운로드 취소됨 · 다시 누르면 이어받기" else "",
                attempt = 0
            )
        }
        refreshSenseVoiceStatus()
        LogBus.log("VM", "SenseVoice 다운로드 취소 요청(WorkManager)")
    }

    /** v0.9.10: WorkManager 고유 작업 상태를 관찰해 진행률·성공·실패·취소를 UI 에 반영(앱 재시작 시에도 복원). */
    private fun observeSenseVoiceDownloadWork() {
        val app = getApplication<Application>()
        senseVoiceWorkObserver?.cancel()
        senseVoiceWorkObserver = viewModelScope.launch {
            try {
                SenseVoiceDownloadWork.observe(app).collect { snapshots ->
                    applySenseVoiceSnapshots(app, snapshots)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogBus.log("VM", "SenseVoice WorkManager 상태 관찰 실패: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun applySenseVoiceSnapshots(app: Application, snapshots: List<SenseVoiceDownloadPolicy.Snapshot>) {
        val savedId = SenseVoiceDownloadWork.savedWorkId(app)
        val snap = SenseVoiceDownloadPolicy.selectSnapshot(snapshots, savedId) ?: return
        if (snap.active && snap.workId.isNotEmpty() && snap.workId != savedId) {
            SenseVoiceDownloadWork.saveWorkId(app, snap.workId)
        }
        val prevPhase = senseVoiceWorkPhase
        senseVoiceWorkPhase = snap.phase
        val st = SenseVoiceModelManager.state(app)
        when (snap.phase) {
            SenseVoiceDownloadPolicy.Phase.ENQUEUED,
            SenseVoiceDownloadPolicy.Phase.RUNNING -> {
                val fallback = SenseVoiceDownloadPolicy.fallbackFraction(st.partialBytes, st.totalInstalledBytes)
                val fraction = when {
                    snap.fraction >= 1f -> 1f
                    snap.fraction > 0f -> snap.fraction
                    else -> fallback
                }
                _senseVoice.update { cur ->
                    cur.copy(
                        downloading = true,
                        verifying = false,
                        progress = fraction,
                        downloadedBytes = if (snap.downloadedBytes > 0L) snap.downloadedBytes else st.partialBytes,
                        totalBytes = if (snap.totalBytes > 0L) snap.totalBytes else SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES,
                        stage = snap.message.ifBlank {
                            if (snap.phase == SenseVoiceDownloadPolicy.Phase.ENQUEUED) "다운로드 대기 중..." else "다운로드 준비 중..."
                        },
                        installed = st.installed,
                        modelReady = st.modelReady,
                        vadReady = st.vadReady,
                        installedBytes = st.totalInstalledBytes,
                        partialBytes = st.partialBytes,
                        error = null,
                        verifyMessage = null,
                        attempt = snap.runAttemptCount
                    )
                }
            }
            SenseVoiceDownloadPolicy.Phase.SUCCEEDED -> {
                _senseVoice.update { cur ->
                    cur.copy(
                        downloading = false,
                        verifying = false,
                        installed = st.installed,
                        modelReady = st.modelReady,
                        vadReady = st.vadReady,
                        installedBytes = st.totalInstalledBytes,
                        partialBytes = st.partialBytes,
                        progress = if (st.installed) 1f else cur.progress,
                        stage = if (st.installed) "설치 완료" else cur.stage,
                        error = null,
                        attempt = 0
                    )
                }
                if ((prevPhase == SenseVoiceDownloadPolicy.Phase.ENQUEUED || prevPhase == SenseVoiceDownloadPolicy.Phase.RUNNING) && st.installed) {
                    LogBus.log("VM", "SenseVoice 다운로드 완료(WorkManager): ${SenseVoiceModelSpec.formatMb(st.totalInstalledBytes)}")
                    refreshEnginesForSenseVoice()
                }
            }
            SenseVoiceDownloadPolicy.Phase.FAILED -> {
                if (snap.cancelled) {
                    _senseVoice.update { cur ->
                        cur.copy(
                            downloading = false,
                            verifying = false,
                            stage = if (st.partialBytes > 0L) "다운로드 취소됨 · 다시 누르면 이어받기" else "",
                            partialBytes = st.partialBytes,
                            error = null,
                            attempt = 0
                        )
                    }
                } else {
                    val err = snap.error?.takeIf { it.isNotBlank() } ?: "다운로드 실패"
                    _senseVoice.update { cur ->
                        cur.copy(
                            downloading = false,
                            verifying = false,
                            installed = st.installed,
                            modelReady = st.modelReady,
                            vadReady = st.vadReady,
                            installedBytes = st.totalInstalledBytes,
                            partialBytes = st.partialBytes,
                            stage = "",
                            error = err,
                            attempt = snap.runAttemptCount
                        )
                    }
                    if (prevPhase == SenseVoiceDownloadPolicy.Phase.ENQUEUED || prevPhase == SenseVoiceDownloadPolicy.Phase.RUNNING) {
                        LogBus.log("VM", "SenseVoice 다운로드 실패(WorkManager): $err")
                    }
                }
            }
            SenseVoiceDownloadPolicy.Phase.CANCELLED -> {
                _senseVoice.update { cur ->
                    cur.copy(
                        downloading = false,
                        verifying = false,
                        stage = if (st.partialBytes > 0L) "다운로드 취소됨 · 다시 누르면 이어받기" else "",
                        partialBytes = st.partialBytes,
                        error = null,
                        attempt = 0
                    )
                }
            }
            SenseVoiceDownloadPolicy.Phase.IDLE -> Unit
        }
    }

    fun verifySenseVoiceModel() {
        val app = getApplication<Application>()
        if (_senseVoice.value.verifying || _senseVoice.value.downloading) return
        if (!_senseVoice.value.installed) {
            _senseVoice.update { it.copy(verifyMessage = "설치된 SenseVoice 모델이 없습니다") }
            return
        }
        _senseVoice.update { it.copy(verifying = true, stage = "무결성 검증 준비 중...", verifyMessage = null, error = null) }
        senseVoiceJob = viewModelScope.launch {
            try {
                val res = SenseVoiceModelManager.verify(app) { p, msg ->
                    _senseVoice.update { it.copy(progress = p.coerceIn(0f, 1f), stage = msg) }
                }
                _senseVoice.update {
                    if (res.valid) it.copy(
                        verifying = false,
                        progress = 1f,
                        stage = "",
                        verifyMessage = "무결성 검증 통과 ✓ (SHA-256 일치)"
                    ) else it.copy(
                        verifying = false,
                        stage = "",
                        verifyMessage = "검증 실패: ${res.issues.joinToString(", ")} — [삭제] 후 다시 다운로드하세요"
                    )
                }
                LogBus.log("VM", "SenseVoice 무결성 검증: valid=${res.valid}, issues=${res.issues}")
            } catch (e: CancellationException) {
                _senseVoice.update { it.copy(verifying = false) }
                throw e
            } catch (e: Throwable) {
                _senseVoice.update { it.copy(verifying = false, verifyMessage = "검증 오류: ${e.message}") }
            } finally {
                senseVoiceJob = null
            }
        }
    }

    fun deleteSenseVoiceModel() {
        val app = getApplication<Application>()
        senseVoiceJob?.cancel()
        senseVoiceJob = null
        // 다운로드 중이면 WorkManager 작업을 취소하고(부분 파일은 남음) 삭제가 mutex 를 잡을 때까지 기다린다.
        SenseVoiceDownloadWork.cancel(app)
        viewModelScope.launch {
            try {
                SenseVoiceModelManager.delete(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogBus.log("VM", "SenseVoice 삭제 예외: ${e.message}")
            } finally {
                _senseVoice.update { it.copy(downloading = false, verifying = false, progress = 0f, stage = "", verifyMessage = null, error = null, attempt = 0) }
                refreshSenseVoiceStatus()
                refreshEnginesForSenseVoice()
            }
            LogBus.log("VM", "SenseVoice 모델 삭제 완료")
        }
    }

    // ============ STT ============
    private fun resetSegmentBuffer() {
        synchronized(segmentBuffer) {
            segmentBuffer.clear()
            lastEmitAt = 0L
        }
    }

    private fun addSegment(seg: SubtitlePipeline.Segment) {
        synchronized(segmentBuffer) {
            // v0.9.6: 문맥 이어 번역으로 합쳐진 세그먼트는 직전 줄을 교체해 중복 줄을 남기지 않는다.
            val mergedIdx = if (seg.mergedFromPrevious) {
                segmentBuffer.indexOfLast { it.startMs == seg.startMs }
            } else {
                -1
            }
            if (mergedIdx >= 0) {
                segmentBuffer[mergedIdx] = seg
            } else {
                val sorted = SubtitleTextUtils.insertSegmentSorted(segmentBuffer, seg)
                segmentBuffer.clear()
                segmentBuffer.addAll(sorted)
            }
            val now = System.currentTimeMillis()
            if (mergedIdx >= 0 || now - lastEmitAt > emitThrottleMs) {
                lastEmitAt = now
                _sttState.update { it.copy(segments = segmentBuffer.toList()) }
            }
        }
        // v0.9.3: 실시간 자막 타임라인(대본)에도 기록
        recordTranscript(seg.original, seg.translated, seg.startMs, seg.endMs, seg.mergedFromPrevious)
    }

    private fun flushSegments() {
        synchronized(segmentBuffer) {
            _sttState.update { it.copy(segments = segmentBuffer.toList()) }
        }
    }

    fun refreshModelFolder() {
        val ready = WhisperModelStorage.isFolderReady(getApplication())
        _modelFolderReady.value = ready
        _modelFolderName.value = WhisperModelStorage.folderDisplayName(getApplication())
        LogBus.log("VM", "model folder ready=$ready name=${_modelFolderName.value}")
    }

    fun setModelFolder(uri: Uri) {
        WhisperModelStorage.saveTreeUri(getApplication(), uri)
        refreshModelFolder()
    }

    fun clearModelFolder() {
        WhisperModelStorage.clearTreeUri(getApplication())
        refreshModelFolder()
    }

    // ===== 웹 편의성 =====
    fun refreshWebData() {
        _history.value = WebPrefs.getHistory(getApplication())
        _bookmarks.value = WebPrefs.getBookmarks(getApplication())
        _desktopUA.value = WebPrefs.isDesktopUA(getApplication())
    }

    fun addHistory(url: String, title: String = "") {
        val current = _history.value
        if (current.firstOrNull()?.url == url) return   // 같은 URL 반복 갱신은 생략
        WebPrefs.addHistory(getApplication(), url, title)
        _history.value = WebPrefs.getHistory(getApplication())
    }

    fun clearHistory() {
        WebPrefs.clearHistory(getApplication())
        _history.value = emptyList()
    }

    fun addBookmark(url: String, title: String = "") {
        WebPrefs.addBookmark(getApplication(), url, title)
        _bookmarks.value = WebPrefs.getBookmarks(getApplication())
    }

    fun removeBookmark(url: String) {
        WebPrefs.removeBookmark(getApplication(), url)
        _bookmarks.value = WebPrefs.getBookmarks(getApplication())
    }

    fun toggleBookmark(url: String, title: String = "") {
        if (WebPrefs.isBookmarked(getApplication(), url)) {
            removeBookmark(url)
        } else {
            addBookmark(url, title)
        }
    }

    fun toggleDesktopUA() {
        val newVal = !_desktopUA.value
        WebPrefs.setDesktopUA(getApplication(), newVal)
        _desktopUA.value = newVal
        // WebView 재로드 트리거
        _webViewReloadKey.update { it + 1 }
        LogBus.log("VM", "desktopUA=$newVal")
    }

    fun reloadWebView() {
        _webViewReloadKey.update { it + 1 }
    }

    fun appendSubtitleSegment(seg: SubtitlePipeline.Segment) {
        // 병렬 청크 콜백이 순서와 무관하게 도착할 수 있어 시작 시간 순서를 유지한다.
        _subtitleTrack.update { track ->
            if (seg.mergedFromPrevious) {
                val idx = track.indexOfLast { it.startMs == seg.startMs }
                if (idx >= 0) track.toMutableList().also { it[idx] = seg } else SubtitleTextUtils.insertSegmentSorted(track, seg)
            } else {
                SubtitleTextUtils.insertSegmentSorted(track, seg)
            }
        }
        // v0.9.3: 실시간 자막 타임라인(대본)에도 기록(TranscriptSession 이 중복을 병합)
        recordTranscript(seg.original, seg.translated, seg.startMs, seg.endMs, seg.mergedFromPrevious)
    }

    // ============ v0.9.3: 대본(타임라인) 기록 · 내보내기 ============
    private fun recordTranscript(
        original: String,
        translated: String,
        startMs: Long,
        endMs: Long,
        replacesPrevious: Boolean = false
    ) {
        try {
            if (transcriptSession.add(original, translated, startMs, endMs, replacesPrevious)) {
                _transcriptEntries.value = transcriptSession.snapshot()
            }
        } catch (t: Throwable) {
            LogBus.log("VM", "대본 기록 예외: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    /** 외부 캡처/JS 자막 파이프라인은 재생 위치가 없을 수 있어 세션 커서로 타임라인을 만든다. */
    private fun recordPipelineTranscript(original: String, translated: String, mergedFromPrevious: Boolean = false) {
        val pos = if (_mode.value == PlayerMode.LOCAL && _playbackPositionMs.value > 0L) {
            _playbackPositionMs.value
        } else {
            pipelineTranscriptCursorMs
        }
        val start = maxOf(pos, 0L)
        val end = start + 2500L
        pipelineTranscriptCursorMs = end
        recordTranscript(original, translated, start, end, mergedFromPrevious)
    }

    fun clearTranscript() {
        transcriptSession.clear()
        pipelineTranscriptCursorMs = 0L
        _transcriptEntries.value = emptyList()
    }

    /** 대본 내보내기용 스냅샷. 세션이 비어 있으면 STT 결과 세그먼트로 대체한다. */
    private fun currentTranscriptEntries(): List<TranscriptEntry> {
        val snap = transcriptSession.snapshot()
        if (snap.isNotEmpty()) return snap
        return _sttState.value.segments.map {
            TranscriptEntry(it.startMs, it.endMs, it.original, it.translated)
        }
    }

    fun exportTranscriptSrt(): java.io.File? {
        val entries = currentTranscriptEntries()
        val f = TranscriptFileStore.writeSrt(getApplication(), entries, _subtitleStyle.value.displayMode == SubtitleDisplayMode.DUAL)
        if (f == null) LogBus.log("VM", "SRT 내보내기: 내보낼 자막 없음/실패")
        return f
    }

    fun exportTranscriptTxt(): java.io.File? {
        val entries = currentTranscriptEntries()
        val f = TranscriptFileStore.writeTxt(getApplication(), entries, _subtitleStyle.value.displayMode == SubtitleDisplayMode.DUAL)
        if (f == null) LogBus.log("VM", "TXT 내보내기: 내보낼 자막 없음/실패")
        return f
    }

    fun clearSubtitleTrack() {
        _subtitleTrack.value = emptyList()
    }

    fun updatePlaybackPosition(ms: Long) {
        _playbackPositionMs.value = ms
        // v0.9.3: 이어보기 위치 저장은 ExoPlayerBox 의 주기/해제 콜백(onSavePosition → saveCurrentPlaybackPosition)이
        // 담당한다(중복 SharedPreferences 쓰기 방지).
    }

    /** ExoPlayerBox 가 미디어 길이를 알려주면 이어보기 저장 정확도를 위해 보관한다. */
    fun onDurationChanged(durationMs: Long) {
        if (durationMs > 0L) currentDurationMs = durationMs
    }

    /** 재생 종료/화면 이탈 시점의 위치를 저장한다(ExoPlayerBox onDispose 에서 호출). */
    fun saveCurrentPlaybackPosition(url: String?, positionMs: Long, durationMs: Long) {
        try {
            if (url == null || !ResumePolicy.isValidUrl(url)) return
            if (durationMs > 0L) currentDurationMs = durationMs
            if (!ResumePolicy.shouldSave(positionMs, currentDurationMs)) return
            // 같은 위치를 짧은 간격으로 반복 저장하지 않는다(폴링 100ms + 5초 스텝 콜백 보호)
            if (positionMs == lastSavedPositionMs && System.currentTimeMillis() - lastPositionSaveAt < 3000L) return
            lastSavedPositionMs = positionMs
            lastPositionSaveAt = System.currentTimeMillis()
            saveWatchPosition(url, positionMs, currentDurationMs)
            // 같은 영상으로 재진입(예: STT 패널 열기/닫기)할 때 마지막 지점부터 재개하도록 시작 지점을 갱신
            if (url == _videoUrl.value) _resumeStartPositionMs.value = positionMs
        } catch (t: Throwable) {
            LogBus.log("VM", "재생 위치 저장 예외: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun saveWatchPosition(url: String, positionMs: Long, durationMs: Long) {
        try {
            val title = currentMediaTitle.trim().ifBlank { MediaUrlUtils.displayName(url) }
            val entry = WatchEntry(
                url = url,
                title = title,
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                updatedAt = System.currentTimeMillis()
            )
            _watchHistory.value = ResumePrefs.upsert(getApplication(), entry)
        } catch (t: Throwable) {
            LogBus.log("VM", "최근 시청 저장 예외: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun refreshWatchHistory() {
        try {
            _watchHistory.value = ResumePrefs.getAll(getApplication())
        } catch (_: Throwable) {
            _watchHistory.value = emptyList()
        }
    }

    fun removeWatchEntry(url: String) {
        try {
            _watchHistory.value = ResumePrefs.remove(getApplication(), url)
        } catch (t: Throwable) {
            LogBus.log("VM", "최근 시청 삭제 실패: ${t.message}")
        }
    }

    fun clearWatchHistory() {
        try {
            ResumePrefs.clear(getApplication())
            _watchHistory.value = emptyList()
            LogBus.log("VM", "최근 시청 전체 삭제")
        } catch (t: Throwable) {
            LogBus.log("VM", "최근 시청 전체 삭제 실패: ${t.message}")
        }
    }

    /** 최근 시청 목록에서 항목을 눌러 이어보기/처음부터 재생. */
    fun playWatchEntry(entry: WatchEntry, restart: Boolean = false) {
        playMediaInApp(entry.url, silent = _silentSubtitleMode.value, restart = restart)
    }

    /** 현재 영상의 저장 위치를 지우고 처음부터 다시 재생한다. */
    fun restartCurrentPlayback() {
        try {
            val url = _videoUrl.value
            if (!MediaUrlUtils.isValidPlaybackUrl(url)) return
            ResumePrefs.remove(getApplication(), url)
            refreshWatchHistory()
            playMediaInApp(url, silent = _silentSubtitleMode.value, restart = true)
        } catch (t: Throwable) {
            LogBus.log("VM", "처음부터 재생 실패: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    // ============ v0.9.3: 자막 스타일 / PIP / 백오디오 ============
    private fun updateSubtitleStyle(transform: (SubtitleStyleConfig) -> SubtitleStyleConfig) {
        try {
            val next = SubtitleStylePrefs.save(getApplication(), transform(_subtitleStyle.value))
            _subtitleStyle.value = next
            FloatingSubtitleService.syncSubtitleStyle(next)
            // 슬라이더 드래그 중 로그 홍수를 막기 위해 0.5초에 한 번만 기록
            val now = System.currentTimeMillis()
            if (now - lastStyleLogAt > 500L) {
                lastStyleLogAt = now
                LogBus.log("VM", "자막 스타일: ${UiStyle.subtitleStyleSummary(next)}")
            }
        } catch (t: Throwable) {
            LogBus.log("VM", "자막 스타일 저장 실패: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun setSubtitleFontScale(scale: Float) = updateSubtitleStyle { it.copy(fontScale = scale) }
    fun cycleSubtitleFontScale() = updateSubtitleStyle { it.copy(fontScale = SubtitleStyleConfig.nextFontScale(it.fontScale)) }
    fun setSubtitleBackgroundOpacity(opacity: Float) = updateSubtitleStyle { it.copy(backgroundOpacity = opacity) }
    fun cycleSubtitleBackgroundOpacity() = updateSubtitleStyle { it.copy(backgroundOpacity = SubtitleStyleConfig.nextBackgroundOpacity(it.backgroundOpacity)) }
    fun cycleSubtitlePosition() = updateSubtitleStyle { it.copy(position = it.position.next()) }
    fun cycleSubtitleMaxLines() = updateSubtitleStyle { it.copy(maxLines = SubtitleStyleConfig.nextMaxLines(it.maxLines)) }
    fun cycleSubtitleDisplayMode() = updateSubtitleStyle { it.copy(displayMode = it.displayMode.next()) }
    fun setSubtitleDisplayMode(mode: SubtitleDisplayMode) = updateSubtitleStyle { it.copy(displayMode = mode) }
    /** v0.9.3 호환: 이중 자막(원문+번역) ON/OFF. */
    fun toggleDualSubtitle() = updateSubtitleStyle {
        it.copy(
            displayMode = if (it.displayMode == SubtitleDisplayMode.DUAL) SubtitleDisplayMode.TRANSLATED_ONLY
            else SubtitleDisplayMode.DUAL
        )
    }
    fun resetSubtitleStyle() = updateSubtitleStyle { SubtitleStyleConfig.DEFAULT }

    /** v0.9.13: 자막 프리셋(시네마·선명하게·작게·원문만·상단 선명) 적용. */
    fun applySubtitlePreset(preset: SubtitlePreset) = updateSubtitleStyle { preset.config }

    fun togglePip() {
        val next = !_pipEnabled.value
        WebPrefs.setPipEnabled(getApplication(), next)
        _pipEnabled.value = next
        LogBus.log("VM", "PIP 자동 전환 ${if (next) "ON" else "OFF"}")
    }

    fun toggleBackgroundAudio() {
        val next = !_backgroundAudioEnabled.value
        WebPrefs.setBackgroundAudioEnabled(getApplication(), next)
        _backgroundAudioEnabled.value = next
        LogBus.log("VM", "백그라운드 오디오 유지 ${if (next) "ON" else "OFF"}")
    }

    // ===== 스트리밍 STT (첫 청크 재생) =====
    // ===== 로컬 파일 스트리밍 (첫 청크 → 즉시 재생) =====
    fun runLocalFileStreaming(uri: Uri) {
        if (_sttState.value.running) return
        val model = _whisperModel.value.model
        if (!model.isCloud && !_whisperModel.value.installed) {
            LogBus.log("STT", "로컬 모델 미설치")
            _sttState.update { it.copy(stage = "error", message = "로컬 모델 미설치") }
            return
        }

        resetSegmentBuffer()
        clearSubtitleTrack()
        clearTranscript()
        _sttState.value = SttState(running = true, stage = "start", percent = 0)
        _streamingStt.value = true

        viewModelScope.launch(Dispatchers.IO) {
            var srt: java.io.File? = null
            var error: String? = null
            try {
                srt = SubtitlePipeline.runLocalStreaming(
                    context = getApplication(),
                    sourceUri = uri,
                    model = model,
                    sourceLang = _sourceLang.value.code,
                    targetLang = "ko",
                    onProgress = { p ->
                        _sttState.update {
                            it.copy(stage = p.stage, percent = p.percent, message = p.message, engine = p.engine)
                        }
                        LogBus.log("LOCAL-STR", "${p.stage} ${p.percent}% ${p.message}")
                    },
                    onSegmentReady = { seg ->
                        appendSubtitleSegment(seg)
                        addSegment(seg)
                    },
                    onPlayableReady = { localPath ->
                        _audioTrackUrl.value = null
                        _videoUrl.value = Uri.fromFile(java.io.File(localPath)).toString()
                        _mode.value = PlayerMode.LOCAL
                        LogBus.log("VM", "로컬 스트리밍 재생: $localPath")
                    },
                    onLanguageDetected = { lang -> _detectedLang.value = lang }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
                LogBus.log("LOCAL-STR", "예외: $error")
            } finally {
                flushSegments()
                val path = srt?.absolutePath
                _sttState.update {
                    it.copy(
                        running = false,
                        srtPath = path,
                        stage = if (srt != null) "done" else "error",
                        message = if (srt == null && !error.isNullOrBlank()) "오류: $error" else it.message
                    )
                }
                _streamingStt.value = false
            }
        }
    }

    fun runUrlSttStreaming(url: String) {
        // v0.8.9: 수동 URL STT 와 ExoPlayer PCM 실시간 자막이 같은 영상을 중복 STT 하지 않게 한다.
        _pcmLiveEnabled.value = false
        pcmEngine?.setActive(false)

        // 선택한 로컬 모델이 아직 설치되어 있지 않으면 스트림 자막은 Groq 클라우드로 대체한다.
        // (감지된 스트림 원탭/무음 자막 모드가 별도 설정 없이 바로 동작하도록)
        val selected = _whisperModel.value.model
        val model = if (!selected.isCloud && !_whisperModel.value.installed) {
            LogBus.log("STT", "로컬 모델(${selected.id}) 미설치 → 스트림 자막은 Groq 클라우드 사용")
            WhisperModel.GROQ
        } else selected

        // 새 스트림을 시작하면 이전 스트림 STT 작업은 취소한다(세대 번호로 이전 작업의 finally 가
        // 새 작업의 상태를 덮어쓰지 않게 보호).
        streamSttJob?.cancel()
        val gen = ++streamSttGeneration
        resetSegmentBuffer()
        clearSubtitleTrack()
        clearTranscript()
        _lastStreamInfo.value = null
        _sttState.value = SttState(running = true, stage = "start", percent = 0)
        _streamingStt.value = true

        streamSttJob = viewModelScope.launch(Dispatchers.IO) {
            var srt: java.io.File? = null
            var error: String? = null
            try {
                srt = SubtitlePipeline.runFromUrlStreaming(
                    context = getApplication(),
                    url = url,
                    model = model,
                    sourceLang = _sourceLang.value.code,
                    targetLang = "ko",
                    onProgress = { p ->
                        if (gen == streamSttGeneration) {
                            _sttState.update {
                                it.copy(stage = p.stage, percent = p.percent, message = p.message, engine = p.engine)
                            }
                            LogBus.log("STREAM", "${p.stage} ${p.percent}% ${p.message}")
                        }
                    },
                    onSegmentReady = { seg ->
                        if (gen == streamSttGeneration) {
                            appendSubtitleSegment(seg)
                            addSegment(seg)  // 기존 STT 결과 리스트에도 추가
                        }
                    },
                    onPlayableReady = {
                        if (gen == streamSttGeneration) {
                            // Local 모드 전환 + 첫 자막과 함께 재생 시작
                            val info = _lastStreamInfo.value
                            val playUrl = info?.videoUrl
                            if (playUrl != null) {
                                _videoUrl.value = playUrl
                                _mode.value = PlayerMode.LOCAL
                                LogBus.log("VM", "스트리밍 재생 시작")
                            } else {
                                LogBus.log("VM", "재생 URL 없음 (오디오 전용 스트림)")
                            }
                        }
                    },
                    onStreamInfo = { info ->
                        _lastStreamInfo.value = info
                        LogBus.log("URL", "제목: ${info.title}, ${info.durationSec}초")
                    },
                    onLanguageDetected = { lang ->
                        if (gen == streamSttGeneration) _detectedLang.value = lang
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
                LogBus.log("STREAM", "예외: $error")
            } finally {
                if (gen == streamSttGeneration) {
                    flushSegments()
                    val path = srt?.absolutePath
                    _sttState.update {
                        it.copy(
                            running = false,
                            srtPath = path,
                            stage = if (srt != null) "done" else "error",
                            message = if (srt == null && !error.isNullOrBlank()) "오류: $error" else it.message
                        )
                    }
                    _streamingStt.value = false
                }
            }
        }
    }

    fun setSubtitleOffset(sec: Float) {
        val v = sec.coerceIn(-3f, 3f)
        _subtitleOffset.value = v
        LogBus.log("VM", "자막 오프셋: %.1f초".format(v))
    }

    fun setSubtitleSize(size: Float) {
        _subtitleSize.value = size.coerceIn(0.03f, 0.12f)
    }

    fun toggleSubtitle() {
        val next = !_subtitleEnabled.value
        _subtitleEnabled.value = next
        if (!next) {
            // 자막 OFF: PCM 수집·STT 를 멈추고 표시 중이던 자막을 지운다.
            _pcmLiveEnabled.value = false
            pcmEngine?.setActive(false)
            _subtitle.value = SubtitleCue()
            _liveCaption.update { it.copy(active = false, stage = "", message = "") }
        } else if (_mode.value == PlayerMode.LOCAL && _videoUrl.value.startsWith("http") && !_streamingStt.value) {
            // 자막을 다시 켜면(이미 첫 자막이 나온 뒤일 수도 있음) PCM 실시간 자막을 재개한다.
            // 수동 STT 타임라인(subtitleTrack)과 겹쳐 이중 오버레이가 되지 않게 비운다.
            clearSubtitleTrack()
            _pcmLiveEnabled.value = true
        }
    }

    fun setSourceLang(lang: SttSourceLang) {
        _sourceLang.value = lang
        _detectedLang.value = null
        // LiveSttEngine 은 sourceLangProvider 로 _sourceLang 을 매 발화마다 읽으므로 즉시 반영된다.
        LogBus.log("VM", "sourceLang=${lang.code}")
    }

    // ============ 외부 배속 보정 ============
    fun setSpeedCorrection(speed: Float) {
        // StretchPrefs.save → SpeedCorrection.update → speedListener 가 Flow/엔진/플로팅 창까지 즉시 동기화
        val v = StretchPrefs.save(getApplication(), speed)
        _speedCorrection.value = v
        FloatingSubtitleService.syncSpeedCorrection(v)
        LogBus.log("VM", "배속 보정 ${SpeedCorrection.buttonLabel(v)}")
    }

    fun cycleSpeedCorrection() {
        setSpeedCorrection(SpeedCorrection.next(_speedCorrection.value))
    }

    // ============ 무음 자막 모드 / 감지된 미디어 스트림 ============
    /** 무음 자막 모드 토글. 켜면 스피커 출력을 0으로 두고 스트림 원음 STT 로 자막을 만든다. */
    fun setSilentSubtitleMode(on: Boolean) {
        _silentSubtitleMode.value = on
        LogBus.log("VM", "무음 자막 모드 ${if (on) "ON" else "OFF"}")
        if (on) {
            val url = _videoUrl.value
            if (_mode.value == PlayerMode.LOCAL && url.startsWith("http") && _subtitleEnabled.value) {
                // v0.8.9: URL 전체 다운로드 STT 대신 ExoPlayer 실시간 PCM 자막을 바로 켠다(중복 STT 방지).
                if (_streamingStt.value) {
                    streamSttJob?.cancel()
                    streamSttJob = null
                    streamSttGeneration++
                    _streamingStt.value = false
                    _sttState.update { it.copy(running = false) }
                }
                if (!_pcmLiveEnabled.value) {
                    clearSubtitleTrack()
                    LogBus.log("VM", "무음 자막 모드 → ExoPlayer 실시간 PCM 자막 시작")
                    _pcmLiveEnabled.value = true
                }
            }
        }
    }

    fun toggleSilentSubtitleMode() {
        setSilentSubtitleMode(!_silentSubtitleMode.value)
    }

    /** WebView/브라우저에서 감지된 미디어 스트림 URL 등록 (미디어가 아니거나 중복이면 무시).
     * v0.9.0: 통합 매니페스트(.m3u8/.mpd) 최우선, 오디오 전용(/a/, a1.mp4 등)은 detectedAudioUrl 에
     * 보관하고 비디오 스트림과 페어링한다. loops/ 루프 영상은 본편 비디오가 있으면 후순위로 무시한다. */
    fun onMediaUrlDetected(url: String, pageUrl: String? = null, userAgent: String? = null) {
        // v0.9.1: shouldInterceptRequest(백그라운드 스레드)와 JS 브리지(메인 스레드)가 동시에 호출할 수 있어
        // mediaDetectLock 으로 읽기-변경-쓰기를 직렬화한다. 어떤 예외도 앱을 죽이지 않게 여기서 막는다.
        try {
            val outcome = MediaDetectionCoordinator.detect(
                lock = mediaDetectLock,
                current = { MediaUrlUtils.StreamSelection(_detectedMediaUrl.value, _detectedAudioUrl.value) },
                write = { sel ->
                    _detectedMediaUrl.value = sel.videoUrl
                    _detectedAudioUrl.value = sel.audioUrl
                },
                rawUrl = url
            ) ?: return
            val info = outcome.info
            // v0.9.5: 스트림 감지 컨텍스트(Referer/Origin/UA)를 기록한다. 같은 스트림 재감지라도 최신 페이지·UA 로 갱신.
            _streamRequestContext.value = StreamRequestContext(
                streamUrl = url.trim(),
                pageUrl = pageUrl?.trim()?.takeIf { it.isNotEmpty() },
                userAgent = userAgent?.trim()?.takeIf { it.isNotEmpty() }
            )
            if (!outcome.changedVideo && !outcome.changedAudio) {
                // 같은 스트림 재감지(쿼리만 다른 경우 포함) 또는 루프/매니페스트에 밀린 스트림.
                if (outcome.ignoredLoop) {
                    LogBus.log("VM", "루프 영상 후순위 무시: ${info.normalizedUrl.take(80)}")
                }
                return
            }
            val next = outcome.selection
            val roleLabel = when (info.role) {
                MediaUrlUtils.MediaStreamRole.MANIFEST -> "통합 매니페스트"
                MediaUrlUtils.MediaStreamRole.VIDEO -> if (info.isLoop) "비디오(루프·후순위)" else "비디오"
                MediaUrlUtils.MediaStreamRole.AUDIO -> "오디오 전용"
                MediaUrlUtils.MediaStreamRole.UNKNOWN -> "미디어"
            }
            val paired = if (next.videoUrl != null && next.pairedAudioUrl != null) " + 오디오 페어링" else ""
            LogBus.log("VM", "미디어 스트림 감지[$roleLabel]$paired: ${info.normalizedUrl.take(120)}")
        } catch (t: Throwable) {
            LogBus.log("VM", "미디어 스트림 감지 처리 예외: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun clearDetectedMediaUrl() {
        synchronized(mediaDetectLock) {
            _detectedMediaUrl.value = null
            _detectedAudioUrl.value = null
        }
    }

    // ============ v0.9.5: 내장 브라우저 광고 차단 ON/OFF ============
    fun setAdBlockEnabled(enabled: Boolean) {
        val app = getApplication<Application>()
        WebPrefs.setAdBlockEnabled(app, enabled)
        _adBlockEnabled.value = enabled
        LogBus.log("VM", "광고 차단 ${if (enabled) "ON" else "OFF"}")
    }

    fun toggleAdBlock() {
        setAdBlockEnabled(!_adBlockEnabled.value)
    }

    // ============ v0.9.6: 문맥 이어 번역 ON/OFF ============
    fun setSentenceContextEnabled(enabled: Boolean) {
        val app = getApplication<Application>()
        SubtitleStylePrefs.setSentenceContextEnabled(app, enabled)
        _sentenceContextEnabled.value = enabled
        LogBus.log("VM", "문맥 이어 번역 ${if (enabled) "ON" else "OFF"}")
    }

    fun toggleSentenceContext() {
        setSentenceContextEnabled(!_sentenceContextEnabled.value)
    }

    // ============ v0.9.9: 번역 방식(하이브리드/온라인/로컬) ============
    fun setTranslationMode(mode: TranslationMode) {
        val app = getApplication<Application>()
        SubtitleStylePrefs.saveTranslationMode(app, mode)
        _translationMode.value = mode
        LogBus.log("VM", "번역 방식 ${mode.label} (${mode.name})")
    }

    fun cycleTranslationMode() {
        setTranslationMode(_translationMode.value.next())
    }

    /** v0.9.6: 재생 시크 시 대기 중인 문맥/버퍼를 비워 이전 위치 문장과 잘못 합치지 않게 한다. */
    fun onPlaybackSeek() {
        try {
            pcmEngine?.onSeek()
        } catch (_: Throwable) {
        }
    }

    /**
     * 감지된/직접 미디어 URL 을 앱 내 ExoPlayer 로 원탭 재생한다.
     * silent=true 면 스피커(플레이어) 볼륨을 0으로 두고, ExoPlayer 가 디코딩하는 원본 PCM 을
     * TeeAudioProcessor 로 실시간 수집해 자막을 만든다(볼륨 0·기기 미디어 볼륨 0 이어도 자막 생성).
     */
    fun playMediaInApp(url: String, silent: Boolean = true, restart: Boolean = false) {
        // v0.9.1: 재생 클릭 경로에서 발생하는 모든 예외를 앱 크래시 대신 로그로 남긴다.
        try {
            val target = url.trim()
            if (!MediaUrlUtils.isValidPlaybackUrl(target)) {
                LogBus.log("VM", "앱 내 플레이어 재생 무시: 유효하지 않은 스트림 URL")
                return
            }
            // v0.9.0: 같은 페이지에서 비디오와 함께 감지된 분리 오디오 URL 을 페어링해 ExoPlayerBox 로 넘긴다.
            val pairedAudio = synchronized(mediaDetectLock) {
                val detectedVideo = _detectedMediaUrl.value
                val audioCandidate = if (detectedVideo == null ||
                    MediaUrlUtils.normalizeUrl(detectedVideo) == MediaUrlUtils.normalizeUrl(target)
                ) _detectedAudioUrl.value else null
                _detectedMediaUrl.value = null
                _detectedAudioUrl.value = null
                MediaUrlUtils.pairAudioUrl(target, audioCandidate)
                    ?.takeIf { MediaUrlUtils.isValidPlaybackUrl(it) }
            }
            _audioTrackUrl.value = pairedAudio
            _silentSubtitleMode.value = silent
            // v0.9.3: 최근 시청/이어보기 — 저장된 위치가 있으면 그 지점부터 재생한다.
            val saved = if (restart) null else ResumePrefs.find(getApplication(), target)
            val resumePos = if (restart) 0L else ResumePrefs.resumePosition(getApplication(), target)
            currentMediaTitle = saved?.title?.trim().orEmpty().ifBlank { MediaUrlUtils.displayName(target) }
            currentDurationMs = saved?.durationMs ?: 0L
            lastSavedPositionMs = resumePos
            lastPositionSaveAt = System.currentTimeMillis()
            _resumeStartPositionMs.value = resumePos
            _resumeBannerMs.value = resumePos
            if (restart) _playRestartToken.update { it + 1 }
            _videoUrl.value = target
            _mode.value = PlayerMode.LOCAL
            // v0.8.8: STT 결과 패널/펼친 도구 카드를 닫아 ExoPlayerBox 영상이 바로 보이게 한다.
            _videoRevealSignal.update { it + 1 }

            // v0.9.3: 새 영상은 대본 세션을 새로 시작한다.
            clearTranscript()

            // v0.8.9: URL 전체 다운로드 스트리밍 STT(기존 runUrlSttStreaming)는 취소하고
            // ExoPlayer 실시간 PCM 자막을 우선 사용한다(중복 STT 호출 방지).
            streamSttJob?.cancel()
            streamSttJob = null
            streamSttGeneration++
            _streamingStt.value = false
            resetSegmentBuffer()
            clearSubtitleTrack()
            _lastStreamInfo.value = null
            _subtitle.value = SubtitleCue()
            _sttState.value = SttState()
            _liveCaption.value = LiveCaptionState()

            val pcm = _subtitleEnabled.value
            _pcmLiveEnabled.value = pcm
            if (!pcm) pcmEngine?.setActive(false)
            val audioLabel = pairedAudio?.let { "분리오디오=${MediaUrlUtils.displayName(it)}" } ?: "분리오디오=없음"
            val resumeLabel = if (resumePos > 0L) ", 이어보기 ${ResumePolicy.formatClock(resumePos)}" else ""
            LogBus.log("VM", "앱 내 플레이어 재생: ${target.take(100)} ($audioLabel, 무음=$silent, PCM실시간자막=$pcm$resumeLabel)")
        } catch (t: Throwable) {
            LogBus.log("VM", "앱 내 플레이어 재생 처리 예외: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun runLocalStt(uri: Uri) {
        if (_sttState.value.running) return
        val model = _whisperModel.value.model
        if (!model.isCloud && !_whisperModel.value.installed) {
            LogBus.log("STT", "로컬 모델 미설치")
            _sttState.update { it.copy(stage = "error", message = "로컬 모델 미설치") }
            return
        }

        resetSegmentBuffer()
        _sttState.value = SttState(running = true, stage = "start", percent = 0)

        viewModelScope.launch(Dispatchers.IO) {
            var srt: java.io.File? = null
            var error: String? = null
            try {
                srt = SubtitlePipeline.run(
                    context = getApplication(),
                    sourceUri = uri,
                    model = model,
                    sourceLang = _sourceLang.value.code,
                    targetLang = "ko",
                    onProgress = { p ->
                        _sttState.update {
                            it.copy(stage = p.stage, percent = p.percent, message = p.message, engine = p.engine)
                        }
                        LogBus.log("STT", "${p.stage} ${p.percent}% ${p.message}")
                    },
                    onSegment = { seg -> addSegment(seg) },
                    onLanguageDetected = { lang -> _detectedLang.value = lang }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
                LogBus.log("STT", "예외: $error")
            } finally {
                flushSegments()
                val path = srt?.absolutePath
                _sttState.update {
                    it.copy(
                        running = false,
                        srtPath = path,
                        stage = if (srt != null) "done" else "error",
                        message = if (srt == null && !error.isNullOrBlank()) "오류: $error" else it.message
                    )
                }
            }
        }
    }

    fun runUrlStt(url: String) {
        if (_sttState.value.running) return
        val model = _whisperModel.value.model
        if (!model.isCloud && !_whisperModel.value.installed) {
            LogBus.log("STT", "로컬 모델 미설치")
            _sttState.update { it.copy(stage = "error", message = "로컬 모델 미설치") }
            return
        }

        resetSegmentBuffer()
        _lastStreamInfo.value = null
        _sttState.value = SttState(running = true, stage = "start", percent = 0)

        viewModelScope.launch(Dispatchers.IO) {
            var srt: java.io.File? = null
            var error: String? = null
            try {
                srt = SubtitlePipeline.runFromUrl(
                    context = getApplication(),
                    url = url,
                    model = model,
                    sourceLang = _sourceLang.value.code,
                    targetLang = "ko",
                    onProgress = { p ->
                        _sttState.update {
                            it.copy(stage = p.stage, percent = p.percent, message = p.message, engine = p.engine)
                        }
                        LogBus.log("URL", "${p.stage} ${p.percent}% ${p.message}")
                    },
                    onSegment = { seg -> addSegment(seg) },
                    onStreamInfo = { info ->
                        LogBus.log("URL", "제목: ${info.title}, ${info.durationSec}초")
                        _lastStreamInfo.value = info
                    },
                    onLanguageDetected = { lang -> _detectedLang.value = lang }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
                LogBus.log("URL", "예외: $error")
            } finally {
                flushSegments()
                val path = srt?.absolutePath
                _sttState.update {
                    it.copy(
                        running = false,
                        srtPath = path,
                        stage = if (srt != null) "done" else "error",
                        message = if (srt == null && !error.isNullOrBlank()) "오류: $error" else it.message
                    )
                }
            }
        }
    }

    fun playLastStream() {
        val info = _lastStreamInfo.value ?: return
        val playUrl = info.videoUrl ?: return
        _audioTrackUrl.value = null
        _videoUrl.value = playUrl
        _mode.value = PlayerMode.LOCAL
    }

    @Volatile
    private var streamSttGeneration: Int = 0
    private var streamSttJob: Job? = null

    fun clearStt() {
        resetSegmentBuffer()
        clearTranscript()
        _sttState.value = SttState()
        _streamingStt.value = false
        _detectedLang.value = null
        _subtitle.value = SubtitleCue()
        if (_mode.value == PlayerMode.LOCAL && _subtitleEnabled.value && _videoUrl.value.startsWith("http")) {
            clearSubtitleTrack()
            _pcmLiveEnabled.value = true
        }
    }

    // ============ 캡처/웹 ============
    private fun refreshModelStatus() {
        val lang = _modelStatus.value.language
        val installed = ModelDownloader.isInstalled(getApplication(), lang)
        _modelStatus.update { it.copy(installed = installed, error = null) }
        // 실시간 캡처(LiveSttEngine)는 Groq Whisper 를 쓰므로 Vosk 모델 설치 여부와 무관하게
        // 항상 파이프라인을 준비한다. (모델 미설치 상태에서도 원탭 외부 자막이 바로 동작)
        createPipeline(lang)
    }

    private fun createPipeline(lang: SttLanguage) {
        pipeline?.close()
        pipeline = TranslationPipeline(
            context = getApplication(),
            language = lang,
            sourceLangProvider = { _sourceLang.value.code },
            // v0.9.5: 외부 브라우저/앱 실시간 자막에도 SenseVoice 오프라인·Silero VAD 적용
            senseVoiceInstalled = { _senseVoice.value.installed },
            senseVoiceTranscribe = { samples, src ->
                SenseVoiceRuntime.transcribe(getApplication(), samples, src)
            },
            sttModeProvider = { _senseVoice.value.mode },
            vadHintFactory = { SileroVadHint.createIfAvailable(getApplication()) },
            sentenceContextEnabled = { _sentenceContextEnabled.value },
            hybridRunner = HybridTranslator.runner,
            translationModeProvider = { _translationMode.value },
            onSegment = { original, translated, merged -> recordPipelineTranscript(original, translated, merged) }
        ) { original, translated, isFinal ->
            _subtitle.value = SubtitleCue(original, translated, isFinal)
        }
        pipeline?.setSpeedCorrection(_speedCorrection.value)
    }

    fun selectLanguage(lang: SttLanguage) {
        _modelStatus.update { it.copy(language = lang, progress = 0f, error = null) }
        refreshModelStatus()
    }

    fun downloadModel() {
        val lang = _modelStatus.value.language
        if (_modelStatus.value.downloading) return
        _modelStatus.update { it.copy(downloading = true, progress = 0f, error = null) }
        viewModelScope.launch {
            val ok = ModelDownloader.download(getApplication(), lang) { p ->
                _modelStatus.update { it.copy(progress = p.coerceIn(0f, 1f)) }
            }
            if (ok) {
                _modelStatus.update { it.copy(downloading = false, installed = true, progress = 1f) }
                createPipeline(lang)
            } else {
                _modelStatus.update { it.copy(downloading = false, error = "다운로드 실패") }
            }
        }
    }

    fun startCapture(resultCode: Int, data: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, AudioCaptureService::class.java).apply {
            putExtra(AudioCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(AudioCaptureService.EXTRA_RESULT_DATA, data)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(intent)
        else ctx.startService(intent)
        _captureOn.value = true
    }

    /**
     * 외부 브라우저/앱용 원탭 라이브 자막 모드.
     * 오버레이 권한 확인(화면단) → MediaProjection 승인 직후 이 함수가 호출되면
     * 시스템 오디오 캡처 + 플로팅 자막창 + 선택한 언어/배속 보정을 한 번에 시작한다.
     */
    fun startExternalLive(resultCode: Int, data: Intent) {
        val ctx = getApplication<Application>()
        pipeline?.setSpeedCorrection(_speedCorrection.value)
        startCapture(resultCode, data)
        if (OverlayPermissionHelper.canDrawOverlays(ctx)) {
            FloatingSubtitleService.start(ctx)
            _externalLiveOn.value = true
            LogBus.log(
                "LIVE",
                "외부 브라우저/앱 실시간 자막 시작 (lang=${_sourceLang.value.code}, 보정=${SpeedCorrection.buttonLabel(_speedCorrection.value)})"
            )
        } else {
            LogBus.log("LIVE", "오버레이 권한 없음 — 플로팅 자막창을 띄울 수 없습니다")
        }
    }

    fun stopCapture() {
        val ctx = getApplication<Application>()
        ctx.stopService(Intent(ctx, AudioCaptureService::class.java))
        if (_externalLiveOn.value) {
            FloatingSubtitleService.stop(ctx)
            _externalLiveOn.value = false
        }
        pipeline?.reset()
        _captureOn.value = false
        _rawLevel.value = 0f
        _outLevel.value = 0f
    }

    fun setMode(m: PlayerMode) {
        val prev = _mode.value
        _mode.value = m
        // v0.8.8: LOCAL 로 전환하면 영상이 가려지지 않도록 패널/도구를 닫는다.
        if (m == PlayerMode.LOCAL && prev != PlayerMode.LOCAL) {
            _videoRevealSignal.update { it + 1 }
            // v0.8.9: LOCAL 진입 시 조건(무음 모드 또는 자막 없음)이 맞으면 PCM 실시간 자막 자동 시작
            if (_subtitleEnabled.value && _videoUrl.value.startsWith("http") &&
                (_silentSubtitleMode.value || _sttState.value.segments.isEmpty()) && !_streamingStt.value
            ) {
                clearSubtitleTrack()
                _pcmLiveEnabled.value = true
            }
        }
        if (m == PlayerMode.WEBVIEW && _pcmLiveEnabled.value) {
            _pcmLiveEnabled.value = false
            pcmEngine?.setActive(false)
        }
    }
    fun setSpeed(s: Float) { _speed.value = s.coerceIn(0.25f, 4.0f) }
    fun updateSubtitle(cue: SubtitleCue) { _subtitle.value = cue }
    fun setVideoUrl(url: String) { _videoUrl.value = url }
    fun setVideoFound(found: Boolean) { _videoFound.value = found }
    fun onUrlInputChange(text: String) { _urlInput.value = text }
    fun onJsLog(msg: String) { LogBus.log("JS", msg) }

    fun navigateToInput() {
        val target = WebUrlUtils.normalizeAddressInput(_urlInput.value)
        if (target.isEmpty()) return
        synchronized(mediaDetectLock) {
            _detectedMediaUrl.value = null
            _detectedAudioUrl.value = null
        }
        // http/https + WebView 내부 URL(about:/data:/blob:)만 직접 로드한다.
        // intent:// · market:// · tel: · mailto: 등은 스킴 필터가 처리하므로 여기서는 막는다.
        if (!WebUrlUtils.isHttpUrl(target) && !WebUrlUtils.isInternalUrl(target)) {
            LogBus.log("WEB", "지원하지 않는 주소 형식: ${target.take(60)}")
            return
        }
        _loadUrl.value = target
        _currentUrl.value = target
        _urlInput.value = target
        pipeline?.reset()
    }

    fun onWebViewUrlChanged(url: String) {
        val prev = _currentUrl.value
        _currentUrl.value = url
        _urlInput.value = url
        // 다른 페이지로 이동했을 때만(onPageStarted 등) 이전 페이지에서 감지된 미디어 스트림
        // (비디오·분리 오디오) 안내를 지운다. 같은 URL 의 onPageFinished/히스토리 콜백에서는 유지.
        if (prev != url) {
            synchronized(mediaDetectLock) {
                if (_detectedMediaUrl.value != null) _detectedMediaUrl.value = null
                if (_detectedAudioUrl.value != null) _detectedAudioUrl.value = null
            }
        }
    }

    fun onAudioChunk(samples: FloatArray) {
        pipeline?.push(samples, sampleRate = 48000)
    }

    override fun onCleared() {
        super.onCleared()
        SpeedCorrection.removeListener(speedListener)
        SubtitleStylePrefs.removeListener(styleListener)
        pipeline?.close()
        pipeline = null
        senseVoiceJob?.cancel()
        senseVoiceJob = null
        senseVoiceWorkObserver?.cancel()
        senseVoiceWorkObserver = null
        // v0.9.10: SenseVoice 다운로드 WorkManager 작업은 여기서 취소하지 않는다 — 앱을 닫아도 이어서 진행.
        pcmEngine?.close()
        pcmEngine = null
        // v0.9.5: SenseVoice 네이티브 인식기 메모리 해제
        try {
            SenseVoiceRuntime.release()
        } catch (_: Throwable) {
        }
        AudioCaptureService.onSamples = null
        AudioCaptureService.onRawLevel = null
        AudioCaptureService.onLevel = null
    }
}
