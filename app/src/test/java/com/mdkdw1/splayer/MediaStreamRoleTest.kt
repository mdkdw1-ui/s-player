package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.0: CNN 등 DASH/CMAF 분리 스트림(비디오 전용 v5.mp4 + 오디오 전용 a1.mp4)의
 * 역할 판별·정규화·페어링(StreamSelection) 순수 로직 단위 테스트.
 */
class MediaStreamRoleTest {

    private val cnnVideo = "https://cf.apac-free.prd.media.cnn.com/global/b1936d96-1234-4abc-9def-000000000001/v/1_a4050c/v5.mp4?CMCD=vid%3D1"
    private val cnnAudio = "https://cf.apac-free.prd.media.cnn.com/global/b1936d96-1234-4abc-9def-000000000001/a/1_17c4c7/a1.mp4?CMCD=aud%3D1"

    // ===== 매니페스트 최우선 =====

    @Test
    fun m3u8AndMpd_areManifest_withHighestPriority() {
        val hls = MediaUrlUtils.classifyStream("https://cdn.example.com/live/master.m3u8?token=abc#t=1")
        assertTrue(hls.isManifest)
        assertTrue(hls.isMedia)
        assertEquals(MediaUrlUtils.MediaStreamRole.MANIFEST, hls.role)
        assertEquals(MediaUrlUtils.PRIORITY_MANIFEST, hls.priority)
        assertFalse(hls.isLoop)
        assertTrue(hls.priority > MediaUrlUtils.PRIORITY_VIDEO)
        assertTrue(hls.priority > MediaUrlUtils.PRIORITY_AUDIO)

        val dash = MediaUrlUtils.classifyStream("https://cdn.example.com/vod/manifest.mpd?CMCD=x")
        assertTrue(dash.isManifest)
        assertEquals(MediaUrlUtils.MediaStreamRole.MANIFEST, dash.role)
        assertEquals("https://cdn.example.com/vod/manifest.mpd", dash.normalizedUrl)

        assertTrue(MediaUrlUtils.isMediaStreamUrl("https://cdn.example.com/vod/manifest.mpd"))
        assertTrue(MediaUrlUtils.isManifestUrl("https://cdn.example.com/vod/manifest.mpd"))
        assertTrue(MediaUrlUtils.isManifestUrl("https://cdn.example.com/live/master.m3u8"))
        assertFalse(MediaUrlUtils.isManifestUrl("https://cdn.example.com/v5.mp4"))
        assertEquals("application/dash+xml", MediaUrlUtils.guessMime("https://cdn.example.com/manifest.mpd"))
    }

    @Test
    fun manifest_overridesDetectedVideoAndAudio_andIsNotReplaced() {
        var sel = MediaUrlUtils.StreamSelection()
        sel = MediaUrlUtils.selectionAfterDetection(sel, cnnVideo)
        sel = MediaUrlUtils.selectionAfterDetection(sel, cnnAudio)
        assertEquals(cnnVideo, sel.videoUrl)
        assertEquals(cnnAudio, sel.audioUrl)
        assertEquals(cnnAudio, sel.pairedAudioUrl)

        val manifest = "https://cdn.example.com/live/master.m3u8?token=1"
        sel = MediaUrlUtils.selectionAfterDetection(sel, manifest)
        assertEquals(manifest, sel.videoUrl)
        assertNull(sel.audioUrl)
        assertNull(sel.pairedAudioUrl)

        // 매니페스트가 선택된 뒤의 비디오/오디오 스트림은 무시한다.
        sel = MediaUrlUtils.selectionAfterDetection(sel, cnnVideo)
        sel = MediaUrlUtils.selectionAfterDetection(sel, cnnAudio)
        assertEquals(manifest, sel.videoUrl)
        assertNull(sel.audioUrl)
    }

    // ===== CNN 분리 스트림 판별 =====

    @Test
    fun cnnAudioOnlyStream_isAudioRole_withQueryNormalized() {
        val info = MediaUrlUtils.classifyStream(cnnAudio)
        assertEquals(MediaUrlUtils.MediaStreamRole.AUDIO, info.role)
        assertTrue(info.isAudioOnly)
        assertFalse(info.isVideo)
        assertFalse(info.isManifest)
        assertEquals(MediaUrlUtils.PRIORITY_AUDIO, info.priority)
        // 재생용 원본 URL 은 쿼리(CMCD)를 유지한다.
        assertEquals(cnnAudio, info.url)
        // 비교/판별용 정규화 URL 은 쿼리/프래그먼트를 제거한다.
        assertEquals(
            "https://cf.apac-free.prd.media.cnn.com/global/b1936d96-1234-4abc-9def-000000000001/a/1_17c4c7/a1.mp4",
            info.normalizedUrl
        )
        assertNotNull(info.groupKey)
    }

