package com.mdkdw1.splayer

/**
 * WebView 에서 감지한 미디어 스트림 URL(.m3u8 / .mpd / .mp4 등) 판별 유틸.
 * 순수 Kotlin (JVM 단위 테스트 가능).
 *
 * v0.9.0: CNN 등 DASH/CMAF 분리 스트림(비디오 전용 `v5.mp4` + 오디오 전용 `a1.mp4`)을
 * 자동으로 분류·페어링하기 위한 역할 판별 헬퍼를 포함한다.
 */
object MediaUrlUtils {

    /** 스트림 역할. */
    enum class MediaStreamRole {
        /** 통합 매니페스트(.m3u8 / .mpd) — 비디오+오디오 포함, 최우선. */
        MANIFEST,
        /** 비디오(또는 일반) 스트림 — `/v/`, `v5.mp4`, 일반 `.mp4` 등. */
        VIDEO,
        /** 오디오 전용 스트림 — `/a/`, `a1.mp4`, `audio`, `.m4a`, `.aac`, `.mp3` 등. */
        AUDIO,
        /** 미디어 스트림이 아님. */
        UNKNOWN
    }

    /**
     * URL 판별 결과.
     * [url] 은 재생에 그대로 쓰는 원본(정규화 전) URL 이고,
     * [normalizedUrl] 은 중복 비교·역할 판별용(쿼리스트링/프래그먼트 제거) URL 이다.
     */
    data class MediaStreamInfo(
        val role: MediaStreamRole,
        val url: String,
        val normalizedUrl: String,
        val isLoop: Boolean = false,
        val priority: Int = 0,
        val groupKey: String? = null
    ) {
        val isMedia: Boolean get() = role != MediaStreamRole.UNKNOWN
        val isManifest: Boolean get() = role == MediaStreamRole.MANIFEST
        val isAudioOnly: Boolean get() = role == MediaStreamRole.AUDIO
        val isVideo: Boolean get() = role == MediaStreamRole.VIDEO
    }

    /**
     * 현재 페이지에서 감지된 스트림 선택 상태.
     * [videoUrl] 은 통합 매니페스트 또는 비디오 스트림, [audioUrl] 은 분리 오디오 스트림이다.
     */
    data class StreamSelection(
        val videoUrl: String? = null,
        val audioUrl: String? = null
    ) {
        /** ExoPlayer 에서 MergingMediaSource 로 합칠 오디오 URL (페어링 불가 시 null). */
        val pairedAudioUrl: String? get() = pairAudioUrl(videoUrl, audioUrl)
    }

    const val PRIORITY_MANIFEST = 100
    const val PRIORITY_VIDEO = 50
    const val PRIORITY_AUDIO = 40
    const val PRIORITY_LOOP = 10
    const val PRIORITY_UNKNOWN = 0

    private val DIRECT_EXTENSIONS = listOf(
        "mp4", "m4v", "webm", "mkv", "mov", "m4a", "mp3", "ogg", "oga", "opus", "aac", "wav", "flac", "3gp"
    )

    private val MANIFEST_EXTENSIONS = listOf("m3u8", "mpd")

    private val AUDIO_EXTENSIONS = listOf(
        "m4a", "mp3", "aac", "ogg", "oga", "opus", "wav", "flac"
    )

    private val NUMBERED_AUDIO_FILE = Regex("^a\\d+\\.[a-z0-9]+$")
    private val NUMBERED_VIDEO_FILE = Regex("^v\\d+\\.[a-z0-9]+$")

    /**
     * CNN 등 분리 스트림 그룹 키 추출.
     * 예: `https://cf.../global/b1936d96-.../a/1_17c4c7/a1.mp4` 와
     *     `https://cf.../global/b1936d96-.../v/1_a4050c/v5.mp4` 는
     *     같은 `https://cf.../global/b1936d96-...` 그룹이 된다.
     * 분리 패턴이 아니면 null.
     */
    private val SPLIT_GROUP_REGEX =
        Regex("(?i)^(https?://[^/]+/.+?)/(?:a|v)/[^/]+(?:/[^/]+)?$")

    private fun pathOf(url: String): String =
        url.substringBefore('#').substringBefore('?').lowercase()

    /** 재생용 원본 URL (앞뒤 공백만 제거). */
    fun playbackUrl(url: String): String = url.trim()

