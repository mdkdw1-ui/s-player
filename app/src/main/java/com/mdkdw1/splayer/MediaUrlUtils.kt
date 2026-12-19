package com.mdkdw1.splayer

/**
 * WebView 에서 감지한 미디어 스트림 URL(.m3u8 / .mp4 등) 판별 유틸.
 * 순수 Kotlin (JVM 단위 테스트 가능).
 */
object MediaUrlUtils {

    private val DIRECT_EXTENSIONS = listOf(
        "mp4", "m4v", "webm", "mkv", "mov", "m4a", "mp3", "ogg", "oga", "opus", "aac", "3gp"
    )

    private fun pathOf(url: String): String =
        url.substringBefore('#').substringBefore('?').lowercase()

    fun isHttpUrl(url: String): Boolean {
        val l = url.trim().lowercase()
        return l.startsWith("http://") || l.startsWith("https://")
    }

    fun isHlsUrl(url: String): Boolean = isHttpUrl(url) && pathOf(url).endsWith(".m3u8")

    fun isMediaStreamUrl(url: String): Boolean {
        if (!isHttpUrl(url)) return false
        val p = pathOf(url)
        if (p.endsWith(".m3u8")) return true
        return DIRECT_EXTENSIONS.any { p.endsWith(".$it") }
    }

    fun mediaExtension(url: String): String? {
        val p = pathOf(url)
        val ext = p.substringAfterLast('.', "")
        return ext.takeIf { it.isNotEmpty() && it.length in 2..5 && it.all { c -> c.isLetterOrDigit() } }
    }

    fun guessMime(url: String): String? = when (mediaExtension(url)) {
        "m3u8" -> "application/x-mpegURL"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "3gp" -> "video/3gpp"
        else -> null
    }

    /** URL 에서 사람이 읽기 쉬운 짧은 이름(파일명 또는 호스트+경로 끝). */
    fun displayName(url: String): String {
        val clean = url.substringBefore('#').substringBefore('?')
        val last = clean.trimEnd('/').substringAfterLast('/', "")
        if (last.isNotBlank()) return last
        return clean.substringAfter("://").take(60)
    }

    /** 직접 미디어 URL 을 NewPipe 추출 없이 앱 내 플레이어/STT 용도로 감쌀 때 사용. */
    fun directStreamResult(url: String): StreamResult = StreamResult(
        title = displayName(url),
        durationSec = 0L,
        thumbnailUrl = null,
        videoUrl = url,
        audioUrl = url,
        videoMimeType = guessMime(url),
        audioMimeType = guessMime(url),
        service = "direct"
    )
}