    @Test
    fun cnnVideoOnlyStream_isVideoRole_withQueryNormalized() {
        val info = MediaUrlUtils.classifyStream(cnnVideo)
        assertEquals(MediaUrlUtils.MediaStreamRole.VIDEO, info.role)
        assertTrue(info.isVideo)
        assertFalse(info.isAudioOnly)
        assertEquals(MediaUrlUtils.PRIORITY_VIDEO, info.priority)
        assertEquals(cnnVideo, info.url)
        assertEquals(
            "https://cf.apac-free.prd.media.cnn.com/global/b1936d96-1234-4abc-9def-000000000001/v/1_a4050c/v5.mp4",
            info.normalizedUrl
        )
    }

    @Test
    fun cnnVideoAndAudio_shareSameMediaGroupKey() {
        val v = MediaUrlUtils.classifyStream(cnnVideo)
        val a = MediaUrlUtils.classifyStream(cnnAudio)
        assertEquals(
            "https://cf.apac-free.prd.media.cnn.com/global/b1936d96-1234-4abc-9def-000000000001",
            v.groupKey
        )
        assertEquals(v.groupKey, a.groupKey)
        assertTrue(MediaUrlUtils.isCompatibleGroup(v, a))
    }

    @Test
    fun cnnVideoAndAudio_pairInEitherDetectionOrder() {
        // 오디오 먼저 → 비디오
        var sel = MediaUrlUtils.StreamSelection()
        sel = MediaUrlUtils.selectionAfterDetection(sel, cnnAudio)
        assertNull(sel.videoUrl)
        assertEquals(cnnAudio, sel.audioUrl)
        assertNull(sel.pairedAudioUrl) // 아직 비디오 없음
        sel = MediaUrlUtils.selectionAfterDetection(sel, cnnVideo)
        assertEquals(cnnVideo, sel.videoUrl)
        assertEquals(cnnAudio, sel.audioUrl)
        assertEquals(cnnAudio, sel.pairedAudioUrl)

        // 비디오 먼저 → 오디오
        var sel2 = MediaUrlUtils.StreamSelection()
        sel2 = MediaUrlUtils.selectionAfterDetection(sel2, cnnVideo)
        assertEquals(cnnVideo, sel2.videoUrl)
        assertNull(sel2.audioUrl)
        sel2 = MediaUrlUtils.selectionAfterDetection(sel2, cnnAudio)
        assertEquals(cnnVideo, sel2.videoUrl)
        assertEquals(cnnAudio, sel2.audioUrl)
        assertEquals(cnnAudio, sel2.pairedAudioUrl)

        // 직접 pairAudioUrl 로도 같은 결과
        assertEquals(cnnAudio, MediaUrlUtils.pairAudioUrl(cnnVideo, cnnAudio))
    }

    @Test
    fun pairAudioUrl_rejectsManifestSameStreamAndOtherGroups() {
        // 매니페스트에는 이미 오디오가 포함돼 있어 합치지 않는다.
        assertNull(
            MediaUrlUtils.pairAudioUrl(
                "https://cdn.example.com/master.m3u8",
                cnnAudio
            )
        )
        // 쿼리만 다른 같은 스트림은 두 번 합치지 않는다.
        assertNull(
            MediaUrlUtils.pairAudioUrl(
                "https://cdn.example.com/video.mp4?CMCD=a",
                "https://cdn.example.com/video.mp4?CMCD=b"
            )
        )
        // 서로 다른 CNN 미디어 그룹(다른 UUID)은 합치지 않는다.
        val otherGroupAudio = cnnAudio.replace("b1936d96-1234", "ffffffff-9999")
        assertNull(MediaUrlUtils.pairAudioUrl(cnnVideo, otherGroupAudio))
        // 오디오 역할이 아니면 합치지 않는다.
        assertNull(MediaUrlUtils.pairAudioUrl(cnnVideo, "https://cdn.example.com/other_video.mp4"))
        // 비어 있는 값
        assertNull(MediaUrlUtils.pairAudioUrl(cnnVideo, null))
        assertNull(MediaUrlUtils.pairAudioUrl("", cnnAudio))
    }

    @Test
    fun ungroupedGenericAudio_pairsWithCnnVideo() {
        // 그룹 키가 없는 일반 오디오(.m4a 등)는 호환으로 보고 합친다.
        val genericAudio = "https://audio.example.com/track/voice.m4a?token=1"
        val a = MediaUrlUtils.classifyStream(genericAudio)
        assertEquals(MediaUrlUtils.MediaStreamRole.AUDIO, a.role)
        assertNull(a.groupKey)
        assertEquals(genericAudio, MediaUrlUtils.pairAudioUrl(cnnVideo, genericAudio))
    }

