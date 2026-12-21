package com.mdkdw1.splayer

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.mdkdw1.splayer.audio.AudioPaths
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** v0.9.3: 대본(타임라인 자막) 한 줄. */
data class TranscriptEntry(
    val startMs: Long,
    val endMs: Long,
    val original: String,
    val translated: String
) {
    fun isEmpty(): Boolean = original.isBlank() && translated.isBlank()
    fun primaryText(): String = translated.trim().ifBlank { original.trim() }
}

/**
 * v0.9.3 재생 중 실시간 자막 타임라인 세션.
 *
 * - 확정/중간 인식이 같은 문장으로 연달아 들어오면 중복 줄을 만들지 않고 끝 시각만 늘린다.
 * - 같은 시작 지점(±400ms)에서 원문만 먼저 들어온 중간 인식은 번역이 도착하면 같은 줄을 갱신한다.
 * - 최대 [maxEntries] 줄만 보관해 긴 영상에서도 메모리가 무한히 늘지 않는다.
 * 스레드 안전(내부 lock). 순수 Kotlin — JVM 단위 테스트 대상.
 */
class TranscriptSession(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val mergeWindowMs: Long = DEFAULT_MERGE_WINDOW_MS
) {
    private val lock = Any()
    private val entries = ArrayList<TranscriptEntry>()

    val size: Int get() = synchronized(lock) { entries.size }
    fun isEmpty(): Boolean = size == 0

    /**
     * 한 자막 조각을 세션에 추가한다.
     * @param replacesPrevious v0.9.6: 문맥 이어 번역으로 직전 줄을 합친 문장으로 교체할 때 true
     * @return 실제로 추가/갱신되었으면 true, 빈 텍스트면 false.
     */
    fun add(
        original: String,
        translated: String,
        startMs: Long,
        endMs: Long,
        replacesPrevious: Boolean = false
    ): Boolean {
        val o = original.trim()
        val t = translated.trim()
        if (o.isEmpty() && t.isEmpty()) return false
        val start = startMs.coerceAtLeast(0L)
        val end = maxOf(endMs, start + 1L)
        val cap = maxEntries.coerceAtLeast(1)
        synchronized(lock) {
            if (replacesPrevious && entries.isNotEmpty()) {
                // 직전 발화를 합쳐진 전체 문장으로 교체 — 대본에 중복 줄이 남지 않는다.
                val last = entries[entries.size - 1]
                entries[entries.size - 1] = TranscriptEntry(
                    startMs = last.startMs,
                    endMs = maxOf(last.endMs, end),
                    original = o.ifEmpty { last.original },
                    translated = t.ifEmpty { last.translated }
                )
                return true
            }
            val last = entries.lastOrNull()
            if (last != null) {
                val sameText = last.original.trim() == o && last.translated.trim() == t
                val nearby = start <= last.endMs + mergeWindowMs && start >= last.startMs - 400L
                if (sameText && nearby) {
                    entries[entries.size - 1] = last.copy(
                        startMs = minOf(last.startMs, start),
                        endMs = maxOf(last.endMs, end)
                    )
                    return true
                }
                // 중간 인식(원문만) → 번역 확정으로 같은 줄 갱신
                if (kotlin.math.abs(last.startMs - start) <= 400L &&
                    (last.translated.isBlank() || t.isBlank() || o == last.original.trim())
                ) {
                    if (last.translated.isNotBlank() && t.isNotBlank() && last.translated.trim() != t) {
                        // 서로 다른 번역문이면 별도 줄로 둔다
                    } else {
                        entries[entries.size - 1] = TranscriptEntry(
                            startMs = last.startMs,
                            endMs = maxOf(last.endMs, end),
                            original = o.ifEmpty { last.original },
                            translated = t.ifEmpty { last.translated }
                        )
                        return true
                    }
                }
            }
            entries.add(TranscriptEntry(start, end, o, t))
            while (entries.size > cap) entries.removeAt(0)
            return true
        }
    }

    /** 시작 시각 오름차순 스냅샷. */
    fun snapshot(): List<TranscriptEntry> = synchronized(lock) { entries.sortedBy { it.startMs } }

    fun clear() = synchronized(lock) { entries.clear() }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 2000
        const val DEFAULT_MERGE_WINDOW_MS = 2500L
    }
}

/** v0.9.3: 자막 대본 내보내기 형식. */
enum class TranscriptFormat(val extension: String, val mimeType: String, val label: String) {
    SRT("srt", "application/x-subrip", "SRT"),
    TXT("txt", "text/plain", "TXT")
}

/**
 * v0.9.3 자막 타임라인/대본을 .srt/.txt 로 렌더링하는 순수 로직.
 */
object TranscriptExporter {

    /** 빈 줄 제거·시간 보정·정렬을 거친 유효 항목 목록. */
    fun sanitize(entries: List<TranscriptEntry>): List<TranscriptEntry> {
        val out = ArrayList<TranscriptEntry>(entries.size)
        for (e in entries) {
            if (e.isEmpty()) continue
            val start = e.startMs.coerceAtLeast(0L)
            val end = maxOf(e.endMs, start + 1L)
            out.add(TranscriptEntry(start, end, e.original.trim(), e.translated.trim()))
        }
        out.sortBy { it.startMs }
        return out
    }

