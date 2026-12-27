package com.mdkdw1.splayer

import android.animation.ObjectAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** v0.9.8: 플로팅 자막창도 앱 설정과 같은 3단계 표시 모드(SubtitleDisplayMode)를 사용한다. */
private typealias DisplayMode = SubtitleDisplayMode

/**
 * LiveBridge 스타일 시스템 전역 플로팅 자막 오버레이 서비스.
 * - YouTube, OTT, 웹 브라우저, 화상회의 등 어떤 앱 위에도 실시간 이중 자막 표시
 * - 드래그 위치 이동 / 글자 크기 조절(-, +) / 배경 투명도 토글 / 원문·번역 표시 모드 전환
 * - 터치 잠금 모드: 영상 조작을 방해하지 않음 (알림에서 해제)
 * - 설정(글자 크기/배경/표시 모드)은 서비스 재시작 후에도 유지
 * - 1.5x 이상 배속 재생 시 다음 줄 미리보기 표시 지원
 * - LiveBridge 스타일 문맥 이어보기: 새 문장이 확정(isFinal=true)되면 직전 확정 번역문 1줄을
 *   흐릿한 이전 문맥 줄(↳ …)로 위에 잠시 유지해 대화·뉴스 흐름을 이어 준다 (SubtitleHistoryBuffer).
 * - 외부 브라우저/앱 배속 재생 보정 버튼(1.0x → 1.25x → 1.5x → 2.0x → 2.5x → 3.0x → 4.0x 순환, SharedPreferences 저장)
 * - 무음/광고/다음 영상 전환에도 사라지지 않고 유지되며, 소리가 없을 땐 헤더에 "소리 대기 중..." 상태만
 *   조용히 표시하고 직전 자막은 그대로 둔다. 새 소리가 들리면 즉시 새 자막으로 갱신된다.
 */
class FloatingSubtitleService : Service() {

    private data class PendingCue(
        val original: String,
        val translated: String,
        val nextPreview: String?,
        val playbackSpeed: Float,
        val isFinal: Boolean,
        /** v0.9.6: 문맥 이어 번역으로 합쳐진 결과 — 히스토리의 직전 확정 줄을 교체한다. */
        val replacesPrevious: Boolean = false
    )

