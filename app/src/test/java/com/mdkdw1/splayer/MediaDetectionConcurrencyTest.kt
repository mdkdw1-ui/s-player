package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * v0.9.1: WebView shouldInterceptRequest(백그라운드 스레드)와 JS 브리지(메인 스레드)가
 * 동시에 부르는 onMediaUrlDetected 경로(MediaDetectionCoordinator + mediaDetectLock)와
 * 재생 URL 가드(isValidPlaybackUrl) 단위 테스트.
 */
class MediaDetectionConcurrencyTest {

    private val groupA = "https://cf.apac-free.prd.media.cnn.com/global/aaaa-1111"
    private val groupB = "https://cf.apac-free.prd.media.cnn.com/global/bbbb-2222"
    private val videoA = "$groupA/v/1_a4050c/v5.mp4?CMCD=vid%3D1"
    private val audioA = "$groupA/a/1_17c4c7/a1.mp4?CMCD=aud%3D1"
    private val videoB = "$groupB/v/1_a4050c/v5.mp4"
    private val audioB = "$groupB/a/1_17c4c7/a1.mp4"
    private val manifest = "https://cdn.example.com/live/master.m3u8?token=abc"
    private val loop = "https://cdn.example.com/loops/bg_loop.mp4"

    @Test
    fun detect_serializedAcrossManyThreads_neverThrows_andKeepsConsistentSelection() {
        val lock = Any()
        val shared = AtomicReference(MediaUrlUtils.StreamSelection())
        val manager = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val errors = AtomicReference<Throwable?>(null)
        val futures = (0 until 8).map { t ->
            manager.submit {
                try {
                    start.await()
                    // 각 스레드가 비디오/오디오/매니페스트/루프/비미디어를 무작위 순서로 계속 감지한다.
                    val samples = listOf(videoA, audioA, videoB, audioB, loop, "https://edition.cnn.com/index.html", "", "   ")
                    repeat(150) { i ->
                        val raw = samples[(t * 7 + i) % samples.size]
                        MediaDetectionCoordinator.detect(
                            lock = lock,
                            current = { shared.get() },
                            write = { sel -> shared.set(sel) },
                            rawUrl = raw
                        )
                    }
                } catch (e: Throwable) {
                    errors.compareAndSet(null, e)
                }
            }
        }
        start.countDown()
        futures.forEach { it.get(10, TimeUnit.SECONDS) }
        manager.shutdownNow()
        assertNull("동시 감지 중 예외: ${errors.get()}", errors.get())

        val sel = shared.get()
        assertNotNull(sel)
        // 최종 선택은 항상 같은 그룹의 비디오+오디오이거나 비어 있거나 같은 그룹 뿐이어야 한다.
        if (sel.videoUrl != null && sel.audioUrl != null) {
            val v = MediaUrlUtils.classifyStream(sel.videoUrl!!)
            val a = MediaUrlUtils.classifyStream(sel.audioUrl!!)
            assertTrue("그룹 혼합 금지: ${sel.videoUrl} + ${sel.audioUrl}", MediaUrlUtils.isCompatibleGroup(v, a))
        }
    }

    @Test
    fun selectionAfterDetection_ignoresAudioFromOtherGroup_untilMatchingVideoArrives() {
        var sel = MediaUrlUtils.selectionAfterDetection(MediaUrlUtils.StreamSelection(), videoA)
        assertEquals(videoA, sel.videoUrl)
        // 다른 그룹의 오디오가 뒤늦게 오면 무시한다(비디오·오디오 그룹 혼합 방지).
        sel = MediaUrlUtils.selectionAfterDetection(sel, audioB)
        assertEquals(videoA, sel.videoUrl)
        assertNull(sel.audioUrl)
        // 같은 그룹 오디오는 받아들인다.
        sel = MediaUrlUtils.selectionAfterDetection(sel, audioA)
        assertEquals(audioA, sel.audioUrl)
        assertEquals(audioA, sel.pairedAudioUrl)
        // 비디오가 없을 때는 오디오만 먼저 보관하고, 호환 그룹 비디오가 오면 유지한다.
        var sel2 = MediaUrlUtils.selectionAfterDetection(MediaUrlUtils.StreamSelection(), audioA)
        sel2 = MediaUrlUtils.selectionAfterDetection(sel2, videoA)
        assertEquals(videoA, sel2.videoUrl)
        assertEquals(audioA, sel2.audioUrl)
    }