    /**
     * SRT 렌더링. dual=true 면 원문 줄 + 번역 줄을 함께 싣고, false 면 번역문(없으면 원문)만 싣는다.
     */
    fun renderSrt(entries: List<TranscriptEntry>, dual: Boolean = true): String {
        val list = sanitize(entries)
        if (list.isEmpty()) return ""
        val sb = StringBuilder()
        var idx = 1
        for (e in list) {
            val lines = ArrayList<String>(2)
            if (dual) {
                if (e.original.isNotBlank()) lines.add(e.original)
                if (e.translated.isNotBlank() && e.translated != e.original) lines.add(e.translated)
            } else {
                lines.add(e.primaryText())
            }
            if (lines.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(idx++).append('\n')
            sb.append(SrtUtils.formatTime(e.startMs)).append(" --> ").append(SrtUtils.formatTime(e.endMs)).append('\n')
            for (l in lines) sb.append(l).append('\n')
        }
        return sb.toString().trimEnd('\n') + if (sb.isNotEmpty()) "\n" else ""
    }

    /**
     * TXT 렌더링. 기본은 "[00:12] 번역문" 형태 타임스탬프 포함, withTimestamps=false 면 본문만.
     */
    fun renderTxt(
        entries: List<TranscriptEntry>,
        dual: Boolean = true,
        withTimestamps: Boolean = true
    ): String {
        val list = sanitize(entries)
        if (list.isEmpty()) return ""
        val sb = StringBuilder()
        for (e in list) {
            val prefix = if (withTimestamps) "[${ResumePolicy.formatClock(e.startMs)}] " else ""
            if (dual) {
                val o = e.original
                val t = e.translated
                when {
                    o.isNotBlank() && t.isNotBlank() && o != t -> sb.append(prefix).append(o).append(" / ").append(t).append('\n')
                    else -> sb.append(prefix).append(e.primaryText()).append('\n')
                }
            } else {
                sb.append(prefix).append(e.primaryText()).append('\n')
            }
        }
        return sb.toString()
    }

    /** 파일명에 쓸 수 없는 문자를 _ 로 바꾼다. */
    fun sanitizeBaseName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_', '.')
        return cleaned.take(48).ifBlank { "splayer_script" }
    }

    /** 예: "splayer_script_20261220_021500.srt" */
    fun suggestFileName(
        baseName: String = "splayer_script",
        extension: String,
        timestampMs: Long,
        timeZone: java.util.TimeZone? = null
    ): String {
        val fmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        if (timeZone != null) fmt.timeZone = timeZone
        return "${sanitizeBaseName(baseName)}_${fmt.format(Date(timestampMs))}.$extension"
    }
}

/** v0.9.3 Android 파일 쓰기 + 공유 인텐트. 파일 IO 실패는 null 로 돌려 앱을 죽이지 않는다. */
object TranscriptFileStore {
    private const val TAG = "EXPORT"

    fun write(context: Context, entries: List<TranscriptEntry>, format: TranscriptFormat, dual: Boolean): File? {
        return try {
            val clean = TranscriptExporter.sanitize(entries)
            if (clean.isEmpty()) {
                LogBus.log(TAG, "내보낼 자막이 없습니다")
                return null
            }
            val content = when (format) {
                TranscriptFormat.SRT -> TranscriptExporter.renderSrt(clean, dual)
                TranscriptFormat.TXT -> TranscriptExporter.renderTxt(clean, dual, withTimestamps = true)
            }
            if (content.isBlank()) return null
            val dir = AudioPaths.subtitleDir(context)
            val name = TranscriptExporter.suggestFileName(
                baseName = "splayer_script",
                extension = format.extension,
                timestampMs = System.currentTimeMillis()
            )
            val file = File(dir, name)
            file.writeText(content)
            LogBus.log(TAG, "${format.label} 저장: ${file.name} (${clean.size}줄, ${content.length}자)")
            file
        } catch (t: Throwable) {
            LogBus.log(TAG, "내보내기 실패(${format.label}): ${t.message ?: t.javaClass.simpleName}")
            null
        }
    }

    fun writeSrt(context: Context, entries: List<TranscriptEntry>, dual: Boolean): File? =
        write(context, entries, TranscriptFormat.SRT, dual)

    fun writeTxt(context: Context, entries: List<TranscriptEntry>, dual: Boolean): File? =
        write(context, entries, TranscriptFormat.TXT, dual)

    /** FileProvider URI 로 공유 시트를 연다. 실패해도 예외를 던지지 않는다. */
    fun buildShareIntent(context: Context, file: File, format: TranscriptFormat): Intent? {
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            Intent(Intent.ACTION_SEND).apply {
                type = format.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (t: Throwable) {
            LogBus.log(TAG, "공유 인텐트 생성 실패: ${t.message ?: t.javaClass.simpleName}")
            null
        }
    }
}
