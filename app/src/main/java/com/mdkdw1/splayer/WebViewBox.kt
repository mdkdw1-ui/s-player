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
import android.webkit.WebResourceRequest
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
            if (cur?.contains("missav") == true) {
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
                    javaScriptCanOpenWindowsAutomatically = true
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
                        try {
                            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                            // 임시 WebView 로 새 창의 목표 URL 을 받아 현재 WebView 에서 연다.
                            // (같은 WebView 를 transport 에 넣는 방식은 기기/버전에 따라 동작이 갈릴 수 있어
                            //  임시 WebView 의 onPageStarted/shouldOverrideUrlLoading 에서 URL 을 가로채 전달한다.)
                            val popup = WebView(parent.context)
                            popup.settings.javaScriptEnabled = true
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
                        if (adBlockEnabledState.value && url?.contains("missav") == true) {
                            view?.evaluateJavascript(AD_BLOCK_JS, null)
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        url?.let { onUrlChanged(it) }
                        onLog("page finished: $url")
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
                                    return android.webkit.WebResourceResponse(
                                        "text/plain",
                                        "utf-8",
                                        200,
                                        "OK",
                                        mapOf(
                                            "Cache-Control" to "no-store",
                                            "Access-Control-Allow-Origin" to "*"
                                        ),
                                        java.io.ByteArrayInputStream(ByteArray(0))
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

                    override fun onReceivedError(
                        view: WebView?, errorCode: Int, description: String?, failingUrl: String?
                    ) {
                        super.onReceivedError(view, errorCode, description, failingUrl)
                        onLog("web error $errorCode: $description @ $failingUrl")
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?, request: WebResourceRequest?
                    ): Boolean {
                        val target = request?.url?.toString() ?: return false

                        // ===== v0.9.5: 광고 차단 ON/OFF 정책 (광고 도메인·팝업 리다이렉트 차단, OFF 면 모두 허용) =====
                        if (AdBlockPolicy.shouldBlockNavigation(target, adBlockEnabledState.value)) {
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
    // window.open 차단
    window.open = function() {
      console.log('[ADBLOCK] window.open 차단');
      return null;
    };

    // location 변경 후킹 (외부 도메인 이동 차단)
    var origAssign = location.assign;
    var origReplace = location.replace;
    var allowed = ['missav.ws', 'missav01.com', 'missav.ai', 'missav.com'];

    function checkUrl(url) {
      if (!url) return false;
      for (var i = 0; i < allowed.length; i++) {
        if (url.indexOf(allowed[i]) !== -1) return false;
      }
      return true;  // 차단 대상
    }

    try {
      Object.defineProperty(location, 'href', {
        set: function(url) {
          if (checkUrl(url)) {
            console.log('[ADBLOCK] href 이동 차단: ' + url);
          } else {
            window.location.href = url;
          }
        }
      });
    } catch (e) {}

    // 클릭 하이재킹 방지 (a 태그 광고)
    document.addEventListener('click', function(e) {
      var a = e.target.closest && e.target.closest('a');
      if (a && a.href && checkUrl(a.href)) {
        console.log('[ADBLOCK] 링크 차단: ' + a.href);
        e.preventDefault();
        e.stopPropagation();
        return false;
      }
    }, true);

    // 광고 overlay 자동 제거 (주기적)
    setInterval(function() {
      // 일반적인 광고 overlay 셀렉터
      var adSelectors = [
        '[class*="popup"]',
        '[class*="overlay"]',
        '[id*="popup"]',
        '[id*="ad-"]',
        '[class*="ad-wrap"]',
        'iframe[src*="ad"]',
        'iframe[src*="pop"]',
      ];
      adSelectors.forEach(function(sel) {
        document.querySelectorAll(sel).forEach(function(el) {
          if (el.style && !el.__adblockChecked) {
            el.__adblockChecked = true;
            var src = (el.src || '') + (el.href || '');
            for (var i = 0; i < allowed.length; i++) {
              if (src.indexOf(allowed[i]) !== -1) return;  // missav 자체는 유지
            }
            // 3초 후 제거 (깜빡임 방지)
            setTimeout(function() { if (el.parentNode) el.style.display = 'none'; }, 100);
          }
        });
      });
    }, 2000);

    console.log('[ADBLOCK] 활성화');
  } catch (e) {
    console.log('[ADBLOCK] 실패: ' + e);
  }
})();
""".trimIndent()
