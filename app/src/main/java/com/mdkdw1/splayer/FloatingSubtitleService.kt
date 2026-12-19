package com.mdkdw1.splayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * LiveBridge 스타일 시스템 전역 플로팅 자막 오버레이 서비스.
 * - YouTube, OTT, 웹 브라우저, 화상회의 등 어떤 앱 위에도 실시간 이중 자막 표시
 * - 드래그 위치 이동 / 글자 크기 조절(-, +) / 배경 투명도 토글 / 원문·번역 표시 모드 전환
 * - 터치 잠금 모드: 영상 조작을 방해하지 않음 (알림에서 해제)
 * - 설정(글자 크기/배경/표시 모드)은 서비스 재시작 후에도 유지
 * - 1.5x 이상 배속 재생 시 다음 줄 미리보기 표시 지원
 * - 외부 브라우저/앱 배속 재생 보정 버튼(1.0x → 1.25x → 1.5x → 2.0x → 2.5x → 3.0x → 4.0x 순환, SharedPreferences 저장)
 * - 무음/광고/다음 영상 전환에도 사라지지 않고 유지되며, 소리가 없을 땐 헤더에 "소리 대기 중..." 상태만
 *   조용히 표시하고 직전 자막은 그대로 둔다. 새 소리가 들리면 즉시 새 자막으로 갱신된다.
 */
class FloatingSubtitleService : Service() {

    enum class DisplayMode { DUAL, TRANSLATED_ONLY, ORIGINAL_ONLY }

    private data class PendingCue(
        val original: String,
        val translated: String,
        val nextPreview: String?,
        val playbackSpeed: Float,
        val isFinal: Boolean
    )

    companion object {
        private const val TAG = "FloatingSub"
        private const val CHANNEL_ID = "splayer_overlay"
        private const val NOTIF_ID = 1002
        private const val PREFS = "splayer_overlay_prefs"

        const val ACTION_STOP = "com.mdkdw1.splayer.ACTION_STOP_OVERLAY"
        const val ACTION_UNLOCK = "com.mdkdw1.splayer.ACTION_UNLOCK_OVERLAY"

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
         * 실시간 캡처 또는 배속 재생 ExoPlayer 에서 호출하여 플로팅 자막 즉시 갱신.
         */
        fun updateCue(
            original: String,
            translated: String,
            nextPreview: String? = null,
            playbackSpeed: Float = 1.0f,
            isFinal: Boolean = true
        ) {
            val cue = PendingCue(original, translated, nextPreview, playbackSpeed, isFinal)
            pendingCue = cue
            instance?.postUpdate(cue)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null

    private var headerBar: LinearLayout? = null
    private var originalTextView: TextView? = null
    private var translatedTextView: TextView? = null
    private var nextPreviewTextView: TextView? = null
    private var speedBadgeView: TextView? = null
    private var waitingView: TextView? = null
    private var speedBtn: TextView? = null
    private var modeBtn: TextView? = null
    private var opacityBtn: TextView? = null
    private var lockBtn: TextView? = null

    private var fontSizeSp: Float = 18f
    private var bgAlpha: Int = 205 // 0~255
    private var displayMode: DisplayMode = DisplayMode.DUAL
    private var touchLocked: Boolean = false
    // 외부 브라우저/앱 배속 재생 역배속 보정 값 (1.0x ~ 4.0x)
    private var speedCorrection: Float = 1.0f
    private var idleWaiting: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        isRunning = true
        loadPrefs()
        startForegroundCompat()
        setupOverlayWindow()
        pendingCue?.let { postUpdate(it) }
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
        displayMode = try {
            DisplayMode.valueOf(p.getString("display_mode", DisplayMode.DUAL.name) ?: DisplayMode.DUAL.name)
        } catch (_: Exception) { DisplayMode.DUAL }
        // 역배속 보정 값 복원 (같은 prefs 파일의 speed_correction 키, 전역 SpeedCorrection.current 에도 반영)
        speedCorrection = StretchPrefs.load(this)
    }

    private fun savePrefs() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putFloat("font_size", fontSizeSp)
            .putInt("bg_alpha", bgAlpha)
            .putString("display_mode", displayMode.name)
            .apply()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).roundToInt()

    private fun buildBackgroundDrawable(): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(Color.argb(bgAlpha, 12, 12, 15))
            setStroke(dp(1), Color.argb(120, 82, 82, 91))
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

