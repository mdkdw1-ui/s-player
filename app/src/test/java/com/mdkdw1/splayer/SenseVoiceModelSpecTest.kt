package com.mdkdw1.splayer

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

/**
 * v0.9.5: SenseVoice 모델 사양/다운로드 재개/검증/아카이브 추출/텍스트 정리 순수 로직 테스트.
 */
class SenseVoiceModelSpecTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val top = SenseVoiceModelSpec.ARCHIVE_TOP_DIR

    // ===== 릴리스 자산 상수 (공식 GitHub Release 와 일치, 2026-12-20 확인) =====

    @Test
    fun releaseSpec_constantsMatchVerifiedOfficialAssets() {
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
            SenseVoiceModelSpec.ARCHIVE_URL
        )
        assertEquals(
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
            SenseVoiceModelSpec.SILERO_VAD_URL
        )
        assertEquals(163_002_883L, SenseVoiceModelSpec.ARCHIVE_BYTES)
        assertEquals(643_854L, SenseVoiceModelSpec.VAD_BYTES)
        assertEquals(239_233_841L, SenseVoiceModelSpec.MODEL_BYTES)
        assertEquals(315_894L, SenseVoiceModelSpec.TOKENS_BYTES)
        assertEquals(SenseVoiceModelSpec.ARCHIVE_BYTES + SenseVoiceModelSpec.VAD_BYTES, SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES)
        assertEquals(64, SenseVoiceModelSpec.ARCHIVE_SHA256.length)
        assertEquals(64, SenseVoiceModelSpec.VAD_SHA256.length)
        assertEquals(64, SenseVoiceModelSpec.MODEL_SHA256.length)
        assertEquals(64, SenseVoiceModelSpec.TOKENS_SHA256.length)
        // 모델은 APK assets 에 번들하지 않는다 — 큰 모델 크기(수백 MB)가 사양에 명시돼 있다.
        assertTrue(SenseVoiceModelSpec.MODEL_BYTES > 200L * 1024L * 1024L)
    }

    // ===== 아카이브 엔트리 분류 (zip-slip 방지 + 불필요 파일 스킵) =====

    @Test
    fun classifyArchiveEntry_extractsOnlyModelAndTokens() {
        val m = SenseVoiceModelSpec.classifyArchiveEntry("$top/model.int8.onnx")
        assertEquals(SenseVoiceModelSpec.EntryAction.EXTRACT_MODEL, m.action)
        assertEquals("model.int8.onnx", m.targetFileName)

        val t = SenseVoiceModelSpec.classifyArchiveEntry("$top/tokens.txt")
        assertEquals(SenseVoiceModelSpec.EntryAction.EXTRACT_TOKENS, t.action)
        assertEquals("tokens.txt", t.targetFileName)

        // "./" 접두와 역슬래시도 정규화
        assertEquals(
            SenseVoiceModelSpec.EntryAction.EXTRACT_MODEL,
            SenseVoiceModelSpec.classifyArchiveEntry("./$top/model.int8.onnx").action
        )
        assertEquals(
            SenseVoiceModelSpec.EntryAction.EXTRACT_TOKENS,
            SenseVoiceModelSpec.classifyArchiveEntry("$top\\tokens.txt").action
        )
    }

    @Test
    fun classifyArchiveEntry_skipsTestWavsReadmeLicenseAndTopDir() {
        assertEquals(SenseVoiceModelSpec.EntryAction.SKIP, SenseVoiceModelSpec.classifyArchiveEntry(top).action)
        assertEquals(SenseVoiceModelSpec.EntryAction.SKIP, SenseVoiceModelSpec.classifyArchiveEntry("$top/test_wavs/ko.wav").action)
        assertEquals(SenseVoiceModelSpec.EntryAction.SKIP, SenseVoiceModelSpec.classifyArchiveEntry("$top/README.md").action)
        assertEquals(SenseVoiceModelSpec.EntryAction.SKIP, SenseVoiceModelSpec.classifyArchiveEntry("$top/LICENSE").action)
        assertEquals(SenseVoiceModelSpec.EntryAction.SKIP, SenseVoiceModelSpec.classifyArchiveEntry("./").action)
    }

    @Test
    fun classifyArchiveEntry_rejectsPathTraversalAbsoluteAndOutsideTopDir() {
        val rejected = listOf(
            "$top/../evil.txt",
            "../evil.txt",
            "/etc/passwd",
            "other-dir/model.int8.onnx",
            "model.int8.onnx",
            "$top/test_wavs/../../x",
            "",
            "$top/model.int8.onnx\u0000.txt"
        )
        for (name in rejected) {
            assertEquals("name=$name", SenseVoiceModelSpec.EntryAction.REJECT, SenseVoiceModelSpec.classifyArchiveEntry(name).action)
        }
    }

    // ===== 설치/검증 상태 =====

    @Test
    fun installedChecks_requireModelTokensAndVad() {
        assertTrue(
            SenseVoiceModelSpec.isInstalled(
                SenseVoiceModelSpec.MODEL_BYTES,
                SenseVoiceModelSpec.TOKENS_BYTES,
                SenseVoiceModelSpec.VAD_BYTES
            )
        )
        assertFalse(SenseVoiceModelSpec.isInstalled(0L, SenseVoiceModelSpec.TOKENS_BYTES, SenseVoiceModelSpec.VAD_BYTES))
        assertFalse(SenseVoiceModelSpec.isInstalled(SenseVoiceModelSpec.MODEL_BYTES, 10L, SenseVoiceModelSpec.VAD_BYTES))
        assertFalse(SenseVoiceModelSpec.isInstalled(SenseVoiceModelSpec.MODEL_BYTES, SenseVoiceModelSpec.TOKENS_BYTES, 0L))
        // 부분 다운로드 파일을 설치로 오인하지 않는다
        assertFalse(SenseVoiceModelSpec.isModelFileValid(10L * 1024 * 1024))
    }

    @Test
    fun quickIssues_reportsMissingAndCorruptFiles() {
        val issues = SenseVoiceModelSpec.quickIssues(0L, 10L, SenseVoiceModelSpec.VAD_BYTES)
        assertEquals(2, issues.size)
        assertTrue(issues[0].contains("model.int8.onnx"))
        assertTrue(issues[1].contains("tokens.txt"))
        assertTrue(SenseVoiceModelSpec.quickIssues(SenseVoiceModelSpec.MODEL_BYTES, SenseVoiceModelSpec.TOKENS_BYTES, SenseVoiceModelSpec.VAD_BYTES).isEmpty())
        assertEquals(1, SenseVoiceModelSpec.quickIssues(SenseVoiceModelSpec.MODEL_BYTES, SenseVoiceModelSpec.TOKENS_BYTES, 0L).size)
    }

    @Test
    fun exactSizeChecks_matchOfficialSizes() {
        assertTrue(SenseVoiceModelSpec.isExactSize(SenseVoiceModelSpec.FILE_MODEL, SenseVoiceModelSpec.MODEL_BYTES))
        assertFalse(SenseVoiceModelSpec.isExactSize(SenseVoiceModelSpec.FILE_MODEL, SenseVoiceModelSpec.MODEL_BYTES - 1))
        assertTrue(SenseVoiceModelSpec.isExactSize(SenseVoiceModelSpec.FILE_TOKENS, SenseVoiceModelSpec.TOKENS_BYTES))
        assertTrue(SenseVoiceModelSpec.isExactSize(SenseVoiceModelSpec.FILE_VAD, SenseVoiceModelSpec.VAD_BYTES))
        assertEquals(SenseVoiceModelSpec.MODEL_SHA256, SenseVoiceModelSpec.expectedSha256(SenseVoiceModelSpec.FILE_MODEL))
        assertEquals(0L, SenseVoiceModelSpec.expectedBytes("unknown.bin"))
        assertEquals("", SenseVoiceModelSpec.expectedSha256("unknown.bin"))
    }

    // ===== 다운로드 재개(HTTP Range) 정책 =====

    @Test
    fun planResume_usesExistingPartialOnlyWithinValidRange() {
        assertEquals(SenseVoiceModelSpec.ResumePlan(0L, false), SenseVoiceModelSpec.planResume(0L, 1000L))
        assertEquals(SenseVoiceModelSpec.ResumePlan(400L, true), SenseVoiceModelSpec.planResume(400L, 1000L))
        assertEquals(SenseVoiceModelSpec.ResumePlan(999L, true), SenseVoiceModelSpec.planResume(999L, 1000L))
        // 이미 끝까지 받았거나 초과한 파일은 0 부터 다시
        assertEquals(SenseVoiceModelSpec.ResumePlan(0L, false), SenseVoiceModelSpec.planResume(1000L, 1000L))
        assertEquals(SenseVoiceModelSpec.ResumePlan(0L, false), SenseVoiceModelSpec.planResume(2000L, 1000L))
        assertEquals(SenseVoiceModelSpec.ResumePlan(0L, false), SenseVoiceModelSpec.planResume(500L, 0L))
    }

    @Test
    fun contentRange_andPartialResponseValidation() {
        assertEquals(400L, SenseVoiceModelSpec.parseContentRangeStart("bytes 400-999/1000"))
        assertEquals(0L, SenseVoiceModelSpec.parseContentRangeStart("bytes 0-99/100"))
        assertNull(SenseVoiceModelSpec.parseContentRangeStart(null))
        assertNull(SenseVoiceModelSpec.parseContentRangeStart("bytes */1000"))
        assertNull(SenseVoiceModelSpec.parseContentRangeStart("items 0-9/10"))

        assertTrue(SenseVoiceModelSpec.acceptsPartialResponse(400L, 206, 400L))
        assertFalse(SenseVoiceModelSpec.acceptsPartialResponse(400L, 206, 0L))       // 다른 시작 위치 → 이어쓰면 안 됨
        assertFalse(SenseVoiceModelSpec.acceptsPartialResponse(400L, 200, null))     // 서버가 Range 무시 → 처음부터
        assertFalse(SenseVoiceModelSpec.acceptsPartialResponse(0L, 206, 0L))         // 요청 자체가 Range 가 아님
    }

    @Test
    fun combinedProgress_reflectsVadAndArchiveBytes() {
        assertEquals(0f, SenseVoiceModelSpec.combinedProgress(0L, 0L), 0.0001f)
        assertEquals(1f, SenseVoiceModelSpec.combinedProgress(SenseVoiceModelSpec.VAD_BYTES, SenseVoiceModelSpec.ARCHIVE_BYTES), 0.0001f)
        val halfArchive = SenseVoiceModelSpec.combinedProgress(SenseVoiceModelSpec.VAD_BYTES, SenseVoiceModelSpec.ARCHIVE_BYTES / 2)
        assertTrue(halfArchive in 0.49f..0.51f)
        // 범위를 벗어난 값은 클램프
        assertEquals(1f, SenseVoiceModelSpec.combinedProgress(Long.MAX_VALUE, Long.MAX_VALUE), 0.0001f)
        assertEquals(0f, SenseVoiceModelSpec.combinedProgress(-10L, -10L), 0.0001f)
    }

    @Test
    fun formatMb_formatsHumanReadableSizes() {
        assertEquals("156MB", SenseVoiceModelSpec.formatMb(SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES))
        assertEquals("0.61MB", SenseVoiceModelSpec.formatMb(SenseVoiceModelSpec.VAD_BYTES))
        assertEquals("228MB", SenseVoiceModelSpec.formatMb(SenseVoiceModelSpec.MODEL_BYTES))
    }

    // ===== SHA-256 =====

    @Test
    fun sha256_matchesKnownVectors_andStreamsFilesWithProgressCancel() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.ofBytes("abc".toByteArray())
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256.ofBytes(ByteArray(0))
        )
        val f = tmp.newFile("data.bin")
        f.writeBytes("hello world".toByteArray())
        assertEquals(
            "b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9",
            Sha256.ofFile(f)
        )
        var lastRead = 0L
        val sha = Sha256.ofFileWithProgress(f, onProgress = { read, _ -> lastRead = read }, shouldCancel = { false })
        assertEquals(Sha256.ofFile(f), sha)
        assertEquals(f.length(), lastRead)
        // 취소하면 null
        assertNull(Sha256.ofFileWithProgress(f, shouldCancel = { true }))
    }

    // ===== tar.bz2 아카이브 스트리밍 압축 해제 =====

    private fun buildTarBz2(file: File, entries: List<Pair<String, ByteArray?>>) {
        FileOutputStream(file).use { fos ->
            BZip2CompressorOutputStream(fos).use { bz ->
                TarArchiveOutputStream(bz).use { tar ->
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    for ((name, data) in entries) {
                        if (data == null) {
                            val e = TarArchiveEntry(name)
                            tar.putArchiveEntry(e)
                            tar.closeArchiveEntry()
                        } else {
                            val e = TarArchiveEntry(name)
                            e.size = data.size.toLong()
                            tar.putArchiveEntry(e)
                            tar.write(data)
                            tar.closeArchiveEntry()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun archiveExtract_missingTokensFailsAndCleansUp() {
        val archive = tmp.newFile("sensevoice.tar.bz2")
        val modelData = ByteArray(4096) { (it % 251).toByte() }
        val tokensData = "token1 0\ntoken2 1\n".toByteArray()
        buildTarBz2(
            archive,
            listOf(
                "$top" to null,
                "$top/README.md" to "readme".toByteArray(),
                "$top/test_wavs" to null,
                "$top/test_wavs/ko.wav" to ByteArray(100),
                "$top/${SenseVoiceModelSpec.FILE_MODEL}" to modelData
            )
        )
        val out = tmp.newFolder("out1")
        val res = SenseVoiceArchive.extract(
            archive, out,
            expectedModelBytes = modelData.size.toLong(),
            expectedTokensBytes = tokensData.size.toLong()
        )
        // tokens.txt 가 없으면 실패해야 한다
        assertFalse(res.success)
        assertTrue(res.error!!.contains("tokens.txt"))
        assertFalse(File(out, SenseVoiceModelSpec.FILE_MODEL).exists())
        assertFalse(File(out, SenseVoiceModelSpec.FILE_MODEL + ".tmp").exists())
        assertFalse(File(out, SenseVoiceModelSpec.FILE_TOKENS + ".tmp").exists())
    }

    @Test
    fun archiveExtract_successCreatesFinalFilesAndCleansTmp() {
        val archive = tmp.newFile("ok.tar.bz2")
        val modelData = ByteArray(8192) { (it * 7 % 256).toByte() }
        val tokensData = "t0 0\nt1 1\n".toByteArray()
        buildTarBz2(
            archive,
            listOf(
                "$top" to null,
                "$top/README.md" to "readme".toByteArray(),
                "$top/LICENSE" to "mit".toByteArray(),
                "$top/test_wavs/ko.wav" to ByteArray(200),
                "$top/${SenseVoiceModelSpec.FILE_TOKENS}" to tokensData,
                "$top/${SenseVoiceModelSpec.FILE_MODEL}" to modelData
            )
        )
        val out = tmp.newFolder("out2")
        val visited = mutableListOf<String>()
        val res = SenseVoiceArchive.extract(
            archive,
            out,
            onEntry = { visited.add(it) },
            expectedModelBytes = modelData.size.toLong(),
            expectedTokensBytes = tokensData.size.toLong()
        )
        assertTrue(res.error, res.success)
        assertEquals(modelData.size.toLong(), res.modelBytes)
        assertEquals(tokensData.size.toLong(), res.tokensBytes)
        assertTrue(res.skippedEntries >= 3)
        assertEquals(listOf(SenseVoiceModelSpec.FILE_TOKENS, SenseVoiceModelSpec.FILE_MODEL), visited)
        assertTrue(File(out, SenseVoiceModelSpec.FILE_MODEL).readBytes().contentEquals(modelData))
        assertTrue(File(out, SenseVoiceModelSpec.FILE_TOKENS).readBytes().contentEquals(tokensData))
        assertFalse(File(out, SenseVoiceModelSpec.FILE_MODEL + ".tmp").exists())
        assertFalse(File(out, SenseVoiceModelSpec.FILE_TOKENS + ".tmp").exists())
        assertFalse(File(out, "test_wavs").exists())
    }

    @Test
    fun archiveExtract_sizeMismatchFailsAndCleansUp() {
        val archive = tmp.newFile("bad-size.tar.bz2")
        val modelData = ByteArray(1024) { 1 }
        val tokensData = "abc".toByteArray()
        buildTarBz2(
            archive,
            listOf(
                "$top/${SenseVoiceModelSpec.FILE_MODEL}" to modelData,
                "$top/${SenseVoiceModelSpec.FILE_TOKENS}" to tokensData
            )
        )
        val out = tmp.newFolder("out3")
        val res = SenseVoiceArchive.extract(
            archive, out,
            expectedModelBytes = modelData.size + 1L,
            expectedTokensBytes = tokensData.size.toLong()
        )
        assertFalse(res.success)
        assertTrue(res.error!!.contains("크기 불일치"))
        assertFalse(File(out, SenseVoiceModelSpec.FILE_MODEL).exists())
        assertFalse(File(out, SenseVoiceModelSpec.FILE_MODEL + ".tmp").exists())
        assertFalse(File(out, SenseVoiceModelSpec.FILE_TOKENS + ".tmp").exists())
    }

    @Test
    fun archiveExtract_rejectsPathTraversalEntryWithoutWritingOutside() {
        val archive = tmp.newFile("evil.tar.bz2")
        buildTarBz2(
            archive,
            listOf(
                "$top/../../evil.txt" to "evil".toByteArray(),
                "$top/${SenseVoiceModelSpec.FILE_MODEL}" to ByteArray(10),
                "$top/${SenseVoiceModelSpec.FILE_TOKENS}" to ByteArray(5)
            )
        )
        val out = tmp.newFolder("out4")
        val res = SenseVoiceArchive.extract(archive, out, expectedModelBytes = 10L, expectedTokensBytes = 5L)
        assertFalse(res.success)
        assertTrue(res.error!!.contains("허용되지 않은"))
        assertFalse(File(tmp.root, "evil.txt").exists())
        assertFalse(File(out, SenseVoiceModelSpec.FILE_MODEL).exists())
    }

    @Test
    fun archiveExtract_cancellationStopsCleanly() {
        val archive = tmp.newFile("cancel.tar.bz2")
        buildTarBz2(
            archive,
            listOf(
                "$top/${SenseVoiceModelSpec.FILE_MODEL}" to ByteArray(2048),
                "$top/${SenseVoiceModelSpec.FILE_TOKENS}" to ByteArray(16)
            )
        )
        val out = tmp.newFolder("out5")
        var calls = 0
        val res = SenseVoiceArchive.extract(
            archive, out,
            shouldCancel = { ++calls >= 2 },
            expectedModelBytes = 2048L,
            expectedTokensBytes = 16L
        )
        assertFalse(res.success)
        assertTrue(res.cancelled)
        assertFalse(File(out, SenseVoiceModelSpec.FILE_MODEL).exists())
        assertFalse(File(out, SenseVoiceModelSpec.FILE_MODEL + ".tmp").exists())
    }

    // ===== SenseVoice 결과 텍스트/언어 정리 =====

    @Test
    fun textUtils_sanitizeStripsSpecialTagsAndExtraSpaces() {
        assertEquals("안녕하세요 반갑습니다", SenseVoiceTextUtils.sanitize("<|ko|><|NEUTRAL|>  안녕하세요   반갑습니다 <|Speech|>"))
        assertEquals("", SenseVoiceTextUtils.sanitize(null))
        assertEquals("", SenseVoiceTextUtils.sanitize("   "))
        assertEquals("Hello world", SenseVoiceTextUtils.sanitize("<|en|><|HAPPY|><|Speech|><|woitn|>Hello world"))
    }

    @Test
    fun textUtils_languageCodeNormalizesSupportedLanguages() {
        assertEquals("ko", SenseVoiceTextUtils.languageCode("ko"))
        assertEquals("ko", SenseVoiceTextUtils.languageCode("ko-KR"))
        assertEquals("en", SenseVoiceTextUtils.languageCode("ENGLISH"))
        assertEquals("ja", SenseVoiceTextUtils.languageCode("ja"))
        assertEquals("zh", SenseVoiceTextUtils.languageCode("zh"))
        assertEquals("yue", SenseVoiceTextUtils.languageCode("yue"))
        assertNull(SenseVoiceTextUtils.languageCode(""))
        assertNull(SenseVoiceTextUtils.languageCode(null))
        assertNull(SenseVoiceTextUtils.languageCode("nospeech"))
    }

    @Test
    fun textUtils_hallucinationFilterMatchesSilenceAndBoilerplate() {
        assertTrue(SenseVoiceTextUtils.isHallucination("Thank you for watching"))
        assertTrue(SenseVoiceTextUtils.isHallucination("구독과 좋아요 부탁드립니다"))
        assertTrue(SenseVoiceTextUtils.isHallucination("..."))
        assertTrue(SenseVoiceTextUtils.isHallucination("♪"))
        assertTrue(SenseVoiceTextUtils.isHallucination("a"))
        assertFalse(SenseVoiceTextUtils.isHallucination("안녕하세요 반갑습니다"))
        assertFalse(SenseVoiceTextUtils.isHallucination("Hello world"))
    }
}
