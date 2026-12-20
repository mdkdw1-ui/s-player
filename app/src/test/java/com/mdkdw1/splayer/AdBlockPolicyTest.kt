package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.5: 내장 브라우저 광고 차단 ON/OFF 순수 정책 테스트.
 */
class AdBlockPolicyTest {

    // ===== OFF 전환: 무엇도 차단하지 않는다 =====

    @Test
    fun disabled_neverBlocksAnything() {
        val adUrls = listOf(
            "https://sec.doubleclick.net/ads/x.js",
            "https://missav01.com/ko/pop?url=https://evil.example",
            "https://www.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://ads.example.com/popup/advert"
        )
        for (u in adUrls) {
            assertFalse("request $u", AdBlockPolicy.shouldBlockRequest(u, isForMainFrame = false, enabled = false))
            assertFalse("nav $u", AdBlockPolicy.shouldBlockNavigation(u, enabled = false))
            assertFalse("popup $u", AdBlockPolicy.shouldBlockPopup(u, enabled = false, pageUrl = "https://missav01.com/ko/x", isUserGesture = false))
        }
    }

    // ===== ON: 알려진 광고/트래커 도메인 차단 =====

    @Test
    fun enabled_blocksKnownAdTrackerDomains_andSubdomains() {
        val adUrls = listOf(
            "https://doubleclick.net/x",
            "https://securepubads.g.doubleclick.net/tag/js/gpt.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://www.googleadservices.com/pagead/conversion.js",
            "https://adservice.google.com/adsid/integrator.js",
            "https://ib.adnxs.com/ttj?id=1",
            "https://cdn.popads.net/pop.js",
            "https://popcash.net/switch.js",
            "https://syndication.exoclick.com/ads.php",
            "https://cwstatic.juicyads.com/js/c6.js",
            "https://trafficjunky.net/banner.js",
            "https://yllix.com/ads.js",
            "https://adsterra.com/pop.js",
            "https://propellerads.com/rt.js",
            "https://taboola.com/libtrc/x.js",
            "https://cdn.taboola.com/libtrc/x.js",
            "https://outbrain.com/outbrain.js",
            "https://mgid.com/api/x.js",
            "https://clickadu.com/x.js",
            "https://hilltopads.net/x.js",
            "https://onclickads.net/x.js",
            "https://tsyndicate.com/x.js",
            "https://ad-maven.com/x.js",
            "https://revcontent.com/x.js",
            "https://traffic-media.co/x.js",
            "https://amazon-adsystem.com/aax2/amzn_ads.js",
            "https://criteo.com/x.js"
        )
        for (u in adUrls) {
            assertTrue("request should block: $u", AdBlockPolicy.shouldBlockRequest(u, isForMainFrame = false, enabled = true))
            assertTrue("nav should block: $u", AdBlockPolicy.shouldBlockNavigation(u, enabled = true))
            assertTrue("popup should block: $u", AdBlockPolicy.shouldBlockPopup(u, enabled = true, pageUrl = "https://www.youtube.com/", isUserGesture = true))
        }
    }

    @Test
    fun enabled_blocksObviousAdPathPatterns() {
        val pathUrls = listOf(
            "https://missav01.com/ko/pop?url=https://example.com/x",
            "https://missav01.com/ko/popup",
            "https://example.com/ads/banner.js",
            "https://example.com/ad/728x90.png",
            "https://example.com/adv/loader",
            "https://example.com/advert/banner",
            "https://example.com/adserver/zone"
        )
        for (u in pathUrls) {
            assertTrue("request: $u", AdBlockPolicy.shouldBlockRequest(u, isForMainFrame = false, enabled = true))
            assertTrue("nav: $u", AdBlockPolicy.shouldBlockNavigation(u, enabled = true))
        }
    }