        val widthPx = (resources.displayMetrics.widthPixels * 0.92f).roundToInt()
        params = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dp(72)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = buildBackgroundDrawable()
            setPadding(dp(14), dp(8), dp(14), dp(10))
        }

        // === 상단 드래그 & 컨트롤 바 ===
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }

        val titleView = TextView(this).apply {
            text = "S-Player 자막"
            setTextColor(Color.rgb(161, 161, 170))
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, dp(4), 0)
        }

        // 컨트롤 줄: 버튼이 늘어나도 잘리지 않도록 가로 스크롤로 감싼다.
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        speedBadgeView = TextView(this).apply {
            text = ""
            setTextColor(Color.rgb(56, 189, 248))
            textSize = 11f
            visibility = View.GONE
            setPadding(dp(6), 0, dp(6), 0)
        }

        // 배속 순환 버튼: 1.0x → 1.25x → 1.5x → 2.0x → 2.5x → 3.0x → 4.0x → 1.0x (SharedPreferences 저장 + 엔진/VM 즉시 반영)
        speedBtn = makeControlButton(SpeedCorrection.buttonLabel(speedCorrection)) {
            speedCorrection = StretchPrefs.cycleAndSave(this@FloatingSubtitleService)
            applySpeedButton()
            LogBus.log(TAG, "배속 보정 버튼 → ${SpeedCorrection.buttonLabel(speedCorrection)}")
        }

        modeBtn = makeControlButton(modeLabel()) {
            displayMode = when (displayMode) {
                DisplayMode.DUAL -> DisplayMode.TRANSLATED_ONLY
                DisplayMode.TRANSLATED_ONLY -> DisplayMode.ORIGINAL_ONLY
                DisplayMode.ORIGINAL_ONLY -> DisplayMode.DUAL
            }
            modeBtn?.text = modeLabel()
            savePrefs()
            applyDisplayMode()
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

        lockBtn = makeControlButton("🔒") {
            setTouchLocked(!touchLocked)
        }

        val closeBtn = makeControlButton("✕") {
            stopSelf()
        }

        // 무음/대기 상태 표시(자막 내용은 유지, 헤더에만 조용히 표시)
        waitingView = TextView(this).apply {
            text = "소리 대기 중..."
            setTextColor(Color.rgb(161, 161, 170))
            textSize = 10f
            visibility = if (idleWaiting) View.VISIBLE else View.GONE
            setPadding(dp(6), 0, dp(4), 0)
        }

        header.addView(titleView)
        header.addView(waitingView)
        controls.addView(speedBadgeView)
        controls.addView(speedBtn)
        controls.addView(modeBtn)
        controls.addView(decBtn)
        controls.addView(incBtn)
        controls.addView(opacityBtn)
        controls.addView(lockBtn)
        controls.addView(closeBtn)
        val controlsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(controls)
        }
        header.addView(
            controlsScroll,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        headerBar = header
        applySpeedButton()

        // === 자막 텍스트 영역 ===
        originalTextView = TextView(this).apply {
            text = ""
            setTextColor(Color.rgb(186, 230, 253))
            gravity = Gravity.CENTER
            setShadowLayer(4f, 1f, 1f, Color.BLACK)
            visibility = View.GONE
        }

        translatedTextView = TextView(this).apply {
            text = "실시간 자막 대기 중..."
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setShadowLayer(5f, 1f, 1f, Color.BLACK)
            setLineSpacing(dp(2).toFloat(), 1f)
        }

        nextPreviewTextView = TextView(this).apply {
            text = ""
            setTextColor(Color.rgb(161, 161, 170))
            textSize = 11f
            gravity = Gravity.CENTER
            maxLines = 1
            visibility = View.GONE
            setPadding(0, dp(3), 0, 0)
        }

        applyFontSizes()

        container.addView(header)
        container.addView(originalTextView)
        container.addView(translatedTextView)
        container.addView(nextPreviewTextView)

        // 드래그 이동 터치 리스너
        attachDragListener(container)

        rootView = container
        try {
            windowManager?.addView(container, params)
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
        waitingView?.visibility = if (waiting) View.VISIBLE else View.GONE
    }

    private fun applySpeedButton() {
        val btn = speedBtn ?: return
        val active = SpeedCorrection.isActive(speedCorrection)
        btn.text = SpeedCorrection.buttonLabel(speedCorrection)
        btn.setTextColor(if (active) Color.rgb(251, 191, 36) else Color.rgb(228, 228, 231))
        btn.setTypeface(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
        if (active) {
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(6).toFloat()
                setColor(Color.argb(70, 251, 191, 36))
                setStroke(dp(1), Color.argb(190, 251, 191, 36))
            }
        } else {
            btn.background = null
        }
    }

    private fun makeControlButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.rgb(228, 228, 231))
            textSize = 12f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener { onClick() }
        }
    }

    private fun applyFontSizes() {
        originalTextView?.textSize = (fontSizeSp * 0.74f).coerceAtLeast(11f)
        translatedTextView?.textSize = fontSizeSp
        nextPreviewTextView?.textSize = (fontSizeSp * 0.62f).coerceAtLeast(10f)
    }

    private fun applyDisplayMode() {
        val hasOrig = !originalTextView?.text.isNullOrBlank()
        val hasTrans = !translatedTextView?.text.isNullOrBlank()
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
        val root = rootView ?: return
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

        target.setOnTouchListener { _, event ->
            if (touchLocked) return@setOnTouchListener false
            val lp = params ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    initX = lp.x
                    initY = lp.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = initX + (event.rawX - startRawX).roundToInt()
                    // Gravity.BOTTOM 이므로 Y는 반대 방향
                    lp.y = (initY - (event.rawY - startRawY).roundToInt()).coerceAtLeast(dp(8))
                    try {
                        windowManager?.updateViewLayout(rootView, lp)
                    } catch (_: Exception) {}
                    true
                }
                else -> false
            }
        }
    }

    private fun postUpdate(cue: PendingCue) {
        mainHandler.post {
            try {
                val orig = cue.original.trim()
                val trans = cue.translated.trim().ifBlank { orig }
                if (orig.isBlank() && trans.isBlank()) return@post
                originalTextView?.text = if (orig.isNotBlank() && (orig != trans || displayMode == DisplayMode.ORIGINAL_ONLY)) orig else ""
                translatedTextView?.text = trans
                translatedTextView?.setTextColor(
                    if (cue.isFinal) Color.WHITE else Color.rgb(212, 212, 216)
                )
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
            } catch (e: Exception) {
                LogBus.log(TAG, "자막 갱신 예외(무시): ${e.message}")
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        if (instance === this) instance = null
        pendingCue = null
        waitingView = null
        mainHandler.removeCallbacksAndMessages(null)
        try {
            rootView?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {}
        rootView = null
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
                    android.R.drawable.ic_lock_lock,
                    "터치 잠금 해제",
                    servicePendingIntent(ACTION_UNLOCK, 2)
                ).build()
            )
        }
        builder.addAction(
            Notification.Action.Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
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
