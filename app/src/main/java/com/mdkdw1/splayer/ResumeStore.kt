package com.mdkdw1.splayer

import android.content.Context
import kotlin.math.roundToInt

/** v0.9.3: 최근 시청 영상 1건 (이어보기용). */
data class WatchEntry(
    val url: String,
    val title: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val updatedAt: Long = 0L
) {
    fun progressFraction(): Float = ResumePolicy.progressFraction(positionMs, durationMs)
    fun progressPercent(): Int = (progressFraction() * 100f).roundToInt()
    fun positionLabel(): String = ResumePolicy.formatClock(positionMs)
    fun durationLabel(): String = ResumePolicy.formatClock(durationMs)
    fun remainingLabel(): String = ResumePolicy.formatClock((durationMs - positionMs).coerceAtLeast(0L))
    fun displayTitle(): String = title.trim().ifBlank { ResumePolicy.displayName(url) }
    fun summaryLabel(): String = ResumePolicy.summaryLabel(this)
}

/**
 * v0.9.3 최근 시청/이어보기 순수 정책.
 *
 * - 너무 앞(5초 미만)이거나 거의 끝(95% 이상)/남은 시간 10초 미만이면 이어보지 않는다.
 * - 같은 URL 은 최신 항목으로 합치고 최대 [MAX_ENTRIES] 개까지만 보관한다.
 */
object ResumePolicy {
    const val MAX_ENTRIES = 30
    const val MIN_RESUME_MS = 5_000L
    const val MIN_REMAINING_MS = 10_000L
    const val NEAR_END_FRACTION = 0.95f
    const val MIN_SAVE_POSITION_MS = 3_000L
    const val SAVE_STEP_MS = 5_000L

    fun normalizeUrl(url: String): String = url.trim()

    fun isValidUrl(url: String): Boolean {
        val u = normalizeUrl(url)
        return u.isNotEmpty() && (
            u.startsWith("http://") || u.startsWith("https://") ||
                u.startsWith("content://") || u.startsWith("file://")
            )
    }

