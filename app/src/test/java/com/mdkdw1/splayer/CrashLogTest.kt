package com.mdkdw1.splayer

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * v0.9.1: 전역 크래시 로그 저장기(CrashLog) 저장/읽기/1회 표시/핸들러 설치 테스트.
 */
class CrashLogTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() {
        LogBus.clear()
        CrashLog.resetForTest()
    }

    @After
    fun tearDown() {
        LogBus.clear()
        CrashLog.resetForTest()
    }

    @Test
    fun format_containsHeaderThreadAndStack() {
        val boom = IllegalStateException("합체 재생 실패 테스트", IllegalArgumentException("원인"))
        val text = CrashLog.format(boom, timestamp = 0L, thread = Thread("main").apply { priority = 5 })
        assertTrue(text.contains("=== S-Player crash @"))
        assertTrue(text.contains("thread: main"))
        assertTrue(text.contains("IllegalStateException: 합체 재생 실패 테스트"))
        assertTrue(text.contains("Caused by: java.lang.IllegalArgumentException: 원인"))
        assertTrue(text.contains("at com.mdkdw1.splayer.CrashLogTest"))
    }

    @Test
    fun save_writesLastCrashFile_inFilesDir() {
        val dir = tmp.newFolder("files")
        val e = RuntimeException("CNN 재생 크래시")
        val ok = CrashLog.save(dir, e, Thread.currentThread(), timestamp = 0L)
        assertTrue(ok)
        val f = File(dir, CrashLog.FILE_NAME)
        assertTrue(f.exists())
        val text = f.readText()
        assertTrue(text.contains("RuntimeException: CNN 재생 크래시"))
        assertTrue(text.contains("CrashLogTest"))
    }

    @Test
    fun save_withNullDir_returnsFalseWithoutThrowing() {
        assertFalse(CrashLog.save(null, RuntimeException("x")))
    }

    @Test
    fun peek_readsWithoutDeleting_andConsumeDeletesOnce() {
        val dir = tmp.newFolder("files2")
        CrashLog.save(dir, RuntimeException("first crash"))

        val peeked = CrashLog.peek(dir)
        assertNotNull(peeked)
        assertTrue(peeked!!.contains("first crash"))
        assertTrue(File(dir, CrashLog.FILE_NAME).exists())

        val consumed = CrashLog.consume(dir)
        assertNotNull(consumed)
        assertTrue(consumed!!.contains("first crash"))
        assertFalse(File(dir, CrashLog.FILE_NAME).exists())
        assertNull(CrashLog.consume(dir))
        assertNull(CrashLog.peek(dir))
    }

    @Test
    fun consume_missingFile_returnsNull() {
        assertNull(CrashLog.consume(tmp.newFolder("empty")))
        assertNull(CrashLog.consume(null))
    }

    @Test
    fun save_truncatesOversizedCrashText() {
        val dir = tmp.newFolder("big")
        val huge = RuntimeException("x".repeat(CrashLog.MAX_CHARS * 2))
        assertTrue(CrashLog.save(dir, huge, timestamp = 0L))
        val len = File(dir, CrashLog.FILE_NAME).length()
        assertTrue("저장 길이 $len", len <= CrashLog.MAX_CHARS.toLong())
        assertTrue(len > 0)
    }

    @Test
    fun consumeAndLog_postsCrashLinesToLogBus_andDeletesFile() {
        val dir = tmp.newFolder("logbus")
        CrashLog.save(dir, IllegalStateException("미처리 크래시"), timestamp = 0L)
        val logged = CrashLog.consumeAndLog(dir)
        assertTrue(logged > 0)
        val lines = LogBus.lines.value
        assertTrue(lines.isNotEmpty())
        assertTrue(lines.first().contains("][CRASH] 이전 실행 크래시 발견"))
        assertTrue(lines.any { it.contains("][CRASH]") && it.contains("IllegalStateException: 미처리 크래시") })
        assertTrue(lines.any { it.contains("][CRASH]") && it.contains("CrashLogTest") })
        assertFalse(File(dir, CrashLog.FILE_NAME).exists())
        // 두 번째 호출은 아무것도 로그하지 않는다.
        assertEquals(0, CrashLog.consumeAndLog(dir))
    }

    @Test
    fun consumeAndLog_withoutCrashFile_logsNothing() {
        val dir = tmp.newFolder("none")
        assertEquals(0, CrashLog.consumeAndLog(dir))
        assertTrue(LogBus.lines.value.isEmpty())
    }

    @Test
    fun install_capturesUncaughtException_toFile_andForwardsToPreviousHandler() {
        val dir = tmp.newFolder("install")
        val previousCalled = AtomicReference<Throwable?>(null)
        val previous = Thread.UncaughtExceptionHandler { _, e -> previousCalled.set(e) }
        val oldDefault = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler(previous)
            CrashLog.resetForTest()
            CrashLog.install(dir)
            // 중복 설치해도 한 번만 감싼다(previous 가 그대로 previous 를 부른다).
            CrashLog.install(dir)

            val boom = IllegalStateException("전역 핸들러 테스트")
            val latch = CountDownLatch(1)
            val worker = Thread({
                try {
                    throw boom
                } finally {
                    latch.countDown()
                }
            }, "crash-worker")
            worker.start()
            assertTrue("스레드 종료 대기", latch.await(4, TimeUnit.SECONDS))
            worker.join(3000)

            assertEquals(boom, previousCalled.get())
            val saved = CrashLog.peek(dir)
            assertNotNull(saved)
            assertTrue(saved!!.contains("IllegalStateException: 전역 핸들러 테스트"))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(oldDefault)
            CrashLog.resetForTest()
        }
    }
}
