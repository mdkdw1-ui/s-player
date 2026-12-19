package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.2: DASH(.mpd) 매니페스트 재생 지원 단위 테스트.
 */
class DashPlaybackSupportTest {

    private val cnnDashUrl =
        "https://gcp.apac-free.prd.media.max.com/v1/2026/12/19/abc/dash.mpd?manifest=1&token=xyz"

    @Test
    fun isDashUrl_detectsMpdWithOrWithoutQuery() {
        assertTrue(MediaUrlUtils.isDashUrl(cnnDashUrl))
        assertTrue(MediaUrlUtils.isDashUrl("https://cdn.example.com/vod/dash.mpd"))
        assertTrue(MediaUrlUtils.isDashUrl("https://cdn.example.com/vod/DASH.MPD?CMCD=abc#frag"))
        assertTrue(MediaUrlUtils.isDashUrl("  https://cdn.example.com/vod/stream.mpd?x=1  "))
    }

    @Test
    fun isDashUrl_rejectsOtherUrls() {
        assertFalse(MediaUrlUtils.isDashUrl("https://cdn.example.com/live/index.m3u8?token=1"))
        assertFalse(MediaUrlUtils.isDashUrl("https://cdn.example.com/video.mp4"))
        assertFalse(MediaUrlUtils.isDashUrl("https://edition.cnn.com/"))
        assertFalse(MediaUrlUtils.isDashUrl("file:///sdcard/vod/dash.mpd"))
        assertFalse(MediaUrlUtils.isDashUrl(""))
        assertFalse(MediaUrlUtils.isDashUrl(null))
    }

    @Test
    fun playbackMimeHint_returnsDashMimeOnlyForDashUrls() {
        assertEquals("application/dash+xml", MediaUrlUtils.playbackMimeHint(cnnDashUrl))
        assertEquals("application/dash+xml", MediaUrlUtils.playbackMimeHint("https://cdn.example.com/a.mpd"))
        assertNull(MediaUrlUtils.playbackMimeHint("https://cdn.example.com/live/index.m3u8"))
        assertNull(MediaUrlUtils.playbackMimeHint("https://cdn.example.com/video.mp4"))
        assertNull(MediaUrlUtils.playbackMimeHint(null))
    }

    @Test
    fun dashManifest_isNeverMergedWithSeparateAudio() {
        val dash = MediaUrlUtils.classifyStream(cnnDashUrl)
        assertTrue(dash.isManifest)
        assertEquals("application/dash+xml", MediaUrlUtils.guessMime(cnnDashUrl))
        // 매니페스트는 오디오까지 포함하므로 분리 오디오와 합치지 않는다.
        assertNull(
            MediaUrlUtils.pairAudioUrl(
                cnnDashUrl,
                "https://gcp.apac-free.prd.media.max.com/1/a/1_abc/a1.mp4"
            )
        )
    }

    @Test
    fun dashManifest_replacesSplitStreamsInSelection() {
        val split = MediaUrlUtils.StreamSelection(
            videoUrl = "https://gcp.apac-free.prd.media.max.com/1/v/1_abc/v5.mp4",
            audioUrl = "https://gcp.apac-free.prd.media.max.com/1/a/1_abc/a1.mp4"
        )
        val next = MediaUrlUtils.selectionAfterDetection(split, cnnDashUrl)
        assertEquals(cnnDashUrl, next.videoUrl)
        assertNull(next.audioUrl)
        assertNull(next.pairedAudioUrl)
    }

    @Test
    fun dashMediaSourceFactory_isOnUnitTestClasspath() {
        // media3-exoplayer-dash 모듈이 실제로 포함돼 DefaultMediaSourceFactory 의 리플렉션 로딩이 가능한지 확인.
        val clazz = Class.forName("androidx.media3.exoplayer.dash.DashMediaSource\$Factory")
        assertEquals("androidx.media3.exoplayer.dash.DashMediaSource\$Factory", clazz.name)
    }
}