    @Test
    fun adHostSubdomainMatchingDoesNotMatchLookalikeDomains() {
        assertTrue(AdBlockPolicy.isAdHost("doubleclick.net"))
        assertTrue(AdBlockPolicy.isAdHost("a.b.doubleclick.net"))
        assertFalse(AdBlockPolicy.isAdHost("notdoubleclick.net"))
        assertFalse(AdBlockPolicy.isAdHost("doubleclick.net.example.com"))
        assertFalse(AdBlockPolicy.isAdHost(null))
        assertFalse(AdBlockPolicy.isAdHost(""))
    }

    // ===== 정상 사이트/미디어/오디오/본문 절대 오탐 차단 금지 =====

    @Test
    fun normalPagesAndCdnStreams_areNeverBlocked() {
        val okUrls = listOf(
            "https://missav01.com/ko/dldss-597",
            "https://c.surrit.com/25102f41-cd85-4471-b284-076f32b1728f/playlist.m3u8",
            "https://c.surrit.com/25102f41/seg-1.ts",
            "https://c.surrit.com/25102f41/init.m4s",
            "https://cdn.example.com/video/720.mp4",
            "https://cdn.example.com/video/master.mpd",
            "https://www.youtube.com/watch?v=abc",
            "https://play.google.com/store/apps",
            "https://www.naver.com/",
            "https://edition.cnn.com/",
            "https://en.wikipedia.org/wiki/Test",
            "https://cdn.example.com/audio/track.mp3",
            "https://cdn.example.com/audio/track.m4a",
            "https://cdn.example.com/page.html"
        )
        for (u in okUrls) {
            assertFalse("request: $u", AdBlockPolicy.shouldBlockRequest(u, isForMainFrame = false, enabled = true))
            assertFalse("nav: $u", AdBlockPolicy.shouldBlockNavigation(u, enabled = true))
            // 같은 사이트에서 열리는 팝업은 허용(외부 자동 팝업 규칙은 별도 테스트)
            assertFalse("popup same-site: $u", AdBlockPolicy.shouldBlockPopup(u, enabled = true, pageUrl = u, isUserGesture = false))
        }
    }

    @Test
    fun mediaStreamsAndAudio_neverBlockedEvenOnAdLikeDomainOrPath() {
        val protected = listOf(
            "https://ads.example.com/video.mp4",
            "https://ads.example.com/live/playlist.m3u8?token=1",
            "https://doubleclick.net/video/ad.mp4",
            "https://example.com/ads/segment.ts",
            "https://example.com/ad/chunk.m4s",
            "https://example.com/ads/audio.mp3",
            "https://example.com/ads/audio.m4a",
            "https://example.com/ads/broadcast.mpd",
            "https://example.com/ads/doc.html"
        )
        for (u in protected) {
            assertFalse("media/audio/doc must not be blocked: $u", AdBlockPolicy.shouldBlockRequest(u, isForMainFrame = false, enabled = true))
            assertFalse("media/audio/doc nav: $u", AdBlockPolicy.shouldBlockNavigation(u, enabled = true))
            assertFalse("media/audio/doc popup: $u", AdBlockPolicy.shouldBlockPopup(u, enabled = true, pageUrl = "https://example.com/", isUserGesture = false))
        }
        assertTrue(AdBlockPolicy.isMediaOrAudioUrl("https://x.com/a.m3u8?x=1"))
        assertTrue(AdBlockPolicy.isMediaOrAudioUrl("https://x.com/a.MP4"))
        assertTrue(AdBlockPolicy.isMediaOrAudioUrl("https://x.com/a.ts"))
        assertTrue(AdBlockPolicy.isMediaOrAudioUrl("https://x.com/a.m4s"))
        assertTrue(AdBlockPolicy.isMediaOrAudioUrl("https://x.com/a.mpd"))
        assertTrue(AdBlockPolicy.isMediaOrAudioUrl("https://x.com/a.mp3"))
        assertFalse(AdBlockPolicy.isMediaOrAudioUrl("https://x.com/article"))
    }