    companion object {
        private const val TAG = "FloatingSub"
        private const val CHANNEL_ID = "splayer_overlay"
        private const val NOTIF_ID = 1002
        private const val PREFS = "splayer_overlay_prefs"

        const val ACTION_STOP = "com.mdkdw1.splayer.ACTION_STOP_OVERLAY"
        const val ACTION_UNLOCK = "com.mdkdw1.splayer.ACTION_UNLOCK_OVERLAY"

        /** 플로팅 로그 뷰 가시 영역에 보이는 최근 로그 줄 수 (대략 12~15줄). */
        const val LOG_VIEW_LINE_COUNT = 14
        private const val LOG_BUFFER_LINES = 80

        /** 이전 문맥 줄(↳ …)을 유지하는 시간(ms). 새 자막이 오면 다시 갱신·연장된다. */
        const val CONTEXT_HOLD_MS = 6000L
        /** 이전 문맥 줄 기본 알파(흐릿하게). */
        const val CONTEXT_ALPHA = 0.62f
        const val CONTEXT_PREFIX = "↳ "

        @Volatile
        private var pendingStatus: String? = null

        @Volatile
        private var pendingLiveStage: String = ""
        @Volatile
        private var pendingLiveStageMessage: String = ""

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var instance: FloatingSubtitleService? = null

        @Volatile
        private var pendingCue: PendingCue? = null

        fun start(context: Context) {
            if (!OverlayPermissionHelper.canDrawOverlays(context)) {
                LogBus.log(TAG, "오버레이 권한 없음")
                return
            }
            if (isRunning) return
            val intent = Intent(context, FloatingSubtitleService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /**
         * 캡처 오류/권한 상태를 플로팅 자막창 헤더 배지에 표시한다.
         * 예: "권한 필요" (RECORD_AUDIO 미승인), "캡처 생성 오류" 등. null 이면 배지 숨김.
         */
        fun setStatus(status: String?) {
            pendingStatus = status
            val svc = instance ?: return
            svc.mainHandler.post { svc.applyStatus(status) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingSubtitleService::class.java))
        }

        /**
         * 음성 입력이 잠시 없을 때 헤더에 "소리 대기 중..." 상태만 조용히 표시한다.
         * (자막 텍스트/창은 사라지지 않으며, 새 자막이 오면 자동으로 해제된다.)
         */
        fun setIdle(waiting: Boolean) {
            val svc = instance ?: return
            svc.mainHandler.post { svc.applyIdle(waiting) }
        }

        /**
         * 플레이어 화면 카드 등에서 배속 보정 값이 바뀌면 실행 중인 플로팅 창 버튼도 즉시 동기화한다.
         */
        fun syncSpeedCorrection(speed: Float) {
            val svc = instance ?: return
            svc.mainHandler.post {
                svc.speedCorrection = SpeedCorrection.normalize(speed)
                svc.applySpeedButton()
            }
        }

        /**
         * v0.9.3: 플로팅 자막창 헤더에도 실시간 자막 엔진 상태(듣는 중/인식 중/번역 중/오류)를 표시한다.
         */
        fun updateLiveStage(stage: String, message: String = "") {
            pendingLiveStage = stage
            pendingLiveStageMessage = message
            val svc = instance ?: return
            svc.mainHandler.post { svc.applyLiveStage(stage, message) }
        }

        /**
         * v0.9.3: 플레이어 화면의 자막 스타일(이중 자막 토글·줄 수)을 실행 중인 플로팅 창과 동기화한다.
         * v0.9.8: 3단계 표시 모드(원문+번역 / 번역만 / 원문만)를 그대로 반영하고 마지막 자막을 다시 그린다.
         */
        fun syncSubtitleStyle(style: SubtitleStyleConfig) {
            val svc = instance ?: return
            svc.mainHandler.post {
                try {
                    val s = style.normalized()
                    svc.maxLines = s.maxLines.coerceIn(1, 4)
                    svc.applyMaxLines()
                    val modeChanged = svc.displayMode != s.displayMode
                    svc.displayMode = s.displayMode
                    svc.modeBtn?.text = svc.modeLabel()
                    if (modeChanged) {
                        svc.lastCue?.let { svc.renderCue(it) }
                        svc.applyDisplayMode()
                        svc.showContextLine(svc.lastContextText)
                    }
                    svc.savePrefs()
                } catch (t: Throwable) {
                    LogBus.log(TAG, "스타일 동기화 예외: ${t.message}")
                }
            }
        }

        /**
         * 실시간 캡처 또는 배속 재생 ExoPlayer 에서 호출하여 플로팅 자막 즉시 갱신.
         */
        fun updateCue(
            original: String,
            translated: String,
            nextPreview: String? = null,
            playbackSpeed: Float = 1.0f,
            isFinal: Boolean = true,
            replacesPrevious: Boolean = false
        ) {
            val cue = PendingCue(original, translated, nextPreview, playbackSpeed, isFinal, replacesPrevious)
            pendingCue = cue
            instance?.postUpdate(cue)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    // LiveBridge 스타일 문맥 이어보기: 최근 확정 문장 링버퍼 (중복 방지 포함)
    private val historyBuffer = SubtitleHistoryBuffer()
    private var lastContextText: String? = null

    // 이전 문맥 줄을 잠시 유지한 뒤 부드럽게 사라지게 하는 페이드 런
    private val contextFadeRunnable = object : Runnable {
        override fun run() {
            val tv = previousContextTextView ?: return
            tv.animate().cancel()
            tv.animate().alpha(0f).setDuration(500).withEndAction {
                if (previousContextTextView === tv) {
                    tv.visibility = View.GONE
                    tv.alpha = CONTEXT_ALPHA
                }
            }.start()
        }
    }

    // LogBus 리스너: 어느 스레드에서 로그가 찍히든 메인 스레드에서 플로팅 로그 뷰를 즉시 갱신한다.
    private val logListener: (List<String>) -> Unit = { lines ->
        mainHandler.post { if (logVisible) updateLogView(lines) }
    }

    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var windowRootView: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null

    private var headerBar: LinearLayout? = null
    private var titleView: TextView? = null
    private var controlsScroll: HorizontalScrollView? = null
    private var slimToggleBtn: TextView? = null
    private var originalTextView: TextView? = null
    private var previousContextTextView: TextView? = null
    private var translatedTextView: TextView? = null
    private var nextPreviewTextView: TextView? = null
    private var speedBadgeView: TextView? = null
    private var waitingView: TextView? = null
    private var speedBtn: TextView? = null
    private var modeBtn: TextView? = null
    private var opacityBtn: TextView? = null
    private var lockBtn: TextView? = null
    private var statusBadgeView: TextView? = null
    private var logToggleBtn: TextView? = null
    private var widthDownBtn: TextView? = null
    private var widthUpBtn: TextView? = null
    private var windowOpacityBtn: TextView? = null
    private var maxLinesBtn: TextView? = null
    private var liveStageView: TextView? = null
    private var feedbackView: TextView? = null
    private var liveStageAnimator: ObjectAnimator? = null
    private var logPanel: LinearLayout? = null
    private var logScroll: ScrollView? = null
    private var logTextView: TextView? = null
    private var logCountView: TextView? = null

    private var fontSizeSp: Float = 18f
    private var bgAlpha: Int = 205 // 0~255
    private var displayMode: DisplayMode = DisplayMode.DUAL
    /** v0.9.8: 표시 모드가 바뀔 때 마지막 자막을 다시 그리기 위해 보관한다. */
    private var lastCue: PendingCue? = null
    private var touchLocked: Boolean = false
    // 컨트롤 헤더를 접어 자막만 깔끔하게 보는 슬림 모드 (SharedPreferences 저장)
    private var slimMode: Boolean = false
    // 실시간 로그 콘솔 표시 여부 (SharedPreferences 저장, 기본 OFF → [로그] 캡슐 원탭 ON)
    private var logVisible: Boolean = false
    // 외부 브라우저/앱 배속 재생 역배속 보정 값 (1.0x ~ 4.0x)
    private var speedCorrection: Float = 1.0f
    private var idleWaiting: Boolean = false
    // v0.9.3: 리사이즈·투명도·스냅·줄 수·실시간 상태 피드백
    private var windowWidthFraction: Float = FloatingWindowPolicy.DEFAULT_WIDTH_FRACTION
    private var windowOpacity: Float = FloatingWindowPolicy.DEFAULT_OPACITY
    private var snapSide: FloatingWindowPolicy.SnapSide = FloatingWindowPolicy.SnapSide.CENTER
    private var maxLines: Int = FloatingWindowPolicy.DEFAULT_MAX_LINES
    private var liveStage: String = ""
    private var liveStageMessage: String = ""

    private val feedbackHideRunnable = Runnable {
        feedbackView?.let { tv ->
            tv.animate().cancel()
            tv.animate().alpha(0f).setDuration(250).withEndAction {
                if (feedbackView === tv) tv.visibility = View.GONE
            }.start()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        isRunning = true
        loadPrefs()
        startForegroundCompat()
        setupOverlayWindow()
        LogBus.addListener(logListener)
        pendingCue?.let { postUpdate(it) }
        // v0.9.3: 마지막 실시간 상태 복원
        applyLiveStage(pendingLiveStage.ifBlank { liveStage }, pendingLiveStageMessage.ifBlank { liveStageMessage })
        LogBus.log(TAG, "플로팅 자막창 시작")
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UNLOCK -> {
                setTouchLocked(false)
            }
        }
        return START_STICKY
    }

    private fun loadPrefs() {
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        fontSizeSp = p.getFloat("font_size", 18f).coerceIn(12f, 32f)
        bgAlpha = p.getInt("bg_alpha", 205).coerceIn(0, 255)
        displayMode = if (SubtitleStylePrefs.hasStoredDisplayMode(this)) {
            // v0.9.8: 표시 모드의 단일 저장소는 splayer_style — 앱 설정과 항상 같은 값을 쓴다.
            SubtitleStylePrefs.load(this).displayMode
        } else {
            // 이전 버전에서 플로팅 창 버튼으로만 저장한 값(splayer_overlay_prefs)을 이어받는다.
            try {
                SubtitleDisplayMode.fromName(p.getString("display_mode", SubtitleDisplayMode.DUAL.name))
            } catch (_: Exception) {
                SubtitleDisplayMode.DUAL
            }
        }
        // 역배속 보정 값 복원 (같은 prefs 파일의 speed_correction 키, 전역 SpeedCorrection.current 에도 반영)
        speedCorrection = StretchPrefs.load(this)
        slimMode = p.getBoolean("slim_mode", false)
        logVisible = p.getBoolean("show_log", false)
        // v0.9.3: 리사이즈·투명도·스냅·줄 수 복원
        windowWidthFraction = FloatingWindowPolicy.clampWidthFraction(
            p.getFloat("width_fraction", FloatingWindowPolicy.DEFAULT_WIDTH_FRACTION)
        )
        windowOpacity = p.getFloat("window_opacity", FloatingWindowPolicy.DEFAULT_OPACITY)
            .let { if (it.isNaN()) FloatingWindowPolicy.DEFAULT_OPACITY else it.coerceIn(0.3f, 1.0f) }
        snapSide = FloatingWindowPolicy.snapSideFromName(
            p.getString("snap_side", FloatingWindowPolicy.SnapSide.CENTER.name)
        )
        maxLines = p.getInt("max_lines", FloatingWindowPolicy.DEFAULT_MAX_LINES).coerceIn(1, 4)
    }

    private fun savePrefs() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putFloat("font_size", fontSizeSp)
            .putInt("bg_alpha", bgAlpha)
            .putString("display_mode", displayMode.name)
            .putBoolean("slim_mode", slimMode)
            .putBoolean("show_log", logVisible)
            .putFloat("width_fraction", windowWidthFraction)
            .putFloat("window_opacity", windowOpacity)
            .putString("snap_side", snapSide.name)
            .putInt("max_lines", maxLines)
            .apply()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).roundToInt()

    /** v0.8.4 고대비 다크 글래스: 딥 다크 세로 그라디언트 + 1dp 반투명 테두리. */
    private fun buildBackgroundDrawable(): GradientDrawable {
        val colors = UiStyle.glassGradient(bgAlpha).toIntArray()
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors).apply {
            shape = GradientDrawable.RECTANGLE
            // v0.9.11: 모서리를 더 둥글게(18dp) + 유리 테두리를 조금 더 선명하게
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), Color.argb(140, 165, 180, 252))
        }
    }

    /** v0.9.11: 헤더과 자막 본문 사이 얇은 그라디언트 헤어라인. */
    private fun hairlineView(): View {
        val line = View(this)
        val gd = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.argb(0, 165, 180, 252), Color.argb(110, 165, 180, 252), Color.argb(0, 255, 255, 255))
        )
        gd.cornerRadius = dp(1).toFloat()
        line.background = gd
        line.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(1)
        )
        return line
    }

    /** 반투명 캡슐 버튼 배경. */
    private fun capsuleDrawable(fill: Int, stroke: Int, radiusDp: Int = 14): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fill)
            setStroke(dp(1), stroke)
        }
    }

    private fun setupOverlayWindow() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val screenWidthPx = resources.displayMetrics.widthPixels
        val widthPx = FloatingWindowPolicy.widthPx(screenWidthPx, windowWidthFraction)
        params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = if (snapSide == FloatingWindowPolicy.SnapSide.CENTER) 0
            else FloatingWindowPolicy.snapX(snapSide, screenWidthPx, widthPx, dp(4))
            y = dp(72)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = buildBackgroundDrawable()
            setPadding(dp(14), dp(8), dp(14), dp(10))
            // 입체 외곽 그림자 (windowRootView 의 여백 안에 그려진다)
            elevation = dp(10).toFloat()
        }

        // === 상단 드래그 & 컨트롤 바 ===
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }

        val title = TextView(this).apply {
            text = "S-Player 자막"
            setTextColor(Color.rgb(165, 180, 252))
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, dp(4), 0)
        }
        titleView = title

        // 컨트롤 줄: 버튼이 늘어나도 잘리지 않도록 가로 스크롤로 감싼다.
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        speedBadgeView = TextView(this).apply {
            text = ""
            setTextColor(Color.rgb(125, 211, 252))
            textSize = 10.5f
            visibility = View.GONE
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = capsuleDrawable(Color.argb(70, 56, 189, 248), Color.argb(150, 56, 189, 248))
        }

        // 배속 순환 버튼: 1.0x → 1.25x → 1.5x → 2.0x → 2.5x → 3.0x → 4.0x → 1.0x (SharedPreferences 저장 + 엔진/VM 즉시 반영)
        speedBtn = makeControlButton(SpeedCorrection.buttonLabel(speedCorrection)) {
            speedCorrection = StretchPrefs.cycleAndSave(this@FloatingSubtitleService)
            applySpeedButton()
            LogBus.log(TAG, "배속 보정 버튼 → ${SpeedCorrection.buttonLabel(speedCorrection)}")
        }

        modeBtn = makeControlButton(modeLabel()) {
            displayMode = displayMode.next()
            modeBtn?.text = modeLabel()
            savePrefs()
            // v0.9.8: 앱 내 플레이어·설정과 즉시 동기화(단일 저장소 SubtitleStylePrefs → 리스너 통지)
            try {
                val cfg = SubtitleStylePrefs.load(this@FloatingSubtitleService)
                SubtitleStylePrefs.save(this@FloatingSubtitleService, cfg.copy(displayMode = displayMode))
            } catch (t: Throwable) {
                LogBus.log(TAG, "표시 모드 저장 예외: ${t.message}")
            }
            // 마지막 자막을 새 모드로 다시 그린다(모드 변경 직후 빈 화면이 되지 않게).
            lastCue?.let { renderCue(it) }
            applyDisplayMode()
            showContextLine(lastContextText)
            showTransientFeedback("표시: ${displayMode.label}")
        }

        val decBtn = makeControlButton("A-") {
            fontSizeSp = (fontSizeSp - 2f).coerceAtLeast(12f)
            savePrefs()
            applyFontSizes()
        }

        val incBtn = makeControlButton("A+") {
            fontSizeSp = (fontSizeSp + 2f).coerceAtMost(32f)
            savePrefs()
            applyFontSizes()
        }

        opacityBtn = makeControlButton("배경") {
            bgAlpha = when {
                bgAlpha >= 200 -> 130
                bgAlpha >= 120 -> 50
                else -> 205
            }
            savePrefs()
            rootView?.background = buildBackgroundDrawable()
        }

        // ===== v0.9.3: 리사이즈(−/＋) · 창 투명도 · 자막 줄 수 =====
        widthDownBtn = makeControlButton("폭−") {
            windowWidthFraction = FloatingWindowPolicy.stepWidthFraction(
                windowWidthFraction, -FloatingWindowPolicy.WIDTH_STEP
            )
            applyWindowMetrics()
            savePrefs()
            showTransientFeedback(FloatingWindowPolicy.resizeFeedback(windowWidthFraction))
        }
        widthUpBtn = makeControlButton("폭+") {
            windowWidthFraction = FloatingWindowPolicy.stepWidthFraction(
                windowWidthFraction, FloatingWindowPolicy.WIDTH_STEP
            )
            applyWindowMetrics()
            savePrefs()
            showTransientFeedback(FloatingWindowPolicy.resizeFeedback(windowWidthFraction))
        }
        windowOpacityBtn = makeControlButton("투명") {
            windowOpacity = FloatingWindowPolicy.nextOpacity(windowOpacity)
            applyWindowOpacity()
            savePrefs()
            showTransientFeedback(FloatingWindowPolicy.opacityFeedback(windowOpacity))
        }
        maxLinesBtn = makeControlButton(FloatingWindowPolicy.maxLinesLabel(maxLines)) {
            maxLines = FloatingWindowPolicy.nextMaxLines(maxLines)
            maxLinesBtn?.text = FloatingWindowPolicy.maxLinesLabel(maxLines)
            applyMaxLines()
            savePrefs()
            showTransientFeedback(FloatingWindowPolicy.linesFeedback(maxLines))
        }

        lockBtn = makeControlButton("🔒") {
            setTouchLocked(!touchLocked)
        }

        // 실시간 로그 콘솔 토글: 다른 앱 위에서도 캡처 RMS·STT/번역 상태·에러를 바로 본다.
        logToggleBtn = makeControlButton("로그") {
            logVisible = !logVisible
            savePrefs()
            applyLogVisibility()
            LogBus.log(TAG, if (logVisible) "실시간 로그 뷰 ON" else "실시간 로그 뷰 OFF")
        }

        val closeBtn = makeControlButton("✕") {
            stopSelf()
        }

        // 슬림 모드 토글: 컨트롤 헤더를 접어 자막만 깔끔하게 본다. (상태 SharedPreferences 저장)
        slimToggleBtn = makeControlButton(UiStyle.slimToggleLabel(slimMode)) {
            slimMode = !slimMode
            savePrefs()
            applySlimMode()
        }

        // 캡처 오류/권한 상태 배지 (예: "권한 필요") — 슬림 모드에서도 항상 보인다.
        statusBadgeView = TextView(this).apply {
            text = ""
            setTextColor(Color.rgb(254, 202, 202))
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = capsuleDrawable(Color.argb(120, 220, 38, 38), Color.argb(225, 248, 113, 113))
            visibility = View.GONE
        }

        // 무음/대기 상태 표시(자막 내용은 유지, 헤더에만 조용히 표시)
        waitingView = TextView(this).apply {
            text = "소리 대기 중..."
            setTextColor(Color.rgb(168, 182, 212))
            textSize = 10f
            visibility = if (idleWaiting) View.VISIBLE else View.GONE
            setPadding(dp(6), 0, dp(4), 0)
        }

        // v0.9.3: 실시간 자막 엔진 상태 피드백 배지 (듣는 중/인식 중/번역 중/오류)
        liveStageView = TextView(this).apply {
            text = ""
            setTextColor(Color.rgb(110, 231, 183))
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = capsuleDrawable(Color.argb(70, 11, 17, 38), Color.argb(120, 165, 180, 252))
            visibility = View.GONE
        }

        header.addView(title)
        header.addView(statusBadgeView)
        header.addView(liveStageView)
        header.addView(waitingView)
        controls.addView(speedBadgeView)
        controls.addView(speedBtn)
        controls.addView(modeBtn)
        controls.addView(decBtn)
        controls.addView(incBtn)
        controls.addView(opacityBtn)
        controls.addView(widthDownBtn)
        controls.addView(widthUpBtn)
        controls.addView(windowOpacityBtn)
        controls.addView(maxLinesBtn)
        controls.addView(logToggleBtn)
        controls.addView(lockBtn)
        controls.addView(closeBtn)
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(controls)
        }
        controlsScroll = scroll
        header.addView(
            scroll,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(slimToggleBtn)
        headerBar = header
        applySpeedButton()
        applySlimMode()
        applyStatus(pendingStatus)
        applyWindowOpacity()
        maxLinesBtn?.text = FloatingWindowPolicy.maxLinesLabel(maxLines)

        // === 자막 텍스트 영역 ===
        // 이전 문맥 줄(↳ 직전 확정 번역문): 흐릿하고 작게, 한 줄만 위에 표시 후 잠시 뒤 페이드아웃
        previousContextTextView = TextView(this).apply {
            text = ""
            setTextColor(UiStyle.floatingContextColor())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(1))
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            alpha = CONTEXT_ALPHA
            visibility = View.GONE
        }

        // 원문: 한 톤 낮춘 보조 색상 + 옅은 그림자, 번역문: 순백 굵게 + 강한 그림자로 계층 구분
        originalTextView = TextView(this).apply {
            text = ""
            setTextColor(UiStyle.floatingOriginalColor())
            gravity = Gravity.CENTER
            setShadowLayer(5f, 0f, 1f, Color.BLACK)
            visibility = View.GONE
        }

        translatedTextView = TextView(this).apply {
            text = "실시간 자막 대기 중..."
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setShadowLayer(8f, 0f, 2f, Color.BLACK)
            setLineSpacing(dp(2).toFloat(), 1f)
        }

        nextPreviewTextView = TextView(this).apply {
            text = ""
            setTextColor(UiStyle.floatingPreviewColor())
            textSize = 11f
            gravity = Gravity.CENTER
            maxLines = 1
            visibility = View.GONE
            setPadding(0, dp(3), 0, 0)
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }

        applyFontSizes()
        applyMaxLines()
        // v0.9.8: 저장된 표시 모드(원문만 등)를 첫 화면부터 반영한다.
        applyDisplayMode()

        // v0.9.3: 폭/투명도/스냅/줄 수 변경 시 잠깐 나타났다 사라지는 상태 피드백
        feedbackView = TextView(this).apply {
            text = ""
            setTextColor(Color.rgb(224, 242, 254))
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(3), dp(10), dp(3))
            background = capsuleDrawable(Color.argb(120, 56, 189, 248), Color.argb(90, 165, 180, 252), radiusDp = 10)
            visibility = View.GONE
            alpha = 0f
        }

        container.addView(header)
        container.addView(hairlineView())
        container.addView(previousContextTextView)
        container.addView(originalTextView)
        container.addView(translatedTextView)
        container.addView(nextPreviewTextView)
        container.addView(feedbackView)

        // === 실시간 로그 콘솔 (헤더의 [로그] 캡슐 토글로 표시/숨김) ===
        // 반투명 다크 콘솔: 최근 로그 자동 스크롤 + 복사 버튼. 높이는 대략 12~14줄 가시 영역.
        val logColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(6))
            background = capsuleDrawable(Color.argb(215, 3, 7, 16), Color.argb(110, 99, 102, 241), radiusDp = 10)
            visibility = if (logVisible) View.VISIBLE else View.GONE
        }
        val logHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        logCountView = TextView(this).apply {
            text = "실시간 로그 (0줄)"
            setTextColor(Color.rgb(165, 180, 252))
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
        }
        val clearLogBtn = TextView(this).apply {
            text = "지우기"
            setTextColor(Color.rgb(226, 232, 240))
            textSize = 10f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = capsuleDrawable(Color.argb(50, 255, 255, 255), Color.argb(80, 165, 180, 252), radiusDp = 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener {
                LogBus.clear()
                updateLogView(emptyList())
            }
        }
        val copyLogBtn = TextView(this).apply {
            text = "복사"
            setTextColor(Color.rgb(224, 242, 254))
            textSize = 10f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = capsuleDrawable(Color.argb(70, 79, 70, 229), Color.argb(150, 165, 180, 252), radiusDp = 8)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
            setOnClickListener { copyLogsToClipboard() }
        }
        logHeaderRow.addView(logCountView)
        logHeaderRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        logHeaderRow.addView(clearLogBtn)
        logHeaderRow.addView(copyLogBtn)

        logTextView = TextView(this).apply {
            text = "(로그 없음)"
            setTextColor(Color.rgb(190, 242, 100))
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.05f)
            setPadding(0, dp(4), 0, 0)
        }
        logScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(180)
            )
            addView(logTextView)
        }
        logColumn.addView(logHeaderRow)
        logScroll?.let { logColumn.addView(it) }
        logPanel = logColumn
        container.addView(logColumn)
        applyLogVisibility()

        // 드래그 이동 터치 리스너
        attachDragListener(container)

        rootView = container
        // 그림자가 창 경계에서 잘리지 않도록 여백을 둔 래퍼를 창에 추가한다.
        val windowRoot = FrameLayout(this).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(
                container,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        windowRootView = windowRoot
        try {
            windowManager?.addView(windowRoot, params)
        } catch (e: Exception) {
            LogBus.log(TAG, "addView 실패: ${e.message}")
            stopSelf()
        }
    }

    private fun modeLabel(): String = when (displayMode) {
        DisplayMode.DUAL -> "이중"
        DisplayMode.TRANSLATED_ONLY -> "번역"
        DisplayMode.ORIGINAL_ONLY -> "원문"
    }

    /** 선택된 배속 보정 값을 버튼에 반영한다. 1.0x 초과면 호박색 굵은 글씨 + 배지 배경으로 명확히 표시. */
    /** 헤더의 상태 표시만 바꾼다. 자막 텍스트/창 불투명도/가시성은 건드리지 않는다. */
    private fun applyIdle(waiting: Boolean) {
        idleWaiting = waiting
        waitingView?.visibility = if (waiting && !slimMode) View.VISIBLE else View.GONE
    }

    /** 캡처 오류/권한 상태 배지 반영. 권한 문제는 빨간색, 그 외 오류는 호박색. */
    private fun applyStatus(status: String?) {
        val v = statusBadgeView ?: return
        if (status.isNullOrBlank()) {
            v.visibility = View.GONE
            return
        }
        val permission = status.contains("권한")
        v.text = status
        v.setTextColor(if (permission) Color.rgb(254, 202, 202) else Color.rgb(253, 230, 138))
        v.background = if (permission) {
            capsuleDrawable(Color.argb(120, 220, 38, 38), Color.argb(225, 248, 113, 113))
        } else {
            capsuleDrawable(Color.argb(95, 245, 158, 11), Color.argb(205, 251, 191, 36))
        }
        v.visibility = View.VISIBLE
    }

    /** [로그] 캡슐 토글 상태와 콘솔 영역 표시/숨김을 반영한다. */
    private fun applyLogVisibility() {
        logPanel?.visibility = if (logVisible) View.VISIBLE else View.GONE
        logToggleBtn?.let { btn ->
            btn.text = "로그"
            if (logVisible) {
                btn.setTextColor(Color.rgb(224, 242, 254))
                btn.background = capsuleDrawable(Color.argb(95, 79, 70, 229), Color.argb(215, 165, 180, 252))
            } else {
                btn.setTextColor(Color.rgb(226, 232, 240))
                btn.background = capsuleDrawable(Color.argb(56, 255, 255, 255), Color.argb(90, 165, 180, 252))
            }
        }
        if (logVisible) updateLogView(LogBus.lines.value)
    }

    /** 로그 버퍼의 마지막 LOG_BUFFER_LINES 줄을 콘솔에 표시하고 맨 아래로 자동 스크롤한다. */
    private fun updateLogView(lines: List<String>) {
        val tv = logTextView ?: return
        val shown = LogBus.tail(lines, LOG_BUFFER_LINES)
        tv.text = if (shown.isEmpty()) "(로그 없음)" else LogBus.copyText(shown)
        logCountView?.text = "실시간 로그 · ${lines.size}줄"
        logScroll?.post { logScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    /** 로그 전체(최대 200줄)를 클립보드로 복사한다. */
    private fun copyLogsToClipboard() {
        try {
            val lines = LogBus.lines.value
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("S-Player Logs", LogBus.copyText(lines)))
            Toast.makeText(this, "로그 전체 복사됨 (${lines.size}줄)", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }

    /** 슬림 모드: 컨트롤 헤더(제목·버튼 줄)를 접고 우측 토글 버튼만 남긴다. */
    private fun applySlimMode() {
        slimToggleBtn?.text = UiStyle.slimToggleLabel(slimMode)
        titleView?.visibility = if (slimMode) View.GONE else View.VISIBLE
        controlsScroll?.visibility = if (slimMode) View.GONE else View.VISIBLE
        waitingView?.visibility = if (!slimMode && idleWaiting) View.VISIBLE else View.GONE
        headerBar?.gravity = if (slimMode) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.CENTER_VERTICAL
        headerBar?.setPadding(0, 0, 0, if (slimMode) 0 else dp(4))
        headerBar?.requestLayout()
    }

    private fun applySpeedButton() {
        val btn = speedBtn ?: return
        val active = SpeedCorrection.isActive(speedCorrection)
        btn.text = SpeedCorrection.buttonLabel(speedCorrection)
        btn.setTextColor(if (active) Color.rgb(253, 224, 71) else Color.rgb(226, 232, 240))
        btn.setTypeface(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
        btn.background = if (active) {
            capsuleDrawable(Color.argb(80, 251, 191, 36), Color.argb(200, 251, 191, 36))
        } else {
            capsuleDrawable(Color.argb(56, 255, 255, 255), Color.argb(90, 165, 180, 252))
        }
    }

    /** 통일된 반투명 캡슐 버튼. */
    private fun makeControlButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.rgb(226, 232, 240))
            textSize = 11.5f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            // v0.9.11: 플로팅 자막 컨트롤 버튼 터치 영역 확대(높이 약 32dp)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = capsuleDrawable(Color.argb(56, 255, 255, 255), Color.argb(90, 165, 180, 252))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
            setOnClickListener { onClick() }
        }
    }

    private fun applyFontSizes() {
        // v0.9.8: 원문만 모드에서는 원문이 주 줄이므로 번역문과 같은 크기로 보여준다.
        originalTextView?.textSize = if (displayMode == DisplayMode.ORIGINAL_ONLY) fontSizeSp
        else (fontSizeSp * 0.74f).coerceAtLeast(11f)
        previousContextTextView?.textSize = (fontSizeSp * 0.62f).coerceAtLeast(10f)
        translatedTextView?.textSize = fontSizeSp
        nextPreviewTextView?.textSize = (fontSizeSp * 0.62f).coerceAtLeast(10f)
    }

    /** v0.9.3: 자막 최대 줄 수 적용(1~4줄). */
    private fun applyMaxLines() {
        translatedTextView?.let { tv ->
            tv.maxLines = maxLines.coerceIn(1, 4)
            tv.ellipsize = TextUtils.TruncateAt.END
        }
    }

    /** v0.9.3: 리사이즈·스냅을 창 레이아웃에 반영. */
    private fun applyWindowMetrics() {
        val lp = params ?: return
        val screenW = resources.displayMetrics.widthPixels
        val width = FloatingWindowPolicy.widthPx(screenW, windowWidthFraction)
        lp.width = width
        lp.x = if (snapSide == FloatingWindowPolicy.SnapSide.CENTER) 0
        else FloatingWindowPolicy.snapX(snapSide, screenW, width, dp(4))
        try {
            windowManager?.updateViewLayout(windowRootView ?: rootView, lp)
        } catch (e: Exception) {
            LogBus.log(TAG, "창 크기 변경 실패: ${e.message}")
        }
    }

    /** v0.9.3: 창 전체 투명도 반영. */
    private fun applyWindowOpacity() {
        rootView?.alpha = windowOpacity.coerceIn(0.3f, 1.0f)
    }

    /** v0.9.3: 실시간 자막 엔진 상태 배지를 헤더에 표시하고 듣는 중이면 펄스 애니메이션. */
    private fun applyLiveStage(stage: String, message: String) {
        liveStage = stage
        liveStageMessage = message
        val v = liveStageView ?: return
        val label = FloatingWindowPolicy.liveStageLabel(stage, message)
        if (label == null) {
            v.visibility = View.GONE
            stopLivePulse()
            return
        }
        v.text = label
        v.setTextColor(FloatingWindowPolicy.liveStageColor(stage))
        v.background = capsuleDrawable(Color.argb(70, 11, 17, 38), Color.argb(120, 165, 180, 252))
        v.visibility = View.VISIBLE
        startLivePulse(v)
    }

    private fun startLivePulse(view: View) {
        try {
            liveStageAnimator?.cancel()
            liveStageAnimator = ObjectAnimator.ofFloat(view, View.ALPHA, 0.45f, 1.0f).apply {
                duration = 700L
                repeatCount = ObjectAnimator.INFINITE
                repeatMode = ObjectAnimator.REVERSE
                start()
            }
        } catch (_: Throwable) {}
    }

    private fun stopLivePulse() {
        try {
            liveStageAnimator?.cancel()
        } catch (_: Throwable) {}
        liveStageAnimator = null
        liveStageView?.alpha = 1f
    }

    /** v0.9.3: 폭·투명도·스냅·줄 수 변경을 헤더 아래 1줄 피드백으로 잠깐 보여준다. */
    private fun showTransientFeedback(message: String) {
        val tv = feedbackView ?: return
        mainHandler.removeCallbacks(feedbackHideRunnable)
        tv.animate().cancel()
        tv.text = message
        tv.alpha = 1f
        tv.visibility = View.VISIBLE
        mainHandler.postDelayed(feedbackHideRunnable, 1600L)
    }

    private fun applyDisplayMode() {
        val hasOrig = !originalTextView?.text.isNullOrBlank()
        val hasTrans = !translatedTextView?.text.isNullOrBlank()
        // v0.9.8: 원문만 모드에서는 원문을 주 자막처럼(굵게·밝게·큰 글씨) 표시한다.
        val origIsPrimary = displayMode == DisplayMode.ORIGINAL_ONLY
        originalTextView?.setTextColor(
            if (origIsPrimary) UiStyle.floatingTranslatedColor(true) else UiStyle.floatingOriginalColor()
        )
        originalTextView?.setTypeface(Typeface.DEFAULT, if (origIsPrimary) Typeface.BOLD else Typeface.NORMAL)
        applyFontSizes()
        when (displayMode) {
            DisplayMode.DUAL -> {
                originalTextView?.visibility = if (hasOrig) View.VISIBLE else View.GONE
                translatedTextView?.visibility = if (hasTrans) View.VISIBLE else View.GONE
            }
            DisplayMode.TRANSLATED_ONLY -> {
                originalTextView?.visibility = View.GONE
                translatedTextView?.visibility = if (hasTrans) View.VISIBLE else View.GONE
            }
            DisplayMode.ORIGINAL_ONLY -> {
                originalTextView?.visibility = if (hasOrig) View.VISIBLE else View.GONE
                translatedTextView?.visibility = View.GONE
            }
        }
    }

    private fun setTouchLocked(locked: Boolean) {
        touchLocked = locked
        val lp = params ?: return
        val root = windowRootView ?: rootView ?: return
        lp.flags = if (locked) {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        try {
            windowManager?.updateViewLayout(root, lp)
        } catch (e: Exception) {
            LogBus.log(TAG, "터치 잠금 적용 실패: ${e.message}")
        }
        lockBtn?.text = if (locked) "🔓" else "🔒"
        updateNotification()
        LogBus.log(TAG, if (locked) "터치 잠금 ON (알림에서 해제)" else "터치 잠금 OFF")
    }

    private fun attachDragListener(target: View) {
        var startRawX = 0f
        var startRawY = 0f
        var initX = 0
        var initY = 0
        var moved = false

        target.setOnTouchListener { _, event ->
            if (touchLocked) return@setOnTouchListener false
            val lp = params ?: return@setOnTouchListener false
            val screenW = resources.displayMetrics.widthPixels
            val winW = lp.width
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    initX = lp.x
                    initY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = event.rawY - startRawY
                    if (kotlin.math.abs(dx) > dp(3) || kotlin.math.abs(dy) > dp(3)) moved = true
                    lp.x = FloatingWindowPolicy.clampX(initX + dx.roundToInt(), screenW, winW, dp(4))
                    // Gravity.BOTTOM 이므로 Y는 반대 방향
                    lp.y = (initY - dy.roundToInt()).coerceAtLeast(dp(8))
                    try {
                        windowManager?.updateViewLayout(windowRootView ?: rootView, lp)
                    } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        // v0.9.3: 드래그를 놓는 순간 왼쪽/가운데/오른쪽 중 가까운 쪽으로 스냅
                        snapSide = FloatingWindowPolicy.nearestSnap(lp.x, screenW, winW)
                        lp.x = FloatingWindowPolicy.snapX(snapSide, screenW, winW, dp(4))
                        try {
                            windowManager?.updateViewLayout(windowRootView ?: rootView, lp)
                        } catch (_: Exception) {}
                        savePrefs()
                        showTransientFeedback(FloatingWindowPolicy.snapFeedback(snapSide))
                        LogBus.log(TAG, "창 스냅 → ${snapSide.label}")
                    }
                    moved
                }
                MotionEvent.ACTION_CANCEL -> {
                    moved = false
                    false
                }
                else -> false
            }
        }
    }

    /**
     * LiveBridge 스타일 문맥 이어보기.
     * 새 문장이 확정(isFinal=true)되면 히스토리 링버퍼에 쌓고, 직전 확정 번역문 1줄을
     * 흐릿한 이전 문맥 줄(↳ …)로 위에 잠시 보여 준다. 중간 인식(isFinal=false) 중에는
     * 히스토리를 바꾸지 않고 직전 확정 문장을 문맥 줄로 유지한다.
     */
    private fun updateContextLine(translated: String, isFinal: Boolean, replacesPrevious: Boolean = false) {
        lastContextText = historyBuffer.contextFor(translated, isFinal, replacesPrevious)
        showContextLine(lastContextText)
    }

    /** 이전 문맥 줄 표시·갱신 및 자동 페이드 타이머 재설정. */
    private fun showContextLine(context: String?) {
        val tv = previousContextTextView ?: return
        mainHandler.removeCallbacks(contextFadeRunnable)
        tv.animate().cancel()
        if (context.isNullOrBlank() || displayMode == DisplayMode.ORIGINAL_ONLY) {
            tv.visibility = View.GONE
            tv.alpha = CONTEXT_ALPHA
            return
        }
        tv.text = CONTEXT_PREFIX + context
        tv.alpha = CONTEXT_ALPHA
        tv.visibility = View.VISIBLE
        mainHandler.postDelayed(contextFadeRunnable, CONTEXT_HOLD_MS)
    }

    private fun postUpdate(cue: PendingCue) {
        mainHandler.post {
            try {
                renderCue(cue)
            } catch (e: Exception) {
                LogBus.log(TAG, "자막 갱신 예외(무시): ${e.message}")
            }
        }
    }

    /** 메인 스레드 전용: 큐 하나를 현재 [displayMode] 에 맞춰 렌더링한다. */
    private fun renderCue(cue: PendingCue) {
        lastCue = cue
        val orig = cue.original.trim()
        val trans = cue.translated.trim()
        if (orig.isBlank() && trans.isBlank()) return
        val transLine = trans.ifBlank { orig }
        // v0.9.8: 3단계 표시 모드별로 각 TextView 에 넣을 텍스트를 정한다.
        //  - 원문+번역: 번역이 있으면 원문(작은 줄) + 번역(주 줄), 번역이 아직 없으면 원문만 주 줄에
        //  - 번역만: 번역(없으면 원문 폴백)만 주 줄에
        //  - 원문만: 원문(없으면 번역 폴백)만 주 줄에
        val origLine = when (displayMode) {
            DisplayMode.DUAL -> if (orig.isNotBlank() && orig != transLine) orig else ""
            DisplayMode.TRANSLATED_ONLY -> ""
            DisplayMode.ORIGINAL_ONLY -> orig.ifBlank { trans }
        }
        val transLineForView = if (displayMode == DisplayMode.ORIGINAL_ONLY) "" else transLine
        originalTextView?.text = origLine
        translatedTextView?.text = transLineForView
        translatedTextView?.setTextColor(UiStyle.floatingTranslatedColor(cue.isFinal))
        // 새 자막이 들어왔으니 대기 표시는 즉시 해제
        applyIdle(false)

        if (cue.playbackSpeed >= 1.25f || cue.playbackSpeed <= 0.75f) {
            speedBadgeView?.text = "%.2fx".format(cue.playbackSpeed)
            speedBadgeView?.visibility = View.VISIBLE
        } else {
            speedBadgeView?.visibility = View.GONE
        }

        if (!cue.nextPreview.isNullOrBlank()) {
            nextPreviewTextView?.text = "다음 · ${cue.nextPreview}"
            nextPreviewTextView?.visibility = View.VISIBLE
        } else {
            nextPreviewTextView?.visibility = View.GONE
        }

        applyDisplayMode()
        updateContextLine(transLine, cue.isFinal, cue.replacesPrevious)
    }

    override fun onDestroy() {
        LogBus.removeListener(logListener)
        isRunning = false
        if (instance === this) instance = null
        pendingCue = null
        waitingView = null
        statusBadgeView = null
        previousContextTextView = null
        liveStageView = null
        feedbackView = null
        stopLivePulse()
        mainHandler.removeCallbacks(contextFadeRunnable)
        mainHandler.removeCallbacks(feedbackHideRunnable)
        logToggleBtn = null
        widthDownBtn = null
        widthUpBtn = null
        windowOpacityBtn = null
        maxLinesBtn = null
        logPanel = null
        logScroll = null
        logTextView = null
        logCountView = null
        mainHandler.removeCallbacksAndMessages(null)
        try {
            (windowRootView ?: rootView)?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {}
        rootView = null
        windowRootView = null
        params = null
        LogBus.log(TAG, "플로팅 자막창 종료")
        super.onDestroy()
    }

    private fun updateNotification() {
        try {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr?.notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {}
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, FloatingSubtitleService::class.java).setAction(action)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags = flags or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getService(this, requestCode, intent, flags)
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "S-Player 플로팅 자막",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        if (touchLocked) {
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_lock_lock),
                    "터치 잠금 해제",
                    servicePendingIntent(ACTION_UNLOCK, 2)
                ).build()
            )
        }
        builder.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                "자막 끄기",
                servicePendingIntent(ACTION_STOP, 1)
            ).build()
        )
        return builder
            .setContentTitle("S-Player 플로팅 자막 실행 중")
            .setContentText(
                if (touchLocked) "터치 잠금됨 · 알림에서 해제할 수 있습니다"
                else "다른 앱 위에 실시간 번역 자막을 표시하고 있습니다."
            )
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }
}
