package com.mdkdw1.splayer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CopyOnWriteArrayList

object LogBus {
    const val MAX_LINES = 200
    private const val MAX = MAX_LINES

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    private val timeFormat = ThreadLocal.withInitial {
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
    }

    /**
     * 새 로그(버퍼 전체 스냅샷)가 기록될 때마다 호출되는 리스너.
     * 어떤 스레드(UI/IO/JNI 콜백)에서 log() 가 불릴 수 있으므로 UI 갱신은 리스너 쪽에서
     * 각자 메인 스레드로 post 해야 한다(플로팅 자막창 실시간 로그 뷰가 이 리스너를 구독).
     */
    private val listeners = CopyOnWriteArrayList<(List<String>) -> Unit>()

    fun addListener(listener: (List<String>) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (List<String>) -> Unit) {
        listeners.remove(listener)
    }

    /**
     * 여러 스레드(UI, IO, JNI 콜백)에서 동시에 호출되므로 동기화한다.
     * 동기화 없이 `_lines.value` 를 복사-수정-대입하면 로그가 유실될 수 있었다.
     */
    fun log(tag: String, msg: String) {
        val time = timeFormat.get()?.format(java.util.Date()) ?: ""
        val line = formatLine(time, tag, msg)
        val snapshot: List<String>
        synchronized(this) {
            val cur = appendLine(_lines.value, line)
            _lines.value = cur
            snapshot = cur
        }
        for (l in listeners) {
            try {
                l(snapshot)
            } catch (_: Throwable) {
                // 리스너 예외가 로그 기록이나 다른 리스너를 막지 않게 한다.
            }
        }
        android.util.Log.d("SPlayer", line)
    }

    fun clear() {
        synchronized(this) { _lines.value = emptyList() }
    }

    // ===== 순수 함수 (단위 테스트 대상) =====

    /** 로그 한 줄 포맷: `[HH:mm:ss][TAG] 메시지`. */
    fun formatLine(time: String, tag: String, msg: String): String = "[$time][$tag] $msg"

    /** 버퍼에 한 줄을 추가하고 최대 max 개(기본 MAX_LINES=200)만 유지한다. 오래된 줄부터 제거. */
    fun appendLine(current: List<String>, line: String, max: Int = MAX_LINES): List<String> {
        if (max <= 0) return emptyList()
        val out = ArrayList<String>(minOf(current.size + 1, max))
        val skip = (current.size + 1 - max).coerceAtLeast(0)
        for (i in skip until current.size) out.add(current[i])
        out.add(line)
        return out
    }

    /** 버퍼에서 마지막 count 줄만 꺼낸다(플로팅 로그 뷰 스크롤백용). */
    fun tail(lines: List<String>, count: Int): List<String> {
        if (count <= 0) return emptyList()
        if (lines.size <= count) return lines.toList()
        return lines.subList(lines.size - count, lines.size).toList()
    }

    /** 로그 전체를 클립보드용 텍스트로 만든다. */
    fun copyText(lines: List<String>): String = lines.joinToString("\n")
}
