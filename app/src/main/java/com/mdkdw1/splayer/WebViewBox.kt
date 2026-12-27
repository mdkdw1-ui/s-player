package com.mdkdw1.splayer

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.Locale
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import org.json.JSONArray

class JsBridge(
    private val onCaption: (String) -> Unit,
    private val onAudioChunk: (FloatArray) -> Unit,
    private val onVideoFound: (Boolean) -> Unit,
    private val onUrlChanged: (String) -> Unit,
    private val onLog: (String) -> Unit,
    private val onMediaUrl: (String) -> Unit = {}
) {
    @JavascriptInterface fun onCaption(text: String) {
        try { if (text.isNotBlank()) onCaption(text) } catch (_: Throwable) {}
    }

    @JavascriptInterface
    fun onAudio(dataJson: String) {
        // JS 브리지 스레드에서 파싱 예외가 나면 앱이 종료되므로 방어한다.
        try {
            val arr = JSONArray(dataJson)
            val out = FloatArray(arr.length())
            for (i in 0 until arr.length()) out[i] = arr.getDouble(i).toFloat()
            onAudioChunk(out)
        } catch (_: Throwable) {
        }
    }

    @JavascriptInterface fun onVideoFound(found: Boolean) { try { onVideoFound(found) } catch (_: Throwable) {} }
    @JavascriptInterface fun onUrlChanged(url: String) { try { onUrlChanged(url) } catch (_: Throwable) {} }
    @JavascriptInterface fun onMediaUrl(url: String) { try { if (url.isNotBlank()) onMediaUrl(url) } catch (_: Throwable) {} }
    @JavascriptInterface fun onLog(msg: String) { try { onLog(msg) } catch (_: Throwable) {} }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewBox(
    loadUrl: String,
    speed: Float,
    desktopUA: Boolean = false,
    reloadKey: Int = 0,
    onCaption: (String) -> Unit,
    onAudioChunk: (FloatArray) -> Unit,
    onVideoFound: (Boolean) -> Unit,
    onUrlChanged: (String) -> Unit,
    onLog: (String) -> Unit,
    onWebViewReady: (WebView) -> Unit,
    /** 페이지가 요청/로딩한 미디어 스트림 URL(.m3u8 / .mp4 등)이 감지될 때 호출. (url, pageUrl, userAgent) */
    onMediaUrl: (String, String?, String?) -> Unit = { _, _, _ -> },
    /** v0.9.5: 내장 브라우저 광고 차단 ON/OFF (요청/리다이렉트/팝업 차단) */
    adBlockEnabled: Boolean = true,
    /** 뒤로가기/앞으로가기 가능 여부가 바뀔 때 호출 (웹 탐색 바 버튼 상태용). */
    onNavStateChanged: (canGoBack: Boolean, canGoForward: Boolean) -> Unit = { _, _ -> },
    /** v0.9.3: 백그라운드 오디오 유지 옵션 — 웹 오디오가 포커스 상실·백그라운드에서도 계속 나오게 한다. */
    keepAudioInBackground: Boolean = false,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val activity = remember(ctx) { ctx.findActivity() }

    // v0.9.5: WebViewClient/ChromeClient 는 factory 에서 한 번만 만들어지므로
    // 최신 광고차단 ON/OFF · 페이지 URL · User-Agent 는 State/AtomicReference 로 공유한다.
    val adBlockEnabledState = rememberUpdatedState(adBlockEnabled)
    val onMediaUrlState = rememberUpdatedState(onMediaUrl)
    val onLogState = rememberUpdatedState(onLog)
    val currentPageUrlRef = remember {
        java.util.concurrent.atomic.AtomicReference<String?>(loadUrl.trim().takeIf { WebUrlUtils.isHttpUrl(it) })
    }
    val currentUserAgentRef = remember {
        java.util.concurrent.atomic.AtomicReference<String?>(WebUrlUtils.userAgent(desktopUA))
    }
    val lastAdLogAtRef = remember { java.util.concurrent.atomic.AtomicLong(0L) }
    val adBlockLogCountRef = remember { java.util.concurrent.atomic.AtomicInteger(0) }
    val emitMediaUrl: (String) -> Unit = { u ->
        try {
            onMediaUrlState.value(u, currentPageUrlRef.get(), currentUserAgentRef.get())
        } catch (_: Throwable) {
        }
    }
    val logBlocked: (String, String) -> Unit = { kind, u ->
        try {
            val now = System.currentTimeMillis()
            val last = lastAdLogAtRef.get()
            if (now - last >= 1200L && lastAdLogAtRef.compareAndSet(last, now)) {
                val n = adBlockLogCountRef.incrementAndGet()
                if (n <= 5 || n % 10 == 0) {
                    onLogState.value("🚫 ${kind} 차단(${n}): ${u.take(90)}")
                }
            }
        } catch (_: Throwable) {
        }
    }

    var progress by remember { mutableIntStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var pageGeneration by remember { mutableIntStateOf(0) }
    var webCanGoBack by remember { mutableStateOf(false) }

    // ===== 전체화면 커스텀 뷰 (CNN·YouTube·웹 영상 전체화면 재생) =====
    var isFullscreen by remember { mutableStateOf(false) }
    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var customViewCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    var savedOrientation by remember { mutableStateOf<Int?>(null) }
    var fullscreenApplied by remember { mutableStateOf(false) }

    val teardownFullscreen: () -> Unit = {
        val v = fullscreenView
        try {(v?.parent as? ViewGroup)?.removeView(v)} catch (_: Throwable) {}
        fullscreenView = null
        customViewCallback = null
        isFullscreen = false
    }

    // 전체화면 진입/종료 시 시스템 바 숨김·복원 + 화면 회전 + 뒤로가기 대응
    LaunchedEffect(isFullscreen) {
        if (isFullscreen && !fullscreenApplied) {
            fullscreenApplied = true
            if (activity != null) {
                savedOrientation = activity.requestedOrientation
                try {
                    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } catch (_: Throwable) {}
                try {
                    val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    controller.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                } catch (_: Throwable) {}
            }
            onLog("전체화면 재생 시작")
        } else if (!isFullscreen && fullscreenApplied) {
            fullscreenApplied = false
            if (activity != null) {
                savedOrientation?.let { o ->
                    try { activity.requestedOrientation = o } catch (_: Throwable) {}
                }
                try {
                    WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                        .show(WindowInsetsCompat.Type.systemBars())
                } catch (_: Throwable) {}
            }
            savedOrientation = null
            fullscreenView?.let { v ->
                try {(v.parent as? ViewGroup)?.removeView(v)} catch (_: Throwable) {}
            }
            fullscreenView = null
            onLog("전체화면 종료")
        }
    }

    // 전체화면 중 뒤로가기 → 전체화면 종료, 그 외엔 웹 히스토리 뒤로가기
    BackHandler(enabled = isFullscreen || webCanGoBack) {
        if (isFullscreen) {
            val cb = customViewCallback
            try { cb?.onCustomViewHidden() } catch (_: Throwable) {}
            teardownFullscreen()
        } else {
            webView?.let { wv -> if (wv.canGoBack()) wv.goBack() }
        }
    }

    LaunchedEffect(loadUrl) {
        webView?.let { wv -> if (wv.url != loadUrl) wv.loadUrl(loadUrl) }
    }

    LaunchedEffect(speed, webView) {
        webView?.applyPlaybackSpeed(speed)
    }

    // v0.9.3: 백그라운드 오디오 유지 옵션 — WebView 는 onPause 를 호출하지 않아 홈 이동 후에도 재생을 유지한다.
    // 옵션이 켜지면 로그로 상태를 남기고, 화면 꺼짐 중에도 재생되도록 keepScreenOn 없이 동작하게 둔다.
    LaunchedEffect(keepAudioInBackground, webView) {
        if (webView != null) {
            onLog("백그라운드 오디오: ${if (keepAudioInBackground) "ON" else "OFF"}")
        }
    }

    // 모바일 ↔ 데스크톱 UA 전환 (초기화 때 factory 에서 이미 desktopUA 에 맞는 UA 를 넣으므로 첫 로딩 때는 reload 안 함)
    LaunchedEffect(desktopUA, webView) {
        val wv = webView ?: return@LaunchedEffect
        val ua = WebUrlUtils.userAgent(desktopUA)
        currentUserAgentRef.set(ua)
        if (wv.settings.userAgentString != ua) {
            wv.settings.userAgentString = ua
            onLog("UA 변경: ${if (desktopUA) "데스크톱" else "모바일"}")
            wv.reload()
        }
    }

    // v0.9.5: 광고 차단 ON/OFF 변경 시 로그 (이후 요청부터 즉시 적용)
    LaunchedEffect(adBlockEnabled, webView) {
        val wv = webView ?: return@LaunchedEffect
        onLog("광고 차단: ${if (adBlockEnabled) "ON" else "OFF"}")
        if (adBlockEnabled) {
            // 이미 열려 있는 missav 페이지라면 ON 전환 즉시 스크립트 차단을 적용한다.
            val cur = currentPageUrlRef.get()
            if (cur != null && WebUrlUtils.isHttpUrl(cur)) {
                try {
                    wv.evaluateJavascript(AD_BLOCK_JS, null)
                } catch (_: Throwable) {
                }
            }
        }
    }

    // 외부 reload 트리거
    LaunchedEffect(reloadKey) {
        if (reloadKey > 0) {
            webView?.reload()
        }
    }

    LaunchedEffect(pageGeneration, webView) {
        val wv = webView ?: return@LaunchedEffect
        // 초기 로딩 직후 DOM 이 늦게 구성되는 사이트를 위해 몇 차례 재주입한다.
        repeat(3) {
            delay(1500)
            try {
                wv.injectAudioCaptureScript()
            } catch (e: Exception) {
                onLog("re-inject fail: ${e.message}")
            }
        }
    }

    // 컴포지션이 해제될 때 WebView 를 명시적으로 파괴해 메모리 누수를 막는다.
    DisposableEffect(Unit) {
        onDispose {
            if (isFullscreen) {
                try {
                    activity?.let { act ->
                        WindowCompat.getInsetsController(act.window, act.window.decorView)
                            .show(WindowInsetsCompat.Type.systemBars())
                        savedOrientation?.let { act.requestedOrientation = it }
                    }
                } catch (_: Throwable) {}
            }
            webView?.let { wv ->
                try { wv.stopLoading() } catch (_: Exception) {}
                try { wv.removeJavascriptInterface("AndroidBridge") } catch (_: Exception) {}
                try { (wv.parent as? android.view.ViewGroup)?.removeView(wv) } catch (_: Exception) {}
                try { wv.destroy() } catch (_: Exception) {}
            }
        }
    }

    // 부모 Box(Modifier.weight(1f).fillMaxWidth())가 남은 높이를 그대로 주고,
    // 내부 WebView 는 MATCH_PARENT 로 그 영역을 100% 채운다. (v0.8.7 웹 풀사이즈 보장)
    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                val wv = WebView(context).apply {
                    setBackgroundColor(android.graphics.Color.BLACK)
                    // ===== v0.8.7: 웹 화면 100% 채움 + 스크롤·터치 보장 =====
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    isNestedScrollingEnabled = true
                    isVerticalScrollBarEnabled = true
                    isHorizontalScrollBarEnabled = false
                    overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                    scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
                    isFocusable = true
                    isFocusableInTouchMode = true
                }

                // 쿠키 매니저 설정 (로그인 세션·서드파티 쿠키 유지)
                CookieManager.getInstance().apply {
                    setAcceptCookie(true)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        setAcceptThirdPartyCookies(wv, true)
                    }
                }

                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    cacheMode = WebSettings.LOAD_DEFAULT
                    loadWithOverviewMode = true
                    useWideViewPort = true
                    setSupportZoom(true)
                    builtInZoomControls = false
                    displayZoomControls = false
                    loadsImagesAutomatically = true
                    blockNetworkImage = false
                    textZoom = 100
                    allowContentAccess = true
                    allowFileAccess = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
                    javaScriptCanOpenWindowsAutomatically = false
                    // target="_blank" / popup 도 onCreateWindow 로 받아 현재 WebView 에서 연다
                    setSupportMultipleWindows(true)

                    // 모바일/데스크톱 Chrome UA (WebPrefs 데스크톱 모드 상태에 맞춰 초기화)
                    userAgentString = WebUrlUtils.userAgent(desktopUA)
                    currentUserAgentRef.set(userAgentString)
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                }

                wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)

                wv.webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        progress = newProgress
                    }

                    override fun onConsoleMessage(
                        consoleMessage: android.webkit.ConsoleMessage?
                    ): Boolean {
                        val msg = consoleMessage?.message() ?: return false
                        if (msg.contains("[SPlayer]")) onLog("console: $msg")
                        return true
                    }

                    // CNN·YouTube 등 웹 영상 전체화면 재생
                    override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                        if (view == null) {
                            try { callback?.onCustomViewHidden() } catch (_: Throwable) {}
                            return
                        }
                        if (isFullscreen) teardownFullscreen()
                        try {(view.parent as? ViewGroup)?.removeView(view)} catch (_: Throwable) {}
                        fullscreenView = view
                        customViewCallback = callback
                        isFullscreen = true
                    }

                    override fun onHideCustomView() {
                        teardownFullscreen()
                    }

                    // target="_blank" / window.open 새 창 → 현재 WebView 에서 이어서 열기
                    override fun onCreateWindow(
                        view: WebView?,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: Message?
                    ): Boolean {
                        val parent = view ?: return false
                        if (adBlockEnabledState.value && !isUserGesture) {
                            logBlocked("자동 팝업", "(no-gesture)")
                            return false
                        }
                        try {
                            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                            // 임시 WebView 로 새 창의 목표 URL 을 받아 현재 WebView 에서 연다.
                            // (같은 WebView 를 transport 에 넣는 방식은 기기/버전에 따라 동작이 갈릴 수 있어
                            //  임시 WebView 의 onPageStarted/shouldOverrideUrlLoading 에서 URL 을 가로채 전달한다.)
                            val popup = WebView(parent.context)
                            popup.settings.javaScriptEnabled = false
                            popup.settings.allowFileAccess = false
                            popup.webViewClient = object : WebViewClient() {
                                private var forwarded = false

                                fun forward(u: String?) {
                                    if (forwarded || u.isNullOrBlank()) return
                                    if (u.startsWith("about:") || u.startsWith("data:") || u.startsWith("blob:")) return
                                    val resolved = WebUrlUtils.resolveNavigationUrl(u) ?: return
                                    forwarded = true
                                    // v0.9.5: 광고 차단 ON 이면 광고성 팝업/자동 외부 팝업은 열지 않는다
                                    if (AdBlockPolicy.shouldBlockPopup(resolved, adBlockEnabledState.value, currentPageUrlRef.get(), isUserGesture)) {
                                        logBlocked("광고 팝업", resolved)
                                        parent.post {
                                            try { (popup.parent as? ViewGroup)?.removeView(popup) } catch (_: Throwable) {}
                                            try { popup.destroy() } catch (_: Throwable) {}
                                        }
                                        return
                                    }
                                    onLog("새 창 링크 → 현재 WebView에서 열기: ${resolved.take(90)}")
                                    parent.post {
                                        try { parent.loadUrl(resolved) } catch (_: Throwable) {}
                                        try { (popup.parent as? ViewGroup)?.removeView(popup) } catch (_: Throwable) {}
                                        try { popup.destroy() } catch (_: Throwable) {}
                                    }
                                }

                                override fun shouldOverrideUrlLoading(
                                    v: WebView?, request: WebResourceRequest?
                                ): Boolean {
                                    forward(request?.url?.toString())
                                    return true
                                }

                                override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) {
                                    super.onPageStarted(v, url, favicon)
                                    forward(url)
                                }
                            }
                            transport.webView = popup
                            resultMsg.sendToTarget()
                            // 임시 WebView 를 창에 붙여 로딩이 진행되도록 한다 (1x1 크기, 전달 직후 파괴)
                            try {
                                val decor = activity?.window?.decorView as? ViewGroup
                                decor?.addView(popup, ViewGroup.LayoutParams(1, 1))
                            } catch (_: Throwable) {}
                            // 전달이 안 되는 페이지를 위해 5초 뒤 정리
                            parent.postDelayed({
                                try {
                                    (popup.parent as? ViewGroup)?.removeView(popup)
                                    popup.destroy()
                                } catch (_: Throwable) {}
                            }, 5000)
                            return true
                        } catch (e: Throwable) {
                            onLog("onCreateWindow 실패: ${e.message}")
                            return false
                        }
                    }

                    // v0.9.2: DRM(EME) 재생에 필요한 RESOURCE_PROTECTED_MEDIA_ID 만 허용하고,
                    // 카메라·마이크 등 다른 민감 권한 요청은 기존대로 거부한다.
                    override fun onPermissionRequest(request: PermissionRequest?) {
                        try {
                            val resources = request?.resources?.toList() ?: emptyList()
                            if (WebPermissionPolicy.allowsProtectedMedia(resources)) {
                                onLog("웹 보호 미디어(DRM) 권한 허용: ${PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID}")
                                request?.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID))
                                val denied = WebPermissionPolicy.deniedResources(resources)
                                if (denied.isNotEmpty()) {
                                    onLog("웹 권한 거부(미허용): ${denied.joinToString(",")}")
                                }
                            } else {
                                onLog("웹 권한 요청 거부: ${resources.joinToString(",")}")
                                request?.deny()
                            }
                        } catch (t: Throwable) {
                            try {
                                request?.deny()
                            } catch (_: Throwable) {}
                        }
                    }
                }

                wv.webViewClient = object : WebViewClient() {
                    private fun reportNav(v: WebView?) {
                        if (v == null) return
                        val canBack = v.canGoBack()
                        val canForward = v.canGoForward()
                        webCanGoBack = canBack
                        onNavStateChanged(canBack, canForward)
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        url?.let {
                            onUrlChanged(it)
                            if (WebUrlUtils.isHttpUrl(it)) currentPageUrlRef.set(it)
                        }
                        onLog("page started: $url")
                        pageGeneration++
                        reportNav(view)

                        // ★ 광고 차단 ON 일 때만 missav 등 광고 스크립트 사전 차단 JS 주입
                        if (adBlockEnabledState.value && url != null && WebUrlUtils.isHttpUrl(url)) {
                            view?.evaluateJavascript(AD_BLOCK_JS, null)
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        url?.let { onUrlChanged(it) }
                        onLog("page finished: $url")
                        if (adBlockEnabledState.value && url != null && WebUrlUtils.isHttpUrl(url)) {
                            view?.evaluateJavascript(AD_BLOCK_JS, null)
                        }
                        view?.injectAudioCaptureScript()
                        reportNav(view)
                    }

                    // ★ 미디어 스트림 URL 감지 (.m3u8 / .mp4 등) — 요청 단계에서 포착 + 광고 차단 서브리소스 차단
                    override fun shouldInterceptRequest(
                        view: WebView?, request: WebResourceRequest?
                    ): android.webkit.WebResourceResponse? {
                        try {
                            val u = request?.url?.toString()
                            if (u != null) {
                                if (MediaUrlUtils.isMediaStreamUrl(u)) {
                                    // 미디어 스트림은 항상 감지(페이지 URL·UA 포함)하고 절대 차단하지 않는다
                                    emitMediaUrl(u)
                                } else if (AdBlockPolicy.shouldBlockRequest(u, request.isForMainFrame, adBlockEnabledState.value)) {
                                    logBlocked("광고", u)
                                    val lp = u.substringBefore('#').substringBefore('?').lowercase(Locale.US)
                                    val bm = when {
                                        lp.endsWith(".js") || lp.endsWith(".mjs") -> "application/javascript"
                                        lp.endsWith(".css") -> "text/css"
                                        lp.endsWith(".svg") -> "image/svg+xml"
                                        lp.endsWith(".gif") || lp.endsWith(".png") || lp.endsWith(".jpg") || lp.endsWith(".jpeg") || lp.endsWith(".webp") -> "image/gif"
                                        else -> "text/plain"
                                    }
                                    return WebResourceResponse(
                                        bm, "utf-8", 200, "OK",
                                        mapOf("Cache-Control" to "no-store", "Access-Control-Allow-Origin" to "*"),
                                        ByteArrayInputStream(ByteArray(0))
                                    )
                                }
                            }
                        } catch (_: Throwable) {
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    // ★ SPA URL 변경 감지 (YouTube 등)
                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                        super.doUpdateVisitedHistory(view, url, isReload)
                        url?.let {
                            onUrlChanged(it)
                            if (WebUrlUtils.isHttpUrl(it)) currentPageUrlRef.set(it)
                            onLog("history: $it")
                        }
                        reportNav(view)
                    }

                    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                    override fun onReceivedError(
                        view: WebView?, errorCode: Int, description: String?, failingUrl: String?
                    ) {
                        super.onReceivedError(view, errorCode, description, failingUrl)
                        onLog("web error $errorCode: $description @ $failingUrl")
                    }

                    override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                        val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) detail?.didCrash() == true else false
                        onLogState.value("⚠️ 웹 렌더러 종료됨 (crash=$crashed) — 앱 보호 처리")
                        try { (view?.parent as? ViewGroup)?.removeView(view) } catch (_: Throwable) {}
                        try { view?.destroy() } catch (_: Throwable) {}
                        if (webView === view) webView = null
                        return true
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?, request: WebResourceRequest?
                    ): Boolean {
                        val target = request?.url?.toString() ?: return false

                        // ===== v0.9.5: 광고 차단 ON/OFF 정책 (광고 도메인·팝업 리다이렉트 차단, OFF 면 모두 허용) =====
                        if (AdBlockPolicy.shouldBlockRedirect(target, adBlockEnabledState.value, currentPageUrlRef.get())) {
                            logBlocked("광고 이동", target)
                            return true  // 로드 차단
                        }

                        // ===== 스킴 안전 처리: http/https 외 스킴은 ERR_UNKNOWN_URL_SCHEME 방지 =====
                        val resolved = WebUrlUtils.resolveNavigationUrl(target)
                        if (resolved == null) {
                            onLog("🚫 스킴 차단: ${target.take(80)}")
                            return true
                        }
                        if (resolved == target) {
                            // http/https · about/data/blob → WebView 기본 로딩에 맡긴다
                            return false
                        }
                        // intent:// → browser_fallback_url(http/https)로 이동
                        onLog("↪ intent fallback 이동: ${resolved.take(90)}")
                        onUrlChanged(resolved)
                        view?.loadUrl(resolved)
                        return true
                    }
                }

                wv.addJavascriptInterface(
                    JsBridge(onCaption, onAudioChunk, onVideoFound, onUrlChanged, onLog) { u ->
                        emitMediaUrl(u)
                    },
                    "AndroidBridge"
                )

                wv.loadUrl(loadUrl)
                webView = wv
                onWebViewReady(wv)
                wv
            }
        )

        // 전체화면 커스텀 뷰 호스트 (전체화면일 때만 컴포지션 → 평소 WebView 터치 방해 없음)
        if (isFullscreen) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    FrameLayout(c).apply {
                        setBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
                update = { container ->
                    val v = fullscreenView
                    if (v != null && v.parent !== container) {
                        try {
                            (v.parent as? ViewGroup)?.removeView(v)
                            container.removeAllViews()
                            container.addView(
                                v,
                                FrameLayout.LayoutParams(
                                    FrameLayout.LayoutParams.MATCH_PARENT,
                                    FrameLayout.LayoutParams.MATCH_PARENT
                                )
                            )
                        } catch (_: Throwable) {}
                    }
                }
            )
        }

        // 상단 얇은 로딩 프로그레스 바
        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .align(Alignment.TopCenter),
                color = SPalette.Sky,
                trackColor = Color(0x3320A6D6)
            )
        }
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}