    @Test
    fun detect_returnsNull_forBlankOrNonMedia() {
        val lock = Any()
        val sel = MediaUrlUtils.StreamSelection()
        assertNull(MediaDetectionCoordinator.detect(lock, { sel }, { }, ""))
        assertNull(MediaDetectionCoordinator.detect(lock, { sel }, { }, "   "))
        assertNull(MediaDetectionCoordinator.detect(lock, { sel }, { }, null))
        assertNull(MediaDetectionCoordinator.detect(lock, { sel }, { }, "https://edition.cnn.com/"))
        assertNull(MediaDetectionCoordinator.detect(lock, { sel }, { }, "https://example.com/app.js"))
    }

    @Test
    fun detect_reportsChangesAndDoesNotWriteWhenUnchanged() {
        val lock = Any()
        var sel = MediaUrlUtils.StreamSelection()
        var writes = 0

        val o1 = MediaDetectionCoordinator.detect(lock, { sel }, { sel = it; writes++ }, videoA)
        assertNotNull(o1)
        assertTrue(o1!!.changedVideo)
        assertFalse(o1.changedAudio)
        assertEquals(1, writes)

        val o2 = MediaDetectionCoordinator.detect(lock, { sel }, { sel = it; writes++ }, audioA)
        assertNotNull(o2)
        assertFalse(o2!!.changedVideo)
        assertTrue(o2.changedAudio)
        assertEquals(2, writes)
        assertEquals(audioA, sel.audioUrl)

        // 같은 스트림 재감지(쿼리만 다름) → 쓰기 없음
        val o3 = MediaDetectionCoordinator.detect(lock, { sel }, { sel = it; writes++ }, videoA.substringBefore('?'))
        assertNotNull(o3)
        assertFalse(o3!!.changedVideo)
        assertFalse(o3.changedAudio)
        assertEquals(2, writes)
        assertFalse(o3.ignoredLoop)

        // 본편이 있으면 루프는 후순위로 무시(ignoredLoop=true)
        val o4 = MediaDetectionCoordinator.detect(lock, { sel }, { sel = it; writes++ }, loop)
        assertNotNull(o4)
        assertTrue(o4!!.ignoredLoop)
        assertEquals(2, writes)

        // 매니페스트가 오면 비디오·오디오를 모두 교체하고 오디오 슬롯을 비운다.
        val o5 = MediaDetectionCoordinator.detect(lock, { sel }, { sel = it; writes++ }, manifest)
        assertNotNull(o5)
        assertTrue(o5!!.changedVideo)
        assertTrue(o5.changedAudio)
        assertEquals(manifest, sel.videoUrl)
        assertNull(sel.audioUrl)
        assertEquals(3, writes)
    }

    @Test
    fun detect_writeFailure_doesNotThrowAndReportsUnchanged() {
        val lock = Any()
        val sel = MediaUrlUtils.StreamSelection()
        val o = MediaDetectionCoordinator.detect(
            lock = lock,
            current = { sel },
            write = { throw IllegalStateException("write 실패") },
            rawUrl = videoA
        )
        assertNotNull(o)
        assertFalse(o!!.changedVideo)
        assertFalse(o.changedAudio)
    }

    @Test
    fun isValidPlaybackUrl_acceptsHttpFileContentAndRejectsInvalid() {
        assertTrue(MediaUrlUtils.isValidPlaybackUrl("https://cdn.example.com/v5.mp4?token=1"))
        assertTrue(MediaUrlUtils.isValidPlaybackUrl("http://example.com/live.m3u8"))
        assertTrue(MediaUrlUtils.isValidPlaybackUrl("  https://example.com/a.mp4  "))
        assertTrue(MediaUrlUtils.isValidPlaybackUrl("file:///data/user/0/com.mdkdw1.splayer/cache/a.mp4"))
        assertTrue(MediaUrlUtils.isValidPlaybackUrl("content://media/external/video/1"))

        assertFalse(MediaUrlUtils.isValidPlaybackUrl(null))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl(""))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("   "))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("v5.mp4"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("/data/local/a.mp4"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("https://"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("https:///v5.mp4"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("https://:8080/v5.mp4"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("http://"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("javascript:alert(1)"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("blob:https://example.com/abc"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("data:video/mp4;base64,AAAA"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("https://example.com/a b.mp4"))
        assertFalse(MediaUrlUtils.isValidPlaybackUrl("https://example.com/a\nb.mp4"))
        assertEquals("https", MediaUrlUtils.playbackScheme(" HTTPS://example.com/x "))
        assertNull(MediaUrlUtils.playbackScheme("no-scheme"))
    }
}
