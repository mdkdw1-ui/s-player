package com.mdkdw1.splayer

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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

data class WhisperModelStatus(
    val model: WhisperModel = WhisperModel.TINY,
    val installed: Boolean = false,
    val downloading: Boolean = false,
    val progress: Float = 0f,
    val error: String? = null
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

    @Volatile
    private var pipeline: TranslationPipeline? = null

    // 세그먼트 버퍼
    private val segmentBuffer = mutableListOf<SubtitlePipeline.Segment>()
    private var lastEmitAt = 0L
    private val emitThrottleMs = 300L

    init {
        refreshModelStatus()
        refreshWhisperStatus()
        refreshModelFolder()
        refreshWebData()
        LogBus.log("VM", "init")

        AudioCaptureService.onSamples = { samples, rate ->
            pipeline?.push(samples, sampleRate = rate)
        }
        AudioCaptureService.onRawLevel = { _rawLevel.value = it }
        AudioCaptureService.onLevel = { _outLevel.value = it }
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

    // ============ STT ============
    private fun resetSegmentBuffer() {
        synchronized(segmentBuffer) {
            segmentBuffer.clear()
            lastEmitAt = 0L
        }
    }

    private fun addSegment(seg: SubtitlePipeline.Segment) {
        synchronized(segmentBuffer) {
            val sorted = SubtitleTextUtils.insertSegmentSorted(segmentBuffer, seg)
            segmentBuffer.clear()
            segmentBuffer.addAll(sorted)
            val now = System.currentTimeMillis()
            if (now - lastEmitAt > emitThrottleMs) {
                lastEmitAt = now
                _sttState.update { it.copy(segments = segmentBuffer.toList()) }
            }
        }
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
        _subtitleTrack.update { track -> SubtitleTextUtils.insertSegmentSorted(track, seg) }
    }

    fun clearSubtitleTrack() {
        _subtitleTrack.value = emptyList()
    }

    fun updatePlaybackPosition(ms: Long) {
        _playbackPositionMs.value = ms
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
        if (_sttState.value.running) return
        val model = _whisperModel.value.model
        if (!model.isCloud && !_whisperModel.value.installed) {
            LogBus.log("STT", "로컬 모델 미설치")
            _sttState.update { it.copy(stage = "error", message = "로컬 모델 미설치") }
            return
        }

        resetSegmentBuffer()
        clearSubtitleTrack()
        _lastStreamInfo.value = null
        _sttState.value = SttState(running = true, stage = "start", percent = 0)
        _streamingStt.value = true

        viewModelScope.launch(Dispatchers.IO) {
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
                        _sttState.update {
                            it.copy(stage = p.stage, percent = p.percent, message = p.message, engine = p.engine)
                        }
                        LogBus.log("STREAM", "${p.stage} ${p.percent}% ${p.message}")
                    },
                    onSegmentReady = { seg ->
                        appendSubtitleSegment(seg)
                        addSegment(seg)  // 기존 STT 결과 리스트에도 추가
                    },
                    onPlayableReady = {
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
                    },
                    onStreamInfo = { info ->
                        _lastStreamInfo.value = info
                        LogBus.log("URL", "제목: ${info.title}, ${info.durationSec}초")
                    },
                    onLanguageDetected = { lang -> _detectedLang.value = lang }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: e.javaClass.simpleName
                LogBus.log("STREAM", "예외: $error")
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

    fun setSubtitleOffset(sec: Float) {
        val v = sec.coerceIn(-3f, 3f)
        _subtitleOffset.value = v
        LogBus.log("VM", "자막 오프셋: %.1f초".format(v))
    }

    fun setSubtitleSize(size: Float) {
        _subtitleSize.value = size.coerceIn(0.03f, 0.12f)
    }

    fun toggleSubtitle() {
        _subtitleEnabled.value = !_subtitleEnabled.value
    }

    fun setSourceLang(lang: SttSourceLang) {
        _sourceLang.value = lang
        _detectedLang.value = null
        LogBus.log("VM", "sourceLang=${lang.code}")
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
        _videoUrl.value = playUrl
        _mode.value = PlayerMode.LOCAL
    }

    fun clearStt() {
        resetSegmentBuffer()
        _sttState.value = SttState()
        _streamingStt.value = false
        _detectedLang.value = null
    }

    // ============ 캡처/웹 ============
    private fun refreshModelStatus() {
        val lang = _modelStatus.value.language
        val installed = ModelDownloader.isInstalled(getApplication(), lang)
        _modelStatus.update { it.copy(installed = installed, error = null) }
        if (installed) createPipeline(lang)
    }

    private fun createPipeline(lang: SttLanguage) {
        pipeline?.close()
        pipeline = TranslationPipeline(getApplication(), lang) { original, translated, isFinal ->
            _subtitle.value = SubtitleCue(original, translated, isFinal)
        }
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

    fun stopCapture() {
        val ctx = getApplication<Application>()
        ctx.stopService(Intent(ctx, AudioCaptureService::class.java))
        _captureOn.value = false
        _rawLevel.value = 0f
        _outLevel.value = 0f
    }

    fun setMode(m: PlayerMode) { _mode.value = m }
    fun setSpeed(s: Float) { _speed.value = s.coerceIn(0.25f, 4.0f) }
    fun updateSubtitle(cue: SubtitleCue) { _subtitle.value = cue }
    fun setVideoUrl(url: String) { _videoUrl.value = url }
    fun setVideoFound(found: Boolean) { _videoFound.value = found }
    fun onUrlInputChange(text: String) { _urlInput.value = text }
    fun onJsLog(msg: String) { LogBus.log("JS", msg) }

    fun navigateToInput() {
        var target = _urlInput.value.trim()
        if (target.isEmpty()) return
        if (!target.startsWith("http://") && !target.startsWith("https://")) {
            target = if (target.contains(".") && !target.contains(" ")) "https://$target"
            else "https://www.google.com/search?q=" + java.net.URLEncoder.encode(target, "UTF-8")
        }
        _loadUrl.value = target
        _currentUrl.value = target
        _urlInput.value = target
        pipeline?.reset()
    }

    fun onWebViewUrlChanged(url: String) {
        _currentUrl.value = url
        _urlInput.value = url
    }

    fun onAudioChunk(samples: FloatArray) {
        pipeline?.push(samples, sampleRate = 48000)
    }

    override fun onCleared() {
        super.onCleared()
        pipeline?.close()
        pipeline = null
        AudioCaptureService.onSamples = null
        AudioCaptureService.onRawLevel = null
        AudioCaptureService.onLevel = null
    }
}