/**
 * 광고 스크립트 사전 차단 (missav 등 성인 사이트용).
 * - window.open 후킹
 * - 클릭 하이재킹 방지
 * - 광고 overlay 제거
 */
private val AD_BLOCK_JS = """
(function() {
  try {
    if (window.__splayerAdBlockInstalled) {
      if (window.__splayerAdSweep) window.__splayerAdSweep();
      return;
    }
    window.__splayerAdBlockInstalled = true;
    var TWO_LEVEL = {'co.kr':1,'or.kr':1,'go.kr':1,'ac.kr':1,'ne.kr':1,'co.jp':1,'or.jp':1,'go.jp':1,'ac.jp':1,'ne.jp':1,'com.cn':1,'net.cn':1,'org.cn':1,'gov.cn':1,'com.au':1,'co.uk':1,'org.uk':1,'com.tw':1,'com.hk':1,'com.sg':1};
    var AD_HOSTS = ['doubleclick.net','googlesyndication.com','googleadservices.com','adservice.google.com','adnxs.com','popads.net','popcash.net','popmyads.com','popunder.ru','exoclick.com','exosrv.com','magsrv.com','juicyads.com','trafficjunky.','trafficstars.com','traffichaus.com','trafficfactory.com','yllix.com','adsterra.com','propellerads.com','propellerclick.com','hilltopads.','onclickads.net','onclkds.com','clickadu.com','mgid.com','adskeeper.com','taboola.com','outbrain.com','tsyndicate.com','ad-maven.com','admaven.com','revcontent.com','realsrv.com','ero-advertising.com','bidgear.com','a-ads.com','galaksion.com','richads.com','pushground.com','evadav.com','monetag.com','inpagepush.com','acscdn.com','adcash.com','adreactor.com','plugrush.com','pemsrv.com','highperformanceformat.com','highcpmgate.com','effectivegatecpm.com','profitableratecpm.com','topcreativeformat.com','diffusedpassionquaking.com','rmhfrtnd.com','mnaspm.com','reebr.com','chaturbate.com','stripchat.com','bongacams.com','livejasmin.com','cam4.com','myfreecams.com','xlovecam.com','mc.yandex.ru'];
    var TRAPS = ['/pop?url=','/popup','/popunder','/pop.js','/popunder.js','/adserver','/adbanner','/banner_ad','/pagead/','/prebid','/click?','/go?','/redirect?','/redir?','/clk?','/out?','zoneid=','popunder=','click_id=','clickid=','aff_id=','affid=','subid='];
    var TRUSTED = ['google.com','youtube.com','youtu.be','naver.com','microsoft.com','apple.com','kakao.com','github.com'];
    function reg(h){if(!h)return'';var p=h.toLowerCase().replace(/\.+$/,'').split('.');if(p.length<=2)return p.join('.');var l2=p.slice(-2).join('.');return(TWO_LEVEL[l2]&&p.length>=3)?p.slice(-3).join('.'):l2;}
    function hostOf(u){try{return new URL(u,location.href).hostname.toLowerCase();}catch(e){return'';}}
    function sameSite(u){var t=hostOf(u);return !t||reg(t)===reg(location.hostname);}
    function isTrusted(h){for(var i=0;i<TRUSTED.length;i++){var d=TRUSTED[i];if(h===d||h.endsWith('.'+d))return true;}return false;}
    function isAd(u){if(!u)return false;var low=String(u).toLowerCase(),h=hostOf(u);if(h){for(var i=0;i<AD_HOSTS.length;i++)if(h.indexOf(AD_HOSTS[i])!==-1)return true;}for(var j=0;j<TRAPS.length;j++)if(low.indexOf(TRAPS[j])!==-1)return true;return false;}
    function hasMedia(el){return !!(el&&(el.tagName==='VIDEO'||el.tagName==='AUDIO'||(el.querySelector&&el.querySelector('video,audio'))));}
    try{window.open=function(){return null;};}catch(e){}
    function injectCss(){
      try{
        if(document.getElementById('splayer-adblock-css'))return;
        var st=document.createElement('style');st.id='splayer-adblock-css';
        st.textContent='ins.adsbygoogle,[id^="div-gpt-ad"],[id^="google_ads_"],[class*="popunder"],.ad-banner,.ads-banner,.ad-container,.ad-wrapper,.ad-overlay,iframe[src*="doubleclick"],iframe[src*="googlesyndication"],iframe[src*="exoclick"],iframe[src*="exosrv"],iframe[src*="magsrv"],iframe[src*="juicyads"],iframe[src*="popads"],iframe[src*="adsterra"],iframe[src*="tsyndicate"],iframe[src*="trafficjunky"],iframe[src*="realsrv"],iframe[src*="ad-maven"],iframe[src*="propellerads"],iframe[src*="hilltopads"],iframe[src*="clickadu"],iframe[src*="bidgear"]{display:none!important;visibility:hidden!important;pointer-events:none!important;}';
        (document.head||document.documentElement).appendChild(st);
      }catch(e){}
    }
    document.addEventListener('click',function(e){
      try{
        var t=e.target,a=t&&t.closest?t.closest('a[href]'):null;
        if(a&&a.href){
          var s=sameSite(a.href),h=hostOf(a.href);
          if((!e.isTrusted&&(a.target==='_blank'||(!s&&!isTrusted(h))))||(!s&&!isTrusted(h)&&isAd(a.href))){
            e.preventDefault();e.stopPropagation();return false;
          }
        }
        if(t&&!hasMedia(t)&&window.getComputedStyle){
          var cs=getComputedStyle(t),z=parseInt(cs.zIndex,10)||0;
          if((cs.position==='fixed'||cs.position==='absolute')&&z>=999){
            var r=t.getBoundingClientRect(),op=parseFloat(cs.opacity),bg=cs.backgroundColor||'';
            var tr=(op<=0.05)||bg==='transparent'||bg==='rgba(0, 0, 0, 0)';
            if(tr&&((t.innerText||'').trim().length===0)&&r.width>=window.innerWidth*0.6&&r.height>=window.innerHeight*0.5){
              t.remove();e.preventDefault();e.stopPropagation();return false;
            }
          }
        }
      }catch(err){}
    },true);
    function sweep(){
      injectCss();
      try{var fr=document.querySelectorAll('iframe[src]');for(var i=0;i<fr.length;i++)if(isAd(fr[i].src))fr[i].remove();}catch(e){}
      try{
        var vw=window.innerWidth||0,vh=window.innerHeight||0;
        if(vw>0&&vh>0){
          var ns=document.querySelectorAll('div,a,section');
          for(var j=0;j<ns.length;j++){
            var el=ns[j];if(el.__spOk||!el.style)continue;
            var pos=el.style.position;if(pos!=='fixed'&&pos!=='absolute')continue;
            if((parseInt(el.style.zIndex,10)||0)<999)continue;
            if(hasMedia(el)){el.__spOk=true;continue;}
            var r=el.getBoundingClientRect();
            if(r.width>=vw*0.6&&r.height>=vh*0.5){
              var cs=getComputedStyle(el),op=parseFloat(cs.opacity),bg=cs.backgroundColor||'';
              if(((op<=0.05)||bg==='transparent'||bg==='rgba(0, 0, 0, 0)')&&((el.innerText||'').trim().length===0))el.remove();
            }
          }
        }
      }catch(e){}
    }
    window.__splayerAdSweep=sweep;sweep();setInterval(sweep,2000);
  }catch(e){console.log('[ADBLOCK] fail: '+e);}
})();
""".trimIndent()
