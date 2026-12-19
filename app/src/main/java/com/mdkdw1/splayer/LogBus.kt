package com.mdkdw1.splayer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object LogBus {
    private const val MAX = 200

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    private val timeFormat = ThreadLocal.withInitial {
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
    }

    /**
     * 여러 스레드(UI, IO, JNI 콜백)에서 동시에 호출되므로 동기화한다.
     * 동기화 없이 `_lines.value` 를 복사-수정-대입하면 로그가 유실될 수 있었다.
     */
    fun log(tag: String, msg: String) {
        val time = timeFormat.get()?.format(java.util.Date()) ?: ""
        val line = "[$time][$tag] $msg"
        synchronized(this) {
            val cur = _lines.value.toMutableList()
            cur.add(line)
            while (cur.size > MAX) cur.removeAt(0)
            _lines.value = cur
        }
        android.util.Log.d("SPlayer", line)
    }

    fun clear() {
        synchronized(this) { _lines.value = emptyList() }
    }
}
