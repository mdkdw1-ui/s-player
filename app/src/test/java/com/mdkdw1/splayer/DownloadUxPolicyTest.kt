package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.11: SenseVoice 모델 다운로드 상태·오류 안내 정책 테스트(JVM).
 */
class DownloadUxPolicyTest {

    @Test
    fun blankOrNullError_returnsNull() {
        assertNull(DownloadUxPolicy.classifyError(null))
        assertNull(DownloadUxPolicy.classifyError(""))
        assertNull(DownloadUxPolicy.classifyError("   "))
    }

    @Test
    fun noSpaceError_isClassifiedWithRecoverableHint() {
        val g = DownloadUxPolicy.classifyError("저장 공간 부족 (약 163MB 필요, 여유 40MB)", partialBytes = 50L * 1024 * 1024)
        assertNotNull(g)
        assertEquals(ModelDownloadErrorKind.NO_SPACE, g!!.kind)
        assertTrue(g.title.contains("저장 공간"))
        assertTrue(g.retryable)
        assertTrue("부분 파일 안내가 포함돼야 한다", g.hint.contains("이어받기"))
    }

    @Test
    fun shaError_isIntegrity() {
        val g = DownloadUxPolicy.classifyError("SenseVoice 모델: 무결성(SHA-256) 검증 실패 — 손상된 다운로드 파일을 삭제했습니다. 다시 시도하세요")!!
        assertEquals(ModelDownloadErrorKind.INTEGRITY, g.kind)
        assertTrue(g.hint.contains("다시 다운로드"))
    }

    @Test
    fun http4xx_isClientError_andShowsCode() {
        val g = DownloadUxPolicy.classifyError("Silero VAD: HTTP 404")!!
        assertEquals(ModelDownloadErrorKind.HTTP_CLIENT, g.kind)
        assertTrue(g.hint.contains("404"))
        assertTrue(g.retryable)
    }

    @Test
    fun http5xxAnd429_areServerError() {
        assertEquals(ModelDownloadErrorKind.HTTP_SERVER, DownloadUxPolicy.classifyError("SenseVoice 모델: HTTP 503")!!.kind)
        assertEquals(ModelDownloadErrorKind.HTTP_SERVER, DownloadUxPolicy.classifyError("HTTP 429 Too Many Requests")!!.kind)
    }

    @Test
    fun networkErrors_areNetworkKind() {
        for (e in listOf("UnknownHostException: Unable to resolve host", "connect timed out", "네트워크 오류", "socket closed", "Connection reset")) {
            val g = DownloadUxPolicy.classifyError(e)!!
            assertEquals(e, ModelDownloadErrorKind.NETWORK, g.kind)
        }
    }

    @Test
    fun networkError_withPartialFile_mentionsResumeSize() {
        val partial = 32L * 1024 * 1024
        val g = DownloadUxPolicy.classifyError("UnknownHostException", partialBytes = partial)!!
        assertTrue(g.hint.contains("이어받습니다"))
        assertTrue(g.hint.contains("32"))
    }

    @Test
    fun fileErrors_areFileKind() {
        assertEquals(ModelDownloadErrorKind.FILE, DownloadUxPolicy.classifyError("모델 폴더를 만들 수 없습니다")!!.kind)
        assertEquals(ModelDownloadErrorKind.FILE, DownloadUxPolicy.classifyError("Silero VAD 저장 실패")!!.kind)
        assertEquals(ModelDownloadErrorKind.FILE, DownloadUxPolicy.classifyError("압축 해제 실패")!!.kind)
    }

    @Test
    fun unknownError_fallsBackToGenericGuidance() {
        val g = DownloadUxPolicy.classifyError("something odd happened")!!
        assertEquals(ModelDownloadErrorKind.UNKNOWN, g.kind)
        assertTrue(g.retryable)
        assertTrue(g.hint.contains("다시 시도"))
    }

    @Test
    fun formatSpeed_formatsMbAndKb_andBlankForZero() {
        assertEquals("", DownloadUxPolicy.formatSpeed(0L))
        assertEquals("", DownloadUxPolicy.formatSpeed(-5L))
        assertEquals("512KB/s", DownloadUxPolicy.formatSpeed(512L * 1024))
        assertEquals("2.4MB/s", DownloadUxPolicy.formatSpeed((2.4 * 1024 * 1024).toLong()))
    }

    @Test
    fun formatEta_handlesZeroRemaining_andZeroSpeed() {
        assertEquals("거의 다 됐어요", DownloadUxPolicy.formatEta(0L, 1_000_000L))
        assertEquals("", DownloadUxPolicy.formatEta(10_000_000L, 0L))
        assertEquals("남은 시간 약 10초", DownloadUxPolicy.formatEta(10_000_000L, 1_000_000L))
        assertEquals("남은 시간 약 1분 20초", DownloadUxPolicy.formatEta(80_000_000L, 1_000_000L))
        assertTrue(DownloadUxPolicy.formatEta(4_000_000_000L, 1_000_000L).startsWith("남은 시간 약 1시간"))
    }

    @Test
    fun remainingBytes_neverNegative() {
        assertEquals(50L, DownloadUxPolicy.remainingBytes(50L, 100L))
        assertEquals(0L, DownloadUxPolicy.remainingBytes(120L, 100L))
    }

    @Test
    fun progressHeadline_includesPercentAndBytes() {
        val total = SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES
        val half = total / 2
        val s = DownloadUxPolicy.progressHeadline(0.5f, half, total)
        assertTrue(s.startsWith("50%"))
        assertTrue(s.contains("/"))
        // 바이트 정보가 없으면 퍼센트만
        assertEquals("50%", DownloadUxPolicy.progressHeadline(0.5f, 0L, total))
        // 범위를 벗어난 값은 0~100% 로 제한
        assertTrue(DownloadUxPolicy.progressHeadline(2f, 0L, total).startsWith("100%"))
    }

    @Test
    fun transferSummary_addsSpeedAndEtaOnlyWhenSpeedKnown() {
        val total = 100L * 1024 * 1024
        val downloaded = 50L * 1024 * 1024
        val slow = DownloadUxPolicy.transferSummary(0.5f, downloaded, total, 0L)
        assertTrue(slow.startsWith("50%"))
        assertTrue(!slow.contains("MB/s"))
        val fast = DownloadUxPolicy.transferSummary(0.5f, downloaded, total, 10L * 1024 * 1024)
        assertTrue(fast.contains("10.0MB/s"))
        assertTrue(fast.contains("남은 시간 약"))
    }

    @Test
    fun retryButtonLabel_dependsOnPartialBytes() {
        assertEquals("⬇ 오프라인 STT 모델 다운로드", DownloadUxPolicy.retryButtonLabel(0L))
        assertEquals("↻ 이어받기 재시도", DownloadUxPolicy.retryButtonLabel(1024L))
    }

    @Test
    fun attemptLabel_blankForFirstAttempt() {
        assertEquals("", DownloadUxPolicy.attemptLabel(0))
        assertEquals("", DownloadUxPolicy.attemptLabel(-1))
        val label = DownloadUxPolicy.attemptLabel(2)
        assertTrue(label.contains("2회째"))
        assertTrue(label.contains((SenseVoiceDownloadPolicy.MAX_ATTEMPTS - 1).toString()))
    }
}