    // ===== 오디오/비디오 분류 세부 =====

    @Test
    fun audioExtensionsAndAudioKeywords_areAudioRole() {
        val audioUrls = listOf(
            "https://cdn.example.com/sound.m4a",
            "https://cdn.example.com/sound.aac",
            "https://cdn.example.com/sound.mp3",
            "https://cdn.example.com/sound.ogg",
            "https://cdn.example.com/sound.opus",
            "https://cdn.example.com/media/audio/track.mp4",
            "https://cdn.example.com/media/a1.mp4",
            "https://cdn.example.com/stream/a/1_abc/a1.mp4",
            "https://cdn.example.com/vod/audio-ko.mp4"
        )
        for (u in audioUrls) {
            val info = MediaUrlUtils.classifyStream(u)
            assertEquals("AUDIO 기대: $u", MediaUrlUtils.MediaStreamRole.AUDIO, info.role)
            assertTrue(MediaUrlUtils.isMediaStreamUrl(u))
        }
    }

    @Test
    fun videoUrlsAndGeneralMp4_areVideoRole() {
        val videoUrls = listOf(
            "https://cdn.example.com/video.mp4",
            "https://cdn.example.com/media/v/1_abc/v7.mp4",
            "https://cdn.example.com/media/v5.mp4",
            "https://cdn.example.com/path/video_clip.mp4?CMCD=1",
            "https://cdn.example.com/film.mov",
            "https://cdn.example.com/clip.webm"
        )
        for (u in videoUrls) {
            val info = MediaUrlUtils.classifyStream(u)
            assertEquals("VIDEO 기대: $u", MediaUrlUtils.MediaStreamRole.VIDEO, info.role)
            assertFalse("$u 는 루프가 아님", info.isLoop)
            assertEquals(MediaUrlUtils.PRIORITY_VIDEO, info.priority)
        }
    }

    @Test
    fun nonMediaUrls_areUnknown_andDoNotChangeSelection() {
        val nonMedia = listOf(
            "https://edition.cnn.com/2026/12/19/world/video/index.html",
            "https://example.com/app.js",
            "https://example.com/segment.ts",
            "https://example.com/",
            "file:///sdcard/video.mp4",
            "",
            "mp4"
        )
        for (u in nonMedia) {
            val info = MediaUrlUtils.classifyStream(u)
            assertEquals("UNKNOWN 기대: $u", MediaUrlUtils.MediaStreamRole.UNKNOWN, info.role)
            assertFalse(info.isMedia)
        }
        val sel = MediaUrlUtils.StreamSelection(cnnVideo, cnnAudio)
        for (u in nonMedia) {
            assertEquals(sel, MediaUrlUtils.selectionAfterDetection(sel, u))
        }
    }

    // ===== 쿼리 정규화 / 중복 제거 =====

    @Test
    fun normalizeUrl_stripsQueryAndFragment_butKeepsPlaybackUrlOriginal() {
        assertEquals("https://cdn.example.com/a1.mp4", MediaUrlUtils.normalizeUrl("https://cdn.example.com/a1.mp4?CMCD=abc#frag"))
        assertEquals("https://cdn.example.com/a1.mp4", MediaUrlUtils.normalizeUrl("  https://cdn.example.com/a1.mp4?token=1#t=2 "))
        assertEquals("https://cdn.example.com/a1.mp4?CMCD=abc", MediaUrlUtils.playbackUrl("  https://cdn.example.com/a1.mp4?CMCD=abc "))
        assertEquals(
            MediaUrlUtils.normalizeUrl(cnnVideo),
            MediaUrlUtils.normalizeUrl(cnnVideo.replace("?CMCD=vid%3D1", "?CMCD=vid%3D2&other=1"))
        )
    }

    @Test
    fun sameStreamWithDifferentQuery_keepsOriginalUrl() {
        var sel = MediaUrlUtils.selectionAfterDetection(MediaUrlUtils.StreamSelection(), cnnVideo)
        val sameVideoNewQuery = cnnVideo.replace("?CMCD=vid%3D1", "?CMCD=vid%3D999")
        sel = MediaUrlUtils.selectionAfterDetection(sel, sameVideoNewQuery)
        assertEquals(cnnVideo, sel.videoUrl)

        sel = MediaUrlUtils.selectionAfterDetection(sel, cnnAudio)
        val sameAudioNewQuery = cnnAudio.replace("?CMCD=aud%3D1", "?CMCD=aud%3D999")
        sel = MediaUrlUtils.selectionAfterDetection(sel, sameAudioNewQuery)
        assertEquals(cnnAudio, sel.audioUrl)
        assertEquals(cnnAudio, sel.pairedAudioUrl)
    }

