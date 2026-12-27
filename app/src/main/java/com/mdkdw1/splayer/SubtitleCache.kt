package com.mdkdw1.splayer

import android.content.Context
import android.util.Log
import com.mdkdw1.splayer.audio.AudioPaths
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

object SubtitleCache {

    private const val TAG = "SubtitleCache"

    fun cacheDir(context: Context): File =
        File(AudioPaths.subtitleDir(context), "cache").apply { mkdirs() }

    fun normalize(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        val ytId = extractYouTubeId(trimmed)
        if (ytId != null) return "yt:$ytId"
        return trimmed
    }

    private fun extractYouTubeId(url: String): String? {
        return try {
            val uri = android.net.Uri.parse(url)
            val host = uri.host?.lowercase() ?: return null
            when {
                host.contains("youtu.be") -> {
                    uri.pathSegments.firstOrNull()?.takeIf { it.length == 11 }
                }
                host.contains("youtube.com") -> {
                    val v = uri.getQueryParameter("v")
                    if (v != null && v.length == 11) v
                    else {
                        val segs = uri.pathSegments
                        when {
                            segs.size >= 2 && (segs[0] == "shorts" || segs[0] == "embed" || segs[0] == "v") -> segs[1]
                            else -> null
                        }
                    }
                }
                else -> null
            }
        } catch (e: Exception) { null }
    }

    fun hashKey(input: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val bytes = md.digest(input.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }.take(16)
    }

    fun srtFile(context: Context, sourceKey: String, targetLang: String): File =
        File(cacheDir(context), "${hashKey(normalize(sourceKey))}_$targetLang.srt")

    fun metaFile(context: Context, sourceKey: String, targetLang: String): File =
        File(cacheDir(context), "${hashKey(normalize(sourceKey))}_$targetLang.meta.json")

    fun exists(context: Context, sourceKey: String, targetLang: String): Boolean {
        val f = srtFile(context, sourceKey, targetLang)
        val e = f.exists() && f.length() > 50
        if (e) Log.i(TAG, "캐시 히트: ${f.name} (${f.length()} bytes)")
        return e
    }

    fun read(context: Context, sourceKey: String, targetLang: String): String? {
        val f = srtFile(context, sourceKey, targetLang)
        if (!f.exists()) return null
        return try { f.readText() } catch (e: Exception) { null }
    }

    fun write(context: Context, sourceKey: String, targetLang: String, content: String): File {
        val f = srtFile(context, sourceKey, targetLang)
        f.parentFile?.mkdirs()
        try {
            // 원자적 쓰기: 임시 파일에 쓴 뒤 교체해 중간 크래시로 깨진 캐시가 남지 않게 한다.
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(content)
            if (!tmp.renameTo(f)) {
                f.writeText(content)
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "캐시 저장 실패: ${e.message}")
        }
        Log.i(TAG, "캐시 저장: ${f.name} (${content.length} bytes)")
        return f
    }

    // ===== 스트림 메타데이터 캐시 (캐시 히트 시 재생 URL 복원용) =====
    fun writeMeta(context: Context, sourceKey: String, targetLang: String, info: StreamResult) {
        try {
            val f = metaFile(context, sourceKey, targetLang)
            val o = JSONObject()
                .put("title", info.title)
                .put("durationSec", info.durationSec)
                .put("thumbnailUrl", info.thumbnailUrl)
                .put("videoUrl", info.videoUrl)
                .put("audioUrl", info.audioUrl)
                .put("videoMimeType", info.videoMimeType)
                .put("audioMimeType", info.audioMimeType)
                .put("service", info.service)
            f.writeText(o.toString())
        } catch (e: Exception) {
            Log.w(TAG, "메타 저장 실패: ${e.message}")
        }
    }

    fun readMeta(context: Context, sourceKey: String, targetLang: String): StreamResult? {
        val f = metaFile(context, sourceKey, targetLang)
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            StreamResult(
                title = o.optString("title", ""),
                durationSec = o.optLong("durationSec", 0L),
                thumbnailUrl = o.optString("thumbnailUrl", "").ifBlank { null },
                videoUrl = o.optString("videoUrl", "").ifBlank { null },
                audioUrl = o.optString("audioUrl", "").ifBlank { null },
                videoMimeType = o.optString("videoMimeType", "").ifBlank { null },
                audioMimeType = o.optString("audioMimeType", "").ifBlank { null },
                service = o.optString("service", "")
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * SRT 파싱. 예외가 나도 절대 크래시하지 않도록 방어.
     */
    fun parseSrt(srt: String): List<SubtitlePipeline.Segment> {
        val out = mutableListOf<SubtitlePipeline.Segment>()
        try {
            val blocks = srt.replace("\r\n", "\n").replace('\r', '\n').split(Regex("\\n\\s*\\n"))
            for (block in blocks) {
                try {
                    val lines = block.trim().split('\n')
                    if (lines.size < 3) continue

                    // 시간 라인 찾기 (index 1 이 아닐 수도 있음)
                    val timeLine = lines.firstOrNull { it.contains("-->") } ?: continue
                    val m = Regex("(\\d{2}):(\\d{2}):(\\d{2}),(\\d{3})\\s*-->\\s*(\\d{2}):(\\d{2}):(\\d{2}),(\\d{3})")
                        .find(timeLine) ?: continue

                    val g = m.groupValues
                    val startMs = g[1].toLong() * 3600000 + g[2].toLong() * 60000 + g[3].toLong() * 1000 + g[4].toLong()
                    val endMs = g[5].toLong() * 3600000 + g[6].toLong() * 60000 + g[7].toLong() * 1000 + g[8].toLong()

                    // 시간 라인 이후 텍스트만
                    val timeIdx = lines.indexOf(timeLine)
                    val text = lines.drop(timeIdx + 1).joinToString(" ") { it.trim() }.trim()
                    if (text.isEmpty()) continue

                    out.add(SubtitlePipeline.Segment(startMs, endMs, "", text))
                } catch (e: Exception) {
                    Log.w(TAG, "블록 파싱 실패 (skip): ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "SRT 파싱 실패", e)
        }
        return out
    }

    fun listAll(context: Context): List<File> =
        cacheDir(context).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".srt") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    @Suppress("UNUSED_PARAMETER")
    fun delete(context: Context, file: File): Boolean {
        // 대응하는 meta 파일도 함께 삭제
        val meta = File(file.parentFile, file.name.removeSuffix(".srt") + ".meta.json")
        if (meta.exists()) meta.delete()
        return file.delete()
    }

    fun clearAll(context: Context) {
        cacheDir(context).listFiles()?.forEach { it.delete() }
    }
}