    /**
     * 중복 비교·역할 판별용 정규화 URL: 프래그먼트(#...)와 쿼리스트링(?CMCD=... 등)을 제거한다.
     * 재생에는 [playbackUrl] 의 원본 URL 을 그대로 사용한다(서명/토큰 쿼리 보존).
     */
    fun normalizeUrl(url: String): String {
        val t = url.trim()
        val noFragment = t.substringBefore('#')
        return noFragment.substringBefore('?')
    }

    fun isHttpUrl(url: String): Boolean {
        val l = url.trim().lowercase()
        return l.startsWith("http://") || l.startsWith("https://")
    }

    /** URL 의 스킴(소문자). 스킴이 없으면 null. (순수 Kotlin — android.net.Uri 불필요) */
    fun playbackScheme(url: String?): String? {
        val t = url?.trim().orEmpty()
        if (t.isEmpty()) return null
        val idx = t.indexOf("://")
        if (idx <= 0) return null
        val scheme = t.substring(0, idx).lowercase()
        if (!scheme.first().isLetter()) return null
        if (!scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null
        return scheme
    }

    private val PLAYBACK_SCHEMES = setOf("http", "https", "file", "content")

    /**
     * v0.9.1: ExoPlayer 에 넘겨도 되는 재생 URL 인지 검사한다.
     * 빈 문자열·공백·스킴 없음·지원하지 않는 스킴·호스트 없는 http(s) URL 을 걸러
     * `MediaItem.Builder().setUri` / `DefaultMediaSourceFactory` 에서의 크래시를 막는다.
     */
    fun isValidPlaybackUrl(url: String?): Boolean {
        val t = url?.trim().orEmpty()
        if (t.isEmpty()) return false
        if (t.any { it.isWhitespace() || it.isISOControl() }) return false
        val scheme = playbackScheme(t) ?: return false
        if (scheme !in PLAYBACK_SCHEMES) return false
        val rest = t.substring(scheme.length + 3)
        if (rest.isBlank()) return false
        if (scheme == "http" || scheme == "https") {
            // authority(호스트)가 비어 있으면 안 된다. 예: "https:///v.mp4", "https://"
            val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
            val host = authority.substringAfterLast('@')
            if (host.isBlank() || host.startsWith(":")) return false
            return true
        }
        // file:///... , content://...
        return true
    }

    fun isHlsUrl(url: String): Boolean = isHttpUrl(url) && pathOf(url).endsWith(".m3u8")

    /** v0.9.2: DASH 매니페스트(.mpd) URL 여부. 쿼리스트링(?manifest=…, ?CMCD=…)과 프래그먼트는 무시한다. */
    fun isDashUrl(url: String?): Boolean {
        val t = url?.trim().orEmpty()
        return isHttpUrl(t) && pathOf(t).endsWith(".mpd")
    }

    /**
     * v0.9.2: ExoPlayer MediaItem 에 넘길 MIME 힌트.
     * DASH(.mpd) URL 은 `application/dash+xml` 을 명시해 확장자·쿼리스트링과 무관하게
     * DefaultMediaSourceFactory 가 DashMediaSource 로 라우팅하게 한다. 그 외는 null(확장자 추론).
     */
    fun playbackMimeHint(url: String?): String? = if (isDashUrl(url)) "application/dash+xml" else null

    /** 통합 매니페스트(.m3u8 / .mpd) 여부. */
    fun isManifestUrl(url: String): Boolean {
        if (!isHttpUrl(url)) return false
        val p = pathOf(url)
        return MANIFEST_EXTENSIONS.any { p.endsWith(".$it") }
    }

    fun isMediaStreamUrl(url: String): Boolean {
        if (!isHttpUrl(url)) return false
        val p = pathOf(url)
        if (MANIFEST_EXTENSIONS.any { p.endsWith(".$it") }) return true
        return DIRECT_EXTENSIONS.any { p.endsWith(".$it") }
    }

    fun mediaExtension(url: String): String? {
        val p = pathOf(url)
        val ext = p.substringAfterLast('.', "")
        return ext.takeIf { it.isNotEmpty() && it.length in 2..5 && it.all { c -> c.isLetterOrDigit() } }
    }

    fun guessMime(url: String): String? = when (mediaExtension(url)) {
        "m3u8" -> "application/x-mpegURL"
        "mpd" -> "application/dash+xml"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "ogg", "oga", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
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

    /** 배경 루프 영상(loops/, loop_*.mp4, background_loop.mp4 등) 여부. */
    fun isLoopUrl(url: String): Boolean {
        val path = pathOf(url)
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.any { it == "loop" || it == "loops" }) return true
        val file = segments.lastOrNull() ?: return false
        return file.contains("loop")
    }

    /** 분리 스트림 그룹 키. 분리 패턴(/a/<토큰>/..., /v/<토큰>/...)이 아니면 null. */
    fun mediaGroupKey(url: String): String? {
        if (!isHttpUrl(url)) return null
        val normalized = normalizeUrl(url)
        val m = SPLIT_GROUP_REGEX.matchEntire(normalized) ?: return null
        return m.groupValues[1].lowercase()
    }

    /**
     * 스트림 URL 의 역할을 판별한다.
     * - `.m3u8` / `.mpd` → MANIFEST (최우선)
     * - `/a/`, `a1.mp4`, `audio`, `.m4a`, `.aac`, `.mp3` 등 → AUDIO
     * - `/v/`, `v5.mp4`, `v7.mp4`, 일반 `.mp4` 등 → VIDEO
     * - 그 외 → UNKNOWN
     */
    fun classifyStream(url: String): MediaStreamInfo {
        val raw = url.trim()
        val normalized = normalizeUrl(raw)
        if (!isHttpUrl(raw)) {
            return MediaStreamInfo(MediaStreamRole.UNKNOWN, raw, normalized, priority = PRIORITY_UNKNOWN)
        }
        val path = pathOf(normalized)
        val ext = mediaExtension(normalized)
        val segments = path.split('/').filter { it.isNotEmpty() }
        val file = segments.lastOrNull() ?: ""

        if (ext == "m3u8" || ext == "mpd") {
            return MediaStreamInfo(
                role = MediaStreamRole.MANIFEST,
                url = raw,
                normalizedUrl = normalized,
                isLoop = false,
                priority = PRIORITY_MANIFEST,
                groupKey = null
            )
        }
        if (ext == null || ext !in DIRECT_EXTENSIONS) {
            return MediaStreamInfo(MediaStreamRole.UNKNOWN, raw, normalized, priority = PRIORITY_UNKNOWN)
        }

        val loop = isLoopUrl(normalized)
        val groupKey = mediaGroupKey(normalized)

        // 오디오 확장자는 즉시 오디오 전용.
        if (ext in AUDIO_EXTENSIONS) {
            return MediaStreamInfo(
                role = MediaStreamRole.AUDIO,
                url = raw,
                normalizedUrl = normalized,
                isLoop = false,
                priority = PRIORITY_AUDIO,
                groupKey = groupKey
            )
        }

        val hasVDir = path.contains("/v/") || path.contains("/video/") || path.contains("/videos/")
        val hasADir = path.contains("/a/") || path.contains("/audio/") || path.contains("/audios/")
        val looksVideoFile = NUMBERED_VIDEO_FILE.matches(file) ||
            file.startsWith("video") || file.startsWith("vid_") || file.startsWith("vid-") ||
            file.contains("_video") || file.contains("-video")
        val looksAudioFile = NUMBERED_AUDIO_FILE.matches(file) ||
            file.startsWith("audio") || file.startsWith("aud_") || file.startsWith("aud-") ||
            file.contains("_audio") || file.contains("-audio")

        val looksAudio = hasADir && !hasVDir || looksAudioFile
        val looksVideo = hasVDir || looksVideoFile

        if (looksAudio && !looksVideo) {
            return MediaStreamInfo(
                role = MediaStreamRole.AUDIO,
                url = raw,
                normalizedUrl = normalized,
                isLoop = false,
                priority = PRIORITY_AUDIO,
                groupKey = groupKey
            )
        }
        // 비디오(또는 일반 직접 스트림).
        return MediaStreamInfo(
            role = MediaStreamRole.VIDEO,
            url = raw,
            normalizedUrl = normalized,
            isLoop = loop,
            priority = if (loop) PRIORITY_LOOP else PRIORITY_VIDEO,
            groupKey = groupKey
        )
    }

    /** 두 스트림의 그룹이 호환되는지. 그룹 키가 없는 쪽이 있으면 호환으로 본다. */
    fun isCompatibleGroup(a: MediaStreamInfo, b: MediaStreamInfo): Boolean {
        val ga = a.groupKey ?: return true
        val gb = b.groupKey ?: return true
        return ga == gb
    }

    /**
     * 새로 감지된 URL 을 반영한 선택 상태를 돌려준다 (순수 상태 전이).
     * - `.m3u8`/`.mpd` 매니페스트는 최우선이며, 한번 선택되면 다른 스트림으로 덮이지 않는다(분리 오디오도 정리).
     * - 오디오 전용은 `audioUrl` 슬롯에 보관하고 비디오 슬롯을 건드리지 않는다.
     * - `loops/` 루프 영상은 본편 비디오가 이미 있으면 무시한다(낮은 우선순위).
     * - 같은 URL(쿼리만 다른 경우 포함)은 원본 URL 을 유지해 불필요한 재로드를 막는다.
     */
    fun selectionAfterDetection(current: StreamSelection, incomingRaw: String): StreamSelection {
        val incoming = classifyStream(incomingRaw)
        if (!incoming.isMedia) return current
        val curVideoInfo = current.videoUrl?.let { classifyStream(it) }

        // 이미 통합 매니페스트가 선택돼 있으면 다른 스트림은 무시한다(매니페스트가 오디오·비디오 모두 포함).
        if (curVideoInfo?.isManifest == true) return current

        return when (incoming.role) {
            MediaStreamRole.MANIFEST ->
                StreamSelection(videoUrl = incoming.url, audioUrl = null)

            MediaStreamRole.AUDIO -> {
                // v0.9.1: 이미 다른 그룹의 비디오가 선택돼 있으면 그 그룹과 호환되지 않는 오디오는 버린다.
                // (다중 스레드 감지 순서가 뒤바뀔 때 비디오 · 다른 그룹 오디오가 섞이는 것을 막는다.)
                if (curVideoInfo != null && curVideoInfo.isVideo &&
                    !curVideoInfo.isLoop && !isCompatibleGroup(curVideoInfo, incoming)
                ) {
                    return current
                }
                // 같은 URL(쿼리 제외)이 이미 오디오 슬롯에 있으면 기존 원본 유지.
                val curAudioInfo = current.audioUrl?.let { classifyStream(it) }
                if (curAudioInfo != null && curAudioInfo.normalizedUrl == incoming.normalizedUrl) {
                    current
                } else {
                    current.copy(audioUrl = incoming.url)
                }
            }

            MediaStreamRole.VIDEO -> {
                // 같은 스트림(쿼리스트링만 다름)이면 기존 URL 유지.
                if (curVideoInfo != null && curVideoInfo.normalizedUrl == incoming.normalizedUrl &&
                    curVideoInfo.isLoop == incoming.isLoop
                ) {
                    return current
                }
                // 루프 영상은 본편 비디오가 이미 있으면 후순위로 밀린다.
                if (incoming.isLoop && curVideoInfo != null && !curVideoInfo.isLoop) {
                    return current
                }
                // 비디오 그룹이 바뀌면 다른 그룹의 분리 오디오는 버린다.
                val keptAudio = current.audioUrl?.takeIf { a ->
                    isCompatibleGroup(incoming, classifyStream(a))
                }
                StreamSelection(videoUrl = incoming.url, audioUrl = keptAudio)
            }

            MediaStreamRole.UNKNOWN -> current
        }
    }

    /**
     * 비디오 URL 과 분리 오디오 URL 을 MergingMediaSource 로 합쳐도 되는지 판단해
     * 합칠 오디오 URL 을 돌려준다. 다음이면 null:
     * - 어느 한쪽이 비어 있음
     * - 비디오가 통합 매니페스트(.m3u8/.mpd) (이미 오디오 포함)
     * - 오디오가 오디오 역할이 아님
     * - 쿼리 제외 정규화 URL 이 같음 (같은 스트림을 두 번 합치지 않음)
     * - 분리 그룹 키가 서로 다른 그룹
     */
    fun pairAudioUrl(videoUrl: String?, audioUrl: String?): String? {
        if (videoUrl.isNullOrBlank() || audioUrl.isNullOrBlank()) return null
        val v = classifyStream(videoUrl)
        val a = classifyStream(audioUrl)
        if (v.role == MediaStreamRole.MANIFEST) return null
        if (a.role != MediaStreamRole.AUDIO) return null
        if (v.normalizedUrl == a.normalizedUrl) return null
        if (!isCompatibleGroup(v, a)) return null
        return audioUrl.trim()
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
