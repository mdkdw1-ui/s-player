package com.mdkdw1.splayer

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v0.9.1: 전역 미처리 예외(UncaughtException) 크래시 로그 보존기.
 *
 * - [install] 로 `Thread.setDefaultUncaughtExceptionHandler` 를 감싸, 앱이 미처리 예외로 죽더라도
 *   스택트레이스를 `filesDir/last_crash.txt` 에 저장한 뒤 원래 핸들러로 넘긴다(시스템 기본 처리 유지).
 * - 다음 실행 때 [PlayerViewModel] init 에서 [consumeAndLog] 를 호출해 `LogBus` 에 `CRASH` 태그로
 *   남기므로, 재실행 후 🐞 로그 버튼만 누르면 직전 크래시 원인을 확인할 수 있다.
 * - Android API 에 의존하지 않는 파일/문자열 처리라 JVM 단위 테스트로 검증한다.
 */
object CrashLog {
    const val TAG = "CRASH"
    const val FILE_NAME = "last_crash.txt"

    /** 한 파일에 저장하는 최대 문자 수(과도한 폭주 방지). */
    const val MAX_CHARS = 64 * 1024

    /** LogBus 로 옮길 때 최대 줄 수(기존 로그가 밀려나지 않게 상한). */
    const val MAX_LOG_LINES = 120

    @Volatile
    private var installed = false

    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    fun crashFile(filesDir: File): File = File(filesDir, FILE_NAME)

    /** 크래시 스택트레이스를 사람이 읽기 쉬운 문자열로 만든다. (순수 함수) */
    fun format(
        throwable: Throwable,
        timestamp: Long = System.currentTimeMillis(),
        thread: Thread? = null
    ): String {
        val time = timeFormat.get()?.format(Date(timestamp)) ?: timestamp.toString()
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        pw.println("=== S-Player crash @ $time ===")
        pw.println("thread: ${thread?.name ?: "unknown"} (priority=${thread?.priority ?: -1})")
        try {
            pw.println(
                "device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} " +
                    "/ Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})"
            )
        } catch (_: Throwable) {
            // 단위 테스트 등 Android Build 가 없는 환경
        }
        throwable.printStackTrace(pw)
        pw.flush()
        return sw.toString()
    }

    /** 스택트레이스를 `filesDir/last_crash.txt` 에 저장한다. 실패해도 예외를 던지지 않는다. */
    fun save(
        filesDir: File?,
        throwable: Throwable,
        thread: Thread? = null,
        timestamp: Long = System.currentTimeMillis()
    ): Boolean {
        val dir = filesDir ?: return false
        return try {
            if (!dir.exists()) dir.mkdirs()
            val text = format(throwable, timestamp, thread)
            val limited = if (text.length > MAX_CHARS) text.substring(0, MAX_CHARS) else text
            crashFile(dir).writeText(limited)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** 저장된 크래시 로그를 읽기만 한다(삭제하지 않음). 없으면 null. */
    fun peek(filesDir: File?): String? {
        val dir = filesDir ?: return null
        return try {
            val f = crashFile(dir)
            if (!f.exists()) return null
            f.readText().ifBlank { null }
        } catch (_: Throwable) {
            null
        }
    }

    /** 저장된 크래시 로그를 읽고 파일을 삭제한다(1회 표시). 없으면 null. */
    fun consume(filesDir: File?): String? {
        val dir = filesDir ?: return null
        return try {
            val f = crashFile(dir)
            if (!f.exists()) return null
            val text = f.readText()
            try { f.delete() } catch (_: Throwable) {}
            text.ifBlank { null }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 저장된 크래시 로그를 읽어 LogBus 에 `CRASH` 태그로 남기고 파일을 삭제한다.
     * @return LogBus 에 남긴 줄 수(크래시 로그가 없으면 0).
     */
    fun consumeAndLog(filesDir: File?): Int {
        val text = consume(filesDir) ?: return 0
        val lines = text.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return 0
        try {
            LogBus.log(TAG, "이전 실행 크래시 발견 (${lines.size}줄)")
            val shown = lines.take(MAX_LOG_LINES)
            for (line in shown) LogBus.log(TAG, line)
            if (lines.size > shown.size) {
                LogBus.log(TAG, "… 외 ${lines.size - shown.size}줄 생략")
            }
            return shown.size
        } catch (_: Throwable) {
            return 0
        }
    }

    /**
     * 전역 UncaughtExceptionHandler 설치. 이전 핸들러로 그대로 넘겨 앱 종료 등 시스템 기본 처리를 유지한다.
     * 여러 번 호출해도 핸들러는 한 번만 감싼다.
     */
    @Synchronized
    fun install(filesDir: File?) {
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                save(filesDir, throwable, thread)
            } catch (_: Throwable) {
            }
            try {
                if (previous != null) {
                    previous.uncaughtException(thread, throwable)
                } else {
                    android.util.Log.e("SPlayer", "FATAL EXCEPTION: ${thread.name}", throwable)
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
            } catch (_: Throwable) {
            }
        }
    }

    /** 단위 테스트용: 설치 플래그 초기화(핸들러 복원은 테스트가 직접 한다). */
    internal fun resetForTest() {
        installed = false
    }
}