    // ===== loops/ 배경 루프 후순위 =====

    @Test
    fun loopVideos_areVideoRole_withLowerPriority() {
        val loops = listOf(
            "https://cdn.example.com/loops/background.mp4",
            "https://cdn.example.com/assets/loop/hero.webm",
            "https://cdn.example.com/media/background_loop.mp4",
            "https://cdn.example.com/loop_bg.mp4"
        )
        for (u in loops) {
            val info = MediaUrlUtils.classifyStream(u)
            assertEquals(MediaUrlUtils.MediaStreamRole.VIDEO, info.role)
            assertTrue("루프 기대: $u", info.isLoop)
            assertEquals(MediaUrlUtils.PRIORITY_LOOP, info.priority)
            assertTrue(info.priority < MediaUrlUtils.PRIORITY_VIDEO)
        }
        assertTrue(MediaUrlUtils.isLoopUrl("https://cdn.example.com/loops/background.mp4"))
        assertFalse(MediaUrlUtils.isLoopUrl(cnnVideo))
    }

    @Test
    fun loopVideo_doesNotReplaceMainVideo_butMainVideoReplacesLoop() {
        // 본편이 이미 있으면 루프는 무시
        var sel = MediaUrlUtils.selectionAfterDetection(MediaUrlUtils.StreamSelection(), cnnVideo)
        val loop = "https://cdn.example.com/loops/bg.mp4"
        sel = MediaUrlUtils.selectionAfterDetection(sel, loop)
        assertEquals(cnnVideo, sel.videoUrl)

        // 루프만 먼저 있으면 저장되고, 본편이 오면 본편으로 교체된다.
        var sel2 = MediaUrlUtils.selectionAfterDetection(MediaUrlUtils.StreamSelection(), loop)
        assertEquals(loop, sel2.videoUrl)
        sel2 = MediaUrlUtils.selectionAfterDetection(sel2, cnnVideo)
        assertEquals(cnnVideo, sel2.videoUrl)
    }

    // ===== 그룹이 바뀌면 이전 그룹 오디오 정리 =====

    @Test
    fun newVideoGroup_dropsMismatchedOldAudio() {
        var sel = MediaUrlUtils.StreamSelection()
        sel = MediaUrlUtils.selectionAfterDetection(sel, cnnVideo)
        sel = MediaUrlUtils.selectionAfterDetection(sel, cnnAudio)
        assertEquals(cnnAudio, sel.audioUrl)

        val nextVideo = "https://cf.apac-free.prd.media.cnn.com/global/aaaaaaaa-2222-4abc-9def-000000000002/v/1_bbb/v5.mp4"
        sel = MediaUrlUtils.selectionAfterDetection(sel, nextVideo)
        assertEquals(nextVideo, sel.videoUrl)
        assertNull(sel.audioUrl)
        assertNull(sel.pairedAudioUrl)

        // 새 그룹 오디오가 오면 다시 페어링된다.
        val nextAudio = "https://cf.apac-free.prd.media.cnn.com/global/aaaaaaaa-2222-4abc-9def-000000000002/a/1_ccc/a1.mp4"
        sel = MediaUrlUtils.selectionAfterDetection(sel, nextAudio)
        assertEquals(nextAudio, sel.pairedAudioUrl)
    }

    @Test
    fun audioDoesNotReplaceVideoSlot_andLatestAudioWins() {
        var sel = MediaUrlUtils.selectionAfterDetection(MediaUrlUtils.StreamSelection(), cnnVideo)
        val a1 = cnnAudio
        val a2 = "https://music.example.com/audio/second.mp4"
        sel = MediaUrlUtils.selectionAfterDetection(sel, a1)
        sel = MediaUrlUtils.selectionAfterDetection(sel, a2)
        assertEquals(cnnVideo, sel.videoUrl)
        // a2 는 그룹 키가 없어(ungrouped) 호환 → 최신 오디오로 교체
        assertEquals(a2, sel.audioUrl)
        assertEquals(a2, sel.pairedAudioUrl)
    }

    @Test
    fun mediaExtensionAndDisplayName_stillWorkForManifestAndAudio() {
        assertEquals("m4a", MediaUrlUtils.mediaExtension("https://cdn.example.com/track.m4a?x=1"))
        assertEquals("mpd", MediaUrlUtils.mediaExtension("https://cdn.example.com/manifest.mpd"))
        assertEquals("a1.mp4", MediaUrlUtils.displayName(cnnAudio))
        assertEquals("v5.mp4", MediaUrlUtils.displayName(cnnVideo))
    }
}