    /** 0~1 진행률. 길이를 모르면 0. */
    fun progressFraction(positionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 0f
        return (positionMs.coerceAtLeast(0L).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    /** 저장된 위치에서 이어볼 가치가 있는지. */
    fun shouldResume(positionMs: Long, durationMs: Long): Boolean {
        if (positionMs < MIN_RESUME_MS) return false
        if (durationMs > 0L) {
            if (positionMs >= durationMs) return false
            if (positionMs >= (durationMs * NEAR_END_FRACTION).toLong()) return false
            if (durationMs - positionMs < MIN_REMAINING_MS) return false
        }
        return true
    }

    /** 실제로 ExoPlayer 에 넘길 시작 위치(ms). 이어볼 가치가 없으면 0. */
    fun resumePosition(positionMs: Long, durationMs: Long): Long =
        if (shouldResume(positionMs, durationMs)) positionMs else 0L

    /** 재생 중 위치를 저장할 가치가 있는지(너무 앞/끝 구간 제외). */
    fun shouldSave(positionMs: Long, durationMs: Long): Boolean {
        if (positionMs < MIN_SAVE_POSITION_MS) return false
        if (durationMs > 0L && positionMs >= (durationMs * NEAR_END_FRACTION).toLong()) return false
        return true
    }

    /** 위치 표시: "0:05", "12:34", "1:02:03". */
    fun formatClock(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(java.util.Locale.US, "%d:%02d", m, s)
    }

    /** URL 에서 표시용 이름 추출(파일명/호스트). */
    fun displayName(url: String): String {
        val u = normalizeUrl(url)
        if (u.isEmpty()) return "미디어"
        return try {
            val noQuery = u.substringBefore('?').substringBefore('#')
            val last = noQuery.substringAfterLast('/')
            if (last.isNotBlank()) last.take(60) else u.take(60)
        } catch (_: Exception) {
            u.take(60)
        }
    }

    /** 예: "이어보기 12:34 / 45:00 · 28%" */
    fun summaryLabel(entry: WatchEntry): String {
        val pct = (progressFraction(entry.positionMs, entry.durationMs) * 100f).roundToInt()
        return if (entry.durationMs > 0L) {
            "이어보기 ${formatClock(entry.positionMs)} / ${formatClock(entry.durationMs)} · $pct%"
        } else {
            "이어보기 ${formatClock(entry.positionMs)}"
        }
    }

    /** 최근 시청 목록에 항목을 추가/갱신한다(최신순, 중복 URL 병합, 상한 유지). */
    fun upsert(
        entries: List<WatchEntry>,
        entry: WatchEntry,
        max: Int = MAX_ENTRIES
    ): List<WatchEntry> {
        val url = normalizeUrl(entry.url)
        if (!isValidUrl(url)) return entries
        val cap = max.coerceAtLeast(1)
        val prev = entries.firstOrNull { normalizeUrl(it.url) == url }
        val merged = entry.copy(
            url = url,
            title = entry.title.trim().ifBlank { prev?.title?.trim().orEmpty() }.ifBlank { displayName(url) },
            positionMs = entry.positionMs.coerceAtLeast(0L),
            durationMs = entry.durationMs.coerceAtLeast(0L),
            updatedAt = entry.updatedAt.coerceAtLeast(prev?.updatedAt ?: 0L)
        )
        val out = ArrayList<WatchEntry>(entries.size + 1)
        out.add(merged)
        for (e in entries) {
            if (normalizeUrl(e.url) != url) out.add(e)
        }
        out.sortByDescending { it.updatedAt }
        return if (out.size > cap) out.subList(0, cap) else out
    }

    fun remove(entries: List<WatchEntry>, url: String): List<WatchEntry> {
        val target = normalizeUrl(url)
        return entries.filter { normalizeUrl(it.url) != target }
    }

    fun find(entries: List<WatchEntry>, url: String): WatchEntry? {
        val target = normalizeUrl(url)
        if (target.isEmpty()) return null
        return entries.firstOrNull { normalizeUrl(it.url) == target }
    }

    /** 이어보기 가능한 항목만(목록 UI 강조용). */
    fun resumable(entries: List<WatchEntry>): List<WatchEntry> =
        entries.filter { shouldResume(it.positionMs, it.durationMs) }
}

/** v0.9.3 최근 시청/이어보기 SharedPreferences 저장소 (JSON). */
object ResumePrefs {
    private const val PREFS = "splayer_resume"
    private const val KEY_RECENT = "recent"

    fun getAll(context: Context): List<WatchEntry> {
        val s = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RECENT, "[]") ?: "[]"
        return try {
            val arr = org.json.JSONArray(s)
            val out = ArrayList<WatchEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url", "")
                if (url.isBlank()) continue
                out.add(
                    WatchEntry(
                        url = url,
                        title = o.optString("title", ""),
                        positionMs = o.optLong("positionMs", 0L),
                        durationMs = o.optLong("durationMs", 0L),
                        updatedAt = o.optLong("updatedAt", 0L)
                    )
                )
            }
            out.sortedByDescending { it.updatedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveAll(context: Context, list: List<WatchEntry>) {
        try {
            val arr = org.json.JSONArray()
            list.forEach { e ->
                arr.put(
                    org.json.JSONObject().apply {
                        put("url", e.url)
                        put("title", e.title)
                        put("positionMs", e.positionMs)
                        put("durationMs", e.durationMs)
                        put("updatedAt", e.updatedAt)
                    }
                )
            }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_RECENT, arr.toString()).apply()
        } catch (t: Throwable) {
            LogBus.log("RESUME", "최근 시청 저장 실패: ${t.message}")
        }
    }

    fun upsert(context: Context, entry: WatchEntry): List<WatchEntry> {
        val next = ResumePolicy.upsert(getAll(context), entry)
        saveAll(context, next)
        return next
    }

    fun remove(context: Context, url: String): List<WatchEntry> {
        val next = ResumePolicy.remove(getAll(context), url)
        saveAll(context, next)
        return next
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_RECENT).apply()
    }

    fun find(context: Context, url: String): WatchEntry? = ResumePolicy.find(getAll(context), url)

    fun resumePosition(context: Context, url: String): Long {
        val e = find(context, url) ?: return 0L
        return ResumePolicy.resumePosition(e.positionMs, e.durationMs)
    }
}
