package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WebView 미디어 스트림 감지(.m3u8 / .mp4 등)와 스트림 자막 첫 청크 설정 단위 테스트.
 */
class MediaUrlUtilsTest {

    @Test
    fun detectsDirectMediaStreamUrls() {
        assertTrue(MediaUrlUtils.isMediaStreamUrl("https://cdn.example.com/live/playlist.m3u8"))
        assertTrue(MediaUrlUtils.isMediaStreamUrl("https://cdn.example.com/live/playlist.m3u8?token=abc#t=1"))
        assertTrue(MediaUrlUtils.isMediaStreamUrl("https://example.com/video.mp4"))
        assertTrue(MediaUrlUtils.isMediaStreamUrl("https://example.com/video.WEBM?x=1"))
        assertTrue(MediaUrlUtils.isMediaStreamUrl("http://example.com/a/b/audio.m4a"))
        assertTrue(MediaUrlUtils.isMediaStreamUrl("https://example.com/clip.mov"))
        assertTrue(MediaUrlUtils.isMediaStreamUrl("https://example.com/sound.mp3"))
    }

    @Test
    fun ignoresWebPagesAndNonMediaUrls() {
        assertFalse(MediaUrlUtils.isMediaStreamUrl("https://edition.cnn.com/"))
        assertFalse(MediaUrlUtils.isMediaStreamUrl("https://www.youtube.com/watch?v=abc"))
        assertFalse(MediaUrlUtils.isMediaStreamUrl("https://example.com/app.js"))
        assertFalse(MediaUrlUtils.isMediaStreamUrl("https://example.com/segment.ts"))
        assertFalse(MediaUrlUtils.isMediaStreamUrl("file:///sdcard/video.mp4"))
        assertFalse(MediaUrlUtils.isMediaStreamUrl("content://media/external/video/1"))
        assertFalse(MediaUrlUtils.isMediaStreamUrl(""))
        assertFalse(MediaUrlUtils.isMediaStreamUrl("mp4"))
    }

    @Test
    fun hlsDetection() {
        assertTrue(MediaUrlUtils.isHlsUrl("https://cdn.example.com/live/index.m3u8?token=1"))
        assertFalse(MediaUrlUtils.isHlsUrl("https://cdn.example.com/video.mp4"))
        assertFalse(MediaUrlUtils.isHlsUrl("https://example.com/page.html"))
    }

    @Test
    fun directStreamResult_wrapsUrlForPlayerAndStt() {
        val url = "https://cdn.example.com/live/playlist.m3u8?token=abc"
        val r = MediaUrlUtils.directStreamResult(url)
        assertEquals("direct", r.service)
        assertEquals(url, r.videoUrl)
        assertEquals(url, r.audioUrl)
        assertEquals("playlist.m3u8", r.title)
        assertEquals("application/x-mpegURL", r.videoMimeType)

        val mp4 = MediaUrlUtils.directStreamResult("https://example.com/video.mp4?t=1")
        assertEquals("video/mp4", mp4.videoMimeType)
        assertEquals("video.mp4", mp4.title)
    }

    @Test
    fun mediaExtension_andDisplayName() {
        assertEquals("mp4", MediaUrlUtils.mediaExtension("https://example.com/a/b.mp4?x=1"))
        assertEquals("m3u8", MediaUrlUtils.mediaExtension("https://example.com/a/b.M3U8"))
        assertNull(MediaUrlUtils.mediaExtension("https://example.com/"))
        assertEquals("video.mp4", MediaUrlUtils.displayName("https://example.com/dir/video.mp4?t=1#a"))
        assertEquals("cdn.example.com", MediaUrlUtils.displayName("https://cdn.example.com/"))
    }

    @Test
    fun subtitlePipeline_firstChunkIsTenToFifteenSeconds() {
        // 16kHz mono 16bit WAV = 32,000 bytes/s
        val first = SubtitlePipeline.FIRST_CHUNK_MAX_BYTES
        val firstSeconds = (first - 44) / 32000.0
        assertTrue("첫 청크 ${first / 1024}KB ≈ ${"%.1f".format(firstSeconds)}초 (10~15초 기대)", firstSeconds in 9.0..15.0)
        assertEquals(384 * 1024, first)

        // 후속 청크는 1~2MB 수준 유지
        val rest = SubtitlePipeline.STREAM_CHUNK_MAX_BYTES
        assertTrue("후속 청크 ${rest / 1024 / 1024}MB", rest in (1 * 1024 * 1024)..(2 * 1024 * 1024))
        assertEquals(GroqStt.STREAM_CHUNK_MAX_BYTES, rest)
        assertEquals(GroqStt.FIRST_CHUNK_MAX_BYTES, first)
    }
}
