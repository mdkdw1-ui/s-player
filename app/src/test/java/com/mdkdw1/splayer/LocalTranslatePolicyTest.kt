package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.9: ML Kit 온디바이스 번역 정책 테스트.
 */
class LocalTranslatePolicyTest {

    @Test
    fun timeouts_areShort() {
        assertEquals(1_200L, LocalTranslatePolicy.TRANSLATE_TIMEOUT_MS)
        assertEquals(500L, LocalTranslatePolicy.CHECK_TIMEOUT_MS)
        assertEquals(10_000L, LocalTranslatePolicy.READY_TTL_MS)
    }

    @Test
    fun rejectsAutoAndUnknownSources() {
        assertFalse(LocalTranslatePolicy.isEligibleSource("auto"))
        assertFalse(LocalTranslatePolicy.isEligibleSource(""))
        assertFalse(LocalTranslatePolicy.isEligibleSource("xx"))
        assertFalse(LocalTranslatePolicy.canTranslate("auto", "ko"))
        assertFalse(LocalTranslatePolicy.canTranslate("auto", "en"))
    }

    @Test
    fun acceptsConfirmedLanguages() {
        assertTrue(LocalTranslatePolicy.isEligibleSource("ja"))
        assertTrue(LocalTranslatePolicy.isEligibleSource("zh"))
        assertTrue(LocalTranslatePolicy.isEligibleSource("en"))
        assertTrue(LocalTranslatePolicy.canTranslate("ja", "ko"))
        assertTrue(LocalTranslatePolicy.canTranslate("zh", "ko"))
        assertTrue(LocalTranslatePolicy.canTranslate("en", "ko"))
        assertFalse(LocalTranslatePolicy.canTranslate("ko", "ko"))
    }

    @Test
    fun mlKitTag_mapsSupportedAndRejectsUnsupported() {
        assertEquals("ja", LocalTranslatePolicy.mlKitTag("ja"))
        assertEquals("zh", LocalTranslatePolicy.mlKitTag("zh-CN"))
        assertEquals("en", LocalTranslatePolicy.mlKitTag("en"))
        assertEquals("ko", LocalTranslatePolicy.mlKitTag("ko"))
        assertEquals("", LocalTranslatePolicy.mlKitTag("auto"))
        assertEquals("", LocalTranslatePolicy.mlKitTag("xx"))
    }

    @Test
    fun requiredTags_excludesBundledEnglishModel() {
        assertEquals(setOf("ja"), LocalTranslatePolicy.requiredTags("ja", "en"))
        assertEquals(setOf("ko"), LocalTranslatePolicy.requiredTags("en", "ko"))
        assertEquals(setOf("ja", "ko"), LocalTranslatePolicy.requiredTags("ja", "ko"))
        assertEquals(emptySet<String>(), LocalTranslatePolicy.requiredTags("en", "en"))
    }

    @Test
    fun syncAndBackgroundDownloadDecisions() {
        assertTrue(LocalTranslatePolicy.shouldAttemptSync(eligible = true, ready = true, allowDownload = false))
        assertFalse(LocalTranslatePolicy.shouldAttemptSync(eligible = true, ready = false, allowDownload = false))
        assertTrue(LocalTranslatePolicy.shouldAttemptSync(eligible = true, ready = false, allowDownload = true))
        assertFalse(LocalTranslatePolicy.shouldAttemptSync(eligible = false, ready = true, allowDownload = true))

        assertTrue(LocalTranslatePolicy.shouldRequestBackgroundDownload(true, false, false))
        assertFalse(LocalTranslatePolicy.shouldRequestBackgroundDownload(true, true, false))
        assertFalse("이미 요청했으면 다시 시도하지 않는다", LocalTranslatePolicy.shouldRequestBackgroundDownload(true, false, true))
        assertFalse(LocalTranslatePolicy.shouldRequestBackgroundDownload(false, false, false))
    }

    @Test
    fun statusText_coversAutoReadyDownloadingMissing() {
        assertTrue(LocalTranslatePolicy.statusText("auto", "ko", false, false).contains("자동"))
        val ready = LocalTranslatePolicy.statusText("ja", "ko", ready = true, downloading = false)
        assertTrue(ready.contains("일본어"))
        assertTrue(ready.contains("준비"))
        val downloading = LocalTranslatePolicy.statusText("ja", "ko", ready = false, downloading = true)
        assertTrue(downloading.contains("받는 중"))
        val missing = LocalTranslatePolicy.statusText("ja", "ko", ready = false, downloading = false)
        assertTrue(missing.contains("미설치"))
    }
}
