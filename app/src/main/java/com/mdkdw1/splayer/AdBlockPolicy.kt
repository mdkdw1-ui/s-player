package com.mdkdw1.splayer

import java.util.Locale

/**
 * v0.9.5: 내장 웹 브라우저 광고 차단 ON/OFF 순수 정책.
 *
 * - [shouldBlockRequest] : `shouldInterceptRequest` 서브리소스(광고 스크립트/이미지/트래커) 차단.
 *   메인 문서(`isForMainFrame`), 미디어 스트림(.m3u8/.mp4/.mpd/.ts/.m4s), 오디오, 문서(.html 등)는
 *   절대 차단하지 않는다(오탐 방지).
 * - [shouldBlockNavigation] : `shouldOverrideUrlLoading` 의 광고 도메인/팝업 리다이렉트 차단.
 * - [shouldBlockPopup] : `onCreateWindow`(window.open / target=_blank) 새 창 차단.
 *   ON 일 때 광고 도메인/패턴은 물론, 사용자 제스처 없는 외부 도메인(다른 사이트) 자동 팝업도 막는다.
 * - OFF([enabled] = false) 이면 모든 함수가 false → 기존처럼 모두 허용.
 *
 * 순수 Kotlin (Android 의존성 없음 → JVM 단위 테스트 가능).
 */
object AdBlockPolicy {

    /** 주요 광고·트래커 도메인 (호스트 또는 그 서브도메인이면 차단). */
    val AD_DOMAINS: List<String> = listOf(
        // Google 광고 계열
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "2mdn.net",
        // 대형 광고 네트워크 / 팝언더
        "adnxs.com",
        "popads.net",
        "popcash.net",
        "exoclick.com",
        "exosrv.com",
        "juicyads.com",
        "trafficjunky.net",
        "yllix.com",
        "adsterra.com",
        "propellerads.com",
        "hilltopads.net",
        "onclickads.net",
        "clickadu.com",
        "mgid.com",
        "taboola.com",
        "outbrain.com",
        "traffic-media.co",
        "tsyndicate.com",
        "ad-maven.com",
        "revcontent.com",
        "popunder.ru",
        "realsrv.com",
        "ero-advertising.com",
        "trafficfactory.com",
        "trafficstars.com", "traffichaus.com", "magsrv.com", "bidgear.com",
        "a-ads.com", "adskeeper.com", "galaksion.com", "richads.com",
        "pushground.com", "evadav.com", "monetag.com", "inpagepush.com",
        "onclkds.com", "acscdn.com", "adtrue.com", "adxpansion.com",
        "plugrush.com", "adreactor.com", "adcash.com", "propellerclick.com",
        "popmyads.com", "bidvertiser.com", "clicksor.com", "zeroredirect.com",
        "admaven.com", "highperformanceformat.com", "highcpmgate.com",
        "effectivegatecpm.com", "profitableratecpm.com", "diffusedpassionquaking.com",
        "pemsrv.com", "rmhfrtnd.com", "mnaspm.com", "reebr.com",
        "chaturbate.com", "stripchat.com", "bongacams.com", "livejasmin.com",
        "cam4.com", "myfreecams.com", "xlovecam.com", "mc.yandex.ru",
        // 광고 입찰/분석/추적
        "adform.net",
        "amazon-adsystem.com",
        "criteo.com",
        "criteo.net",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "smartadserver.com",
        "quantserve.com",
        "scorecardresearch.com",
        "moatads.com",
        "bidswitch.net",
        "contextweb.com",
        "adroll.com",
        "sharethrough.com",
        "teads.tv",
        "vidoomy.com"
    )

    /** 명백한 광고 URL 경로/쿼리 패턴 (소문자 비교). */
    val AD_PATH_PATTERNS: List<String> = listOf(
        "/pop?url=",
        "/popup",
        "/ad/",
        "/ads/",
        "/adv/",
        "/advert",
        "/adserver", "/popunder", "/pop.js", "/popunder.js", "/adbanner", "/banner_ad", "/pagead/", "/prebid", "/gpt/pubads", "/vast?", "/ima3.js", "zoneid=", "popunder="
    )

    /** 미디어 스트림 확장자 — 광고 차단 오탐 금지. */
    private val MEDIA_STREAM_EXTENSIONS = listOf("m3u8", "mp4", "mpd", "ts", "m4s", "m4v", "webm", "mkv", "mov", "3gp")

    /** 오디오 확장자 — 절대 차단하지 않는다. */
    private val AUDIO_EXTENSIONS = listOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac")

    /** 문서(본문) 확장자 — 절대 차단하지 않는다. */
    private val DOCUMENT_EXTENSIONS = listOf("html", "htm", "xhtml", "shtml")

