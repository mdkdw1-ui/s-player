package com.mdkdw1.splayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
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
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * LiveBridge 스타일 시스템 전역 플로팅 자막 오버레이 서비스.
 * - YouTube, OTT, 웹 브라우저, 화상회의 등 어떤 앱 위에도 실시간 이중 자막 표시
 * - 드래그 위치 이동 / 글자 크기 조절(-, +) / 배경 투명도 토글 / 원문·번역 표시 모드 전환
 * - 터치 통과(잠금) 모드 지원: 영상 조작을 방해하지 않음
 * - 1.5x 이상 배속 재생 시 다음 줄 미리보기 표시 지원
 */
class FloatingSubtitleService : Service() {

    enum class DisplayMode { DUAL, TRANSLATED_ONLY, ORIGINAL_ONLY }

    companion object {
        private const val TAG = "FloatingSub"
        private const val CHANNEL_ID = "splayer_overlay"
        private const val NOTIF_ID = 1002

        const val ACTION_STOP = "com.mdkdw1.splayer.ACTION_STOP_OVERLAY"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var instance: FloatingSubtitleService? = null

        fun start(context: Context) {
            if (!OverlayPermissionHelper.canDrawOverlays(context)) {
                LogBus.log(TAG, "오버레이 권한 없음")
                return
            }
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
         * 실시간 캡처 또는 배속 재생 ExoPlayer 에서 호출하여 플로팅 자막 즉시 갱신.
         */
        fun updateCue(
            original: String,
            translated: String,
            nextPreview: String? = null,
            playbackSpeed: Float = 1.0f,
            isFinal: Boolean = true
        ) {
            instance?.postUpdate(original, translated, nextPreview, playbackSpeed, isFinal)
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
    private var modeBtn: TextView? = null
    private var opacityBtn: TextView? = null

    private var fontSizeSp: Float = 18f
    private var bgAlpha: Int = 205 // 0~255
    private var displayMode: DisplayMode = DisplayMode.DUAL

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        isRunning = true
        startForeground(NOTIF_ID, buildNotification())
        setupOverlayWindow()
        LogBus.log(TAG, "플로팅 자막창 시작")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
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
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        speedBadgeView = TextView(this).apply {
            text = ""
            setTextColor(Color.rgb(56, 189, 248))
            textSize = 11f
            visibility = View.GONE
            setPadding(dp(6), 0, dp(6), 0)
        }

        modeBtn = makeControlButton("이중") {
            displayMode = when (displayMode) {
                DisplayMode.DUAL -> DisplayMode.TRANSLATED_ONLY
                DisplayMode.TRANSLATED_ONLY -> DisplayMode.ORIGINAL_ONLY
                DisplayMode.ORIGINAL_ONLY -> DisplayMode.DUAL
            }
            modeBtn?.text = when (displayMode) {
                DisplayMode.DUAL -> "이중"
                DisplayMode.TRANSLATED_ONLY -> "번역"
                DisplayMode.ORIGINAL_ONLY -> "원문"
            }
            applyDisplayMode()
        }

        val decBtn = makeControlButton("A-") {
            fontSizeSp = (fontSizeSp - 2f).coerceAtLeast(12f)
            applyFontSizes()
        }

        val incBtn = makeControlButton("A+") {
            fontSizeSp = (fontSizeSp + 2f).coerceAtMost(32f)
            applyFontSizes()
        }

        opacityBtn = makeControlButton("배경") {
            bgAlpha = when {
                bgAlpha >= 200 -> 130
                bgAlpha >= 120 -> 50
                else -> 205
            }
            rootView?.background = buildBackgroundDrawable()
        }

        val closeBtn = makeControlButton("✕") {
            stopSelf()
        }

        header.addView(titleView)
        header.addView(speedBadgeView)
        header.addView(modeBtn)
        header.addView(decBtn)
        header.addView(incBtn)
        header.addView(opacityBtn)
        header.addView(closeBtn)
        headerBar = header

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

    private fun makeControlButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.rgb(228, 228, 231))
            textSize = 11f
            setPadding(dp(7), dp(3), dp(7), dp(3))
            setOnClickListener { onClick() }
        }
    }

    private fun applyFontSizes() {
        originalTextView?.textSize = (fontSizeSp * 0.74f).coerceAtLeast(11f)
        translatedTextView?.textSize = if (displayMode == DisplayMode.ORIGINAL_ONLY) {
            fontSizeSp
        } else {
            fontSizeSp
        }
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

    private fun attachDragListener(target: View) {
        var startRawX = 0f
        var startRawY = 0f
        var initX = 0
        var initY = 0

        target.setOnTouchListener { _, event ->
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

    private fun postUpdate(
        original: String,
        translated: String,
        nextPreview: String?,
        playbackSpeed: Float,
        isFinal: Boolean
    ) {
        mainHandler.post {
            val orig = original.trim()
            val trans = translated.trim().ifBlank { orig }
            originalTextView?.text = if (orig != trans || displayMode == DisplayMode.ORIGINAL_ONLY) orig else ""
            translatedTextView?.text = trans
            translatedTextView?.setTextColor(
                if (isFinal) Color.WHITE else Color.rgb(212, 212, 216)
            )

            if (playbackSpeed >= 1.25f || playbackSpeed <= 0.75f) {
                speedBadgeView?.text = "%.2fx".format(playbackSpeed)
                speedBadgeView?.visibility = View.VISIBLE
            } else {
                speedBadgeView?.visibility = View.GONE
            }

            if (!nextPreview.isNullOrBlank()) {
                nextPreviewTextView?.text = "다음 · $nextPreview"
                nextPreviewTextView?.visibility = View.VISIBLE
            } else {
                nextPreviewTextView?.visibility = View.GONE
            }

            applyDisplayMode()
        }
    }

    override fun onDestroy() {
        isRunning = false
        instance = null
        try {
            rootView?.let { windowManager?.removeView(it) }
        } catch (_: Exception) {}
        rootView = null
        LogBus.log(TAG, "플로팅 자막창 종료")
        super.onDestroy()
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
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("S-Player 플로팅 자막 실행 중")
            .setContentText("다른 앱 위에 실시간 번역 자막을 표시하고 있습니다.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }
}