    @Test
    fun mainFrameRequest_neverBlocked_byInterceptPolicy() {
        // 본문(메인 문서)은 어떤 도메인이어도 shouldInterceptRequest 에서 차단하지 않는다
        assertFalse(AdBlockPolicy.shouldBlockRequest("https://doubleclick.net/landing", isForMainFrame = true, enabled = true))
        assertFalse(AdBlockPolicy.shouldBlockRequest("https://missav01.com/ko/pop?url=x", isForMainFrame = true, enabled = true))
        // 서브리소스는 차단
        assertTrue(AdBlockPolicy.shouldBlockRequest("https://doubleclick.net/landing", isForMainFrame = false, enabled = true))
    }

    @Test
    fun nonHttpSchemes_areNotHandledByAdPolicy() {
        for (u in listOf("about:blank", "data:text/html,hi", "blob:https://x.com/1", "javascript:void(0)", "intent://x", "")) {
            assertFalse(AdBlockPolicy.shouldBlockRequest(u, isForMainFrame = false, enabled = true))
            assertFalse(AdBlockPolicy.shouldBlockNavigation(u, enabled = true))
            assertFalse(AdBlockPolicy.shouldBlockPopup(u, enabled = true, pageUrl = "https://missav01.com/", isUserGesture = false))
        }
    }

    // ===== 팝업/리다이렉트 정책 =====

    @Test
    fun popup_policy_blocksAutomaticExternalPopups_butAllowsSameSiteAndTrustedAndUserGesture() {
        val page = "https://missav01.com/ko/dldss-597"
        // 사용자 제스처 없는 자동 팝업 → 다른 사이트 도메인은 차단
        assertTrue(AdBlockPolicy.shouldBlockPopup("https://random-adsite.xyz/promo", true, page, isUserGesture = false))
        // 같은 사이트(서브도메인 포함)는 허용
        assertFalse(AdBlockPolicy.shouldBlockPopup("https://missav01.com/ko/other", true, page, isUserGesture = false))
        assertFalse(AdBlockPolicy.shouldBlockPopup("https://www.missav01.com/ko/other", true, page, isUserGesture = false))
        // 신뢰 도메인은 허용
        assertFalse(AdBlockPolicy.shouldBlockPopup("https://accounts.google.com/login", true, page, isUserGesture = false))
        // 사용자가 직접 누른 링크(제스처)는 외부 도메인이라도 허용
        assertFalse(AdBlockPolicy.shouldBlockPopup("https://example.org/article", true, page, isUserGesture = true))
        // 단, 알려진 광고 도메인은 제스처여도 차단
        assertTrue(AdBlockPolicy.shouldBlockPopup("https://popads.net/click", true, page, isUserGesture = true))
        // OFF 면 다 허용
        assertFalse(AdBlockPolicy.shouldBlockPopup("https://popads.net/click", false, page, isUserGesture = false))
        assertFalse(AdBlockPolicy.shouldBlockPopup("https://random-adsite.xyz/promo", false, page, isUserGesture = false))
    }

    @Test
    fun hostAndPathHelpers_handleEdgeCases() {
        assertEquals("missav01.com", AdBlockPolicy.hostOf("https://missav01.com/ko/dldss-597"))
        assertEquals("example.com", AdBlockPolicy.hostOf("https://user:pass@Example.COM:8443/x"))
        assertNull(AdBlockPolicy.hostOf("about:blank"))
        assertNull(AdBlockPolicy.hostOf(null))
        assertEquals("example.co.kr", AdBlockPolicy.registrableDomain("www.example.co.kr"))
        assertEquals("example.com", AdBlockPolicy.registrableDomain("a.b.example.com"))
        assertEquals("localhost", AdBlockPolicy.registrableDomain("localhost"))
        assertEquals("/ko/pop?url=https://x", AdBlockPolicy.pathAndQueryOf("https://missav01.com/ko/pop?url=https://x#frag"))
    }
}