    /** 두 단계 공개 접미사 (registrable domain 계산용 간이 목록). */
    private val SECOND_LEVEL_SUFFIXES = setOf(
        "co.kr", "or.kr", "go.kr", "ac.kr", "ne.kr",
        "co.jp", "or.jp", "go.jp", "ac.jp", "ne.jp",
        "com.cn", "net.cn", "org.cn", "gov.cn",
        "com.au", "co.uk", "org.uk", "com.tw", "com.hk", "com.sg"
    )

    /** 자동 팝업이라도 허용할 주요 서비스 도메인(사용자 클릭 없이 열리는 정상 인증/공유 창 등). */
    private val TRUSTED_POPUP_DOMAINS = listOf(
        "google.com", "youtube.com", "youtu.be", "naver.com", "microsoft.com", "apple.com"
    )

    private val HTTP_SCHEME = Regex("^(https?)://", RegexOption.IGNORE_CASE)
    private val HOST_PORT = Regex("^(https?)://([^/?#\\s]+)", RegexOption.IGNORE_CASE)

    /** URL 에서 소문자 호스트 추출 (실패 시 null). */
    fun hostOf(url: String?): String? {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty() || !HTTP_SCHEME.containsMatchIn(raw)) return null
        return try {
            val uri = java.net.URI(raw)
            uri.host?.lowercase(Locale.US)?.trimEnd('.')?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            val m = HOST_PORT.find(raw) ?: return null
            var authority = m.groupValues[2].substringAfterLast('@')
            if (authority.startsWith("[")) {
                val close = authority.indexOf(']')
                if (close < 0) return null
                authority.substring(0, close + 1).lowercase(Locale.US).trimEnd('.')
            } else {
                authority.substringBefore(':').lowercase(Locale.US).trimEnd('.').takeIf { it.isNotBlank() }
            }
        }
    }

    /** 경로 + 쿼리(소문자, 프래그먼트 제외). 예: `https://a.com/Ad/1?x=1#f` → `/ad/1?x=1` */
    fun pathAndQueryOf(url: String?): String {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val noFragment = raw.substringBefore('#')
        val schemeIdx = noFragment.indexOf("://")
        val start = if (schemeIdx >= 0) {
            val slash = noFragment.indexOf('/', schemeIdx + 3)
            if (slash < 0) "/" else noFragment.substring(slash)
        } else {
            if (noFragment.startsWith("/")) noFragment else "/$noFragment"
        }
        return start
    }

    private fun pathExtension(url: String?): String? {
        val path = pathAndQueryOf(url).substringBefore('?').lowercase(Locale.US)
        val seg = path.substringAfterLast('/')
        if (!seg.contains('.')) return null
        val ext = seg.substringAfterLast('.')
        return ext.takeIf { it.isNotEmpty() && it.length in 2..5 && it.all { c -> c.isLetterOrDigit() } }
    }

    /** 미디어 스트림(.m3u8/.mp4/.mpd/.ts/.m4s 등) 또는 오디오 URL 인지 — 광고 차단 예외. */
    fun isMediaOrAudioUrl(url: String?): Boolean {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return false
        if (MediaUrlUtils.isMediaStreamUrl(raw)) return true
        val ext = pathExtension(raw) ?: return false
        return ext in MEDIA_STREAM_EXTENSIONS || ext in AUDIO_EXTENSIONS
    }

    /** 본문 문서(.html/.htm 등) URL 인지 — 광고 차단 예외. */
    fun isDocumentUrl(url: String?): Boolean {
        val ext = pathExtension(url) ?: return false
        return ext in DOCUMENT_EXTENSIONS
    }

    /** 등록 가능 도메인(간이): `a.b.example.co.kr` → `example.co.kr` */
    fun registrableDomain(host: String): String {
        val h = host.lowercase(Locale.US).trim('.')
        val parts = h.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return h
        val lastTwo = parts.takeLast(2).joinToString(".")
        if (lastTwo in SECOND_LEVEL_SUFFIXES && parts.size >= 3) {
            return parts.takeLast(3).joinToString(".")
        }
        return lastTwo
    }

    /** 호스트가 광고/트래커 도메인 목록에 해당하는지. */
    fun isAdHost(host: String?): Boolean {
        val h = host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
        if (h.isEmpty()) return false
        return AD_DOMAINS.any { d -> h == d || h.endsWith(".$d") }
    }

    /** URL 이 알려진 광고 도메인/경로 패턴에 걸리는지 (미디어/문서 예외는 호출부에서 먼저 검사). */
    fun matchesAdRule(url: String?): Boolean {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return false
        if (isAdHost(hostOf(raw))) return true
        val pq = pathAndQueryOf(raw).lowercase(Locale.US)
        return AD_PATH_PATTERNS.any { pq.contains(it) }
    }

    private val SUSPICIOUS_TRACKING_PATTERNS = listOf(
        "/click?", "/go?", "/redirect?", "/redir?", "/track?", "/clk?", "/out?",
        "/pop?", "/popunder", "click_id=", "clickid=", "aff_id=", "affid=",
        "subid=", "sub_id=", "zoneid=", "popunder=", "campaign_id="
    )
    private val TRUSTED_AUTH_DOMAINS = listOf(
        "accounts.google.com", "appleid.apple.com", "nid.naver.com", "kauth.kakao.com", "github.com"
    )
    fun isSuspiciousTrackingUrl(url: String?): Boolean {
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val pq = pathAndQueryOf(raw).lowercase(Locale.US)
        return SUSPICIOUS_TRACKING_PATTERNS.any { pq.contains(it) }
    }
    private fun isTrustedPopupHost(host: String): Boolean =
        TRUSTED_POPUP_DOMAINS.any { d -> host == d || host.endsWith(".$d") } ||
            TRUSTED_AUTH_DOMAINS.any { d -> host == d || host.endsWith(".$d") }
    fun shouldBlockRedirect(url: String?, enabled: Boolean, pageUrl: String?): Boolean {
        if (!enabled) return false
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty() || !HTTP_SCHEME.containsMatchIn(raw)) return false
        if (isMediaOrAudioUrl(raw) || isDocumentUrl(raw)) return false
        if (matchesAdRule(raw)) return true
        val targetHost = hostOf(raw) ?: return false
        val pageHost = hostOf(pageUrl) ?: return false
        if (targetHost == pageHost || registrableDomain(targetHost) == registrableDomain(pageHost)) return false
        if (isTrustedPopupHost(targetHost)) return false
        return isSuspiciousTrackingUrl(raw)
    }

    /**
     * `shouldInterceptRequest` 서브리소스 차단 여부.
     * - OFF → false
     * - http/https 가 아니거나 메인 문서(isForMainFrame) → false
     * - 미디어/오디오/문서 URL → false (절대 오탐 차단 금지)
     * - 광고 도메인/패턴 → true
     */
    fun shouldBlockRequest(url: String?, isForMainFrame: Boolean, enabled: Boolean): Boolean {
        if (!enabled) return false
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty() || !HTTP_SCHEME.containsMatchIn(raw)) return false
        if (isForMainFrame) return false
        if (isMediaOrAudioUrl(raw) || isDocumentUrl(raw)) return false
        return matchesAdRule(raw)
    }

    /**
     * `shouldOverrideUrlLoading` 리다이렉트/이동 차단 여부.
     * - OFF → false
     * - 비 http(s) → false (스킴 필터가 별도 처리)
     * - 미디어/오디오/문서 URL → false
     * - 광고 도메인/패턴(/pop?url=, /popup 등) → true
     */
    fun shouldBlockNavigation(url: String?, enabled: Boolean): Boolean {
        if (!enabled) return false
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty() || !HTTP_SCHEME.containsMatchIn(raw)) return false
        if (isMediaOrAudioUrl(raw) || isDocumentUrl(raw)) return false
        return matchesAdRule(raw)
    }

    /**
     * `onCreateWindow` 팝업 차단 여부.
     * - OFF → false
     * - 비 http(s) / 미디어·오디오·문서 → false
     * - 광고 도메인/패턴 → 항상 true
     * - [isUserGesture] 가 true(사용자가 직접 누른 링크)면 외부 도메인이라도 허용
     * - 사용자 제스처 없는 자동 팝업이 현재 페이지와 다른 사이트(registrable domain)면 차단
     *   (같은 사이트·서브도메인, 신뢰 도메인은 허용)
     */
    fun shouldBlockPopup(
        url: String?,
        enabled: Boolean,
        pageUrl: String?,
        isUserGesture: Boolean = false
    ): Boolean {
        if (!enabled) return false
        val raw = url?.trim().orEmpty()
        if (raw.isEmpty() || !HTTP_SCHEME.containsMatchIn(raw)) return false
        if (isMediaOrAudioUrl(raw) || isDocumentUrl(raw)) return false
        if (matchesAdRule(raw)) return true
        val targetHost = hostOf(raw) ?: return false
        val pageHost = hostOf(pageUrl) ?: return false
        if (targetHost == pageHost) return false
        if (registrableDomain(targetHost) == registrableDomain(pageHost)) return false
        if (isTrustedPopupHost(targetHost)) return false
        if (isUserGesture) return isSuspiciousTrackingUrl(raw)
        return true
    }
}
