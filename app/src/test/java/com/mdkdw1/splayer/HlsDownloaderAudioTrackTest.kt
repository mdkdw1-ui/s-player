package com.mdkdw1.splayer

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsDownloaderAudioTrackTest {

    private val base = "https://cdn.example.com/live/master.m3u8".toHttpUrlOrNull()!!

    private val masterWithAudio = """
        #EXTM3U
        #EXT-X-VERSION:4
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="English, US",LANGUAGE="en",DEFAULT=NO,AUTOSELECT=YES,URI="audio/en.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Korean",LANGUAGE="ko",DEFAULT=YES,AUTOSELECT=YES,URI="audio/ko.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="subs/en.m3u8"
        #EXT-X-MEDIA:TYPE=VIDEO,GROUP-ID="vid",NAME="Main",DEFAULT=YES,URI="video/main.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,AUDIO="aud"
        low/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,AUDIO="aud"
        high/index.m3u8
    """.trimIndent()

    @Test
    fun parseAudioRenditions_onlyAudioTracksWithUri() {
        val list = HlsDownloader.parseAudioRenditions(masterWithAudio)
        assertEquals(2, list.size)
        assertEquals("audio/en.m3u8", list[0].uri)
        assertFalse(list[0].isDefault)
        assertEquals("en", list[0].language)
        assertEquals("aud", list[0].groupId)
        assertEquals("audio/ko.m3u8", list[1].uri)
        assertTrue(list[1].isDefault)
        assertEquals("ko", list[1].language)
    }

    @Test
    fun pickAudioTrackUrl_prefersDefaultRendition() {
        val url = HlsDownloader.pickAudioTrackUrl(masterWithAudio, base)
        assertEquals("https://cdn.example.com/live/audio/ko.m3u8", url.toString())
    }

    @Test
    fun pickAudioTrackUrl_fallsBackToFirstWhenNoDefault() {
        val playlist = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="A",URI="a.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="B",URI="b.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=500000,AUDIO="a"
            v.m3u8
        """.trimIndent()
        assertEquals(
            "https://cdn.example.com/live/a.m3u8",
            HlsDownloader.pickAudioTrackUrl(playlist, base).toString()
        )
    }

    @Test
    fun pickAudioTrackUrl_returnsNullWhenMuxedOrNoAudioMedia() {
        // URI 없는 AUDIO 렌디션(비디오 변형에 오디오가 먹스됨) → null
        val muxed = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Muxed",DEFAULT=YES
            #EXT-X-STREAM-INF:BANDWIDTH=500000,AUDIO="a"
            v.m3u8
        """.trimIndent()
        assertNull(HlsDownloader.pickAudioTrackUrl(muxed, base))

        val noMedia = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=500000
            v.m3u8
        """.trimIndent()
        assertNull(HlsDownloader.pickAudioTrackUrl(noMedia, base))
        assertEquals(0, HlsDownloader.parseAudioRenditions(noMedia).size)
    }

    @Test
    fun pickLowestBandwidthVariant_stillWorksAsFallback() {
        val url = HlsDownloader.pickLowestBandwidthVariant(masterWithAudio, base)
        assertEquals("https://cdn.example.com/live/low/index.m3u8", url.toString())
    }

    @Test
    fun absoluteAudioUri_isResolvedAsIs() {
        val playlist = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Abs",DEFAULT=YES,URI="https://other.example.com/audio.m3u8?x=1,2"
            #EXT-X-STREAM-INF:BANDWIDTH=500000,AUDIO="a"
            v.m3u8
        """.trimIndent()
        val url = HlsDownloader.pickAudioTrackUrl(playlist, base)
        assertEquals("https://other.example.com/audio.m3u8?x=1,2", url.toString())
        assertEquals(1, HlsDownloader.parseAudioRenditions(playlist).size)
    }
}
