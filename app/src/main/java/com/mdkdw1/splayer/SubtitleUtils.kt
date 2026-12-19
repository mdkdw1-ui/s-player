package com.mdkdw1.splayer

/**
 * 자막 파이프라인 전반에서 쓰는 순수(Android 비의존) 유틸.
 * JVM 단위 테스트에서 직접 검증한다.
 */
object SubtitleTextUtils {

    /** Whisper/사용자 입력 언어 코드를 2글자 ISO 코드로 정규화. 신뢰 불가 값은 "auto". */
    fun normalizeLang(lang: String): String = when (lang.trim().lowercase()) {
        "japanese", "ja", "jp" -> "ja"
        "korean", "ko", "kr" -> "ko"
        "english", "en" -> "en"
        "chinese", "zh", "cn" -> "zh"
        "spanish", "es" -> "es"
        "french", "fr" -> "fr"
        "german", "de" -> "de"
        "italian", "it" -> "it"
        "portuguese", "pt" -> "pt"
        "russian", "ru" -> "ru"
        // 신뢰할 수 없는 감지 → "auto" 취급
        "latin", "la", "unknown", "und", "" -> "auto"
        else -> lang.trim().lowercase().take(2)
    }

    /**
     * 번역에 사용할 원문 언어 결정.
     * 사용자가 명시한 언어가 최우선, 다음 자동 감지 언어, 둘 다 없으면 [default] (기본 "ja").
     */
    fun resolveSourceLang(userLang: String, detectedLang: String?, default: String = "ja"): String {
        val user = if (userLang != "auto") normalizeLang(userLang) else "auto"
        if (user != "auto") return user
        val detected = detectedLang?.let { normalizeLang(it) } ?: "auto"
        return if (detected != "auto") detected else default
    }

    /** 시작 시간 오름차순으로 세그먼트를 삽입한다. 이미 정렬된 트랙에 뒤에 붙는 경우 O(1). */
    fun insertSegmentSorted(
        track: List<SubtitlePipeline.Segment>,
        seg: SubtitlePipeline.Segment
    ): List<SubtitlePipeline.Segment> {
        if (track.isEmpty() || track.last().startMs <= seg.startMs) return track + seg
        var lo = 0
        var hi = track.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (track[mid].startMs <= seg.startMs) lo = mid + 1 else hi = mid
        }
        val out = ArrayList<SubtitlePipeline.Segment>(track.size + 1)
        out.addAll(track.subList(0, lo))
        out.add(seg)
        out.addAll(track.subList(lo, track.size))
        return out
    }

    /** " ||| " 구분자로 묶어 보낸 번역문을 분리한다. 공백 변형을 허용한다. */
    fun splitBySeparator(text: String): List<String> =
        text.split(Regex("\\s*\\|\\|\\|\\s*")).map { it.trim() }
}

/** SRT 타임스탬프 포맷/이동 유틸. */
object SrtUtils {

    private val TIME_LINE = Regex(
        "^(\\d{2}):(\\d{2}):(\\d{2}),(\\d{3}) --> (\\d{2}):(\\d{2}):(\\d{2}),(\\d{3})$"
    )

    fun formatTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0)
        val h = safe / 3_600_000
        val m = (safe % 3_600_000) / 60_000
        val s = (safe % 60_000) / 1000
        val msec = safe % 1000
        return "%02d:%02d:%02d,%03d".format(h, m, s, msec)
    }

    /** SRT 전체 텍스트의 타임스탬프를 [offsetMs] 만큼 이동한다. 0 미만은 0으로 고정. */
    fun shiftSrtText(text: String, offsetMs: Long): String {
        val lines = text.split("\n")
        val out = ArrayList<String>(lines.size)
        for (raw in lines) {
            val line = raw.trimEnd('\r')
            val m = TIME_LINE.matchEntire(line)
            if (m != null) {
                val g = m.groupValues
                val startMs = g[1].toLong() * 3600000 + g[2].toLong() * 60000 + g[3].toLong() * 1000 + g[4].toLong()
                val endMs = g[5].toLong() * 3600000 + g[6].toLong() * 60000 + g[7].toLong() * 1000 + g[8].toLong()
                val newStart = (startMs + offsetMs).coerceAtLeast(0)
                val newEnd = (endMs + offsetMs).coerceAtLeast(0)
                out.add(formatTime(newStart) + " --> " + formatTime(newEnd))
            } else {
                out.add(line)
            }
        }
        return out.joinToString("\n")
    }
}

/** WAV 헤더 파서 (RIFF 청크를 순회해 fmt/data 를 찾는다). 44바이트 고정 가정을 없앤다. */
object WavHeader {

    data class Info(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
        val dataOffset: Long,
        val dataSize: Long
    ) {
        val bytesPerSecond: Int
            get() = sampleRate * channels * bitsPerSample / 8
    }

    /**
     * @param readAt(offset, buf, bufOffset, len) -> 읽은 바이트 수 (RandomAccessFile 용 어댑터)
     * @return 형식이 유효하지 않으면 null
     */
    fun parse(
        fileLength: Long,
        readAt: (Long, ByteArray, Int, Int) -> Int
    ): Info? {
        if (fileLength < 44) return null
        val riff = ByteArray(12)
        if (readAt(0, riff, 0, 12) != 12) return null
        if (String(riff, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(riff, 8, 4, Charsets.US_ASCII) != "WAVE") return null

        var sampleRate = 0
        var channels = 0
        var bits = 0
        var fmtFound = false
        var pos = 12L

        while (pos + 8 <= fileLength) {
            val head = ByteArray(8)
            if (readAt(pos, head, 0, 8) != 8) break
            val id = String(head, 0, 4, Charsets.US_ASCII)
            val size = readIntLE(head, 4).toLong() and 0xFFFFFFFFL
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    if (size < 16 || body + 16 > fileLength) return null
                    val fmt = ByteArray(16)
                    if (readAt(body, fmt, 0, 16) != 16) return null
                    val audioFormat = readShortLE(fmt, 0)
                    channels = readShortLE(fmt, 2)
                    sampleRate = readIntLE(fmt, 4)
                    bits = readShortLE(fmt, 14)
                    if (audioFormat != 1) return null   // PCM 만 지원
                    fmtFound = true
                }
                "data" -> {
                    if (!fmtFound || channels <= 0 || sampleRate <= 0 || bits <= 0) return null
                    val available = minOf(size, fileLength - body)
                    if (available <= 0) return null
                    return Info(sampleRate, channels, bits, body, available)
                }
            }
            val next = body + size + (size and 1L)
            if (next <= pos) break
            pos = next
        }
        return null
    }

    fun readIntLE(arr: ByteArray, offset: Int): Int =
        (arr[offset].toInt() and 0xFF) or
            ((arr[offset + 1].toInt() and 0xFF) shl 8) or
            ((arr[offset + 2].toInt() and 0xFF) shl 16) or
            ((arr[offset + 3].toInt() and 0xFF) shl 24)

    fun readShortLE(arr: ByteArray, offset: Int): Int =
        (arr[offset].toInt() and 0xFF) or ((arr[offset + 1].toInt() and 0xFF) shl 8)
}

/** Groq word-level 타임스탬프를 자막 세그먼트로 묶는 순수 로직. */
object GroqParser {

    data class TimedWord(val start: Double, val end: Double, val text: String)
    data class TimedText(val startMs: Long, val endMs: Long, val text: String)

    /**
     * @param allowedRanges 환각 필터를 통과한 세그먼트 구간(초). null 이면 필터 없음.
     *                      비어 있으면 모두 환각으로 보고 빈 결과를 반환한다.
     */
    fun groupWords(
        words: List<TimedWord>,
        offsetMs: Long = 0L,
        allowedRanges: List<Pair<Double, Double>>? = null,
        gapThresholdSec: Double = 0.4,
        maxDurationSec: Double = 6.0
    ): List<TimedText> {
        if (words.isEmpty()) return emptyList()
        val sorted = words.sortedBy { it.start }
        val filtered = if (allowedRanges == null) sorted else sorted.filter { w ->
            val mid = (w.start + w.end) / 2.0
            allowedRanges.any { mid >= it.first - 1e-3 && mid <= it.second + 1e-3 }
        }
        if (filtered.isEmpty()) return emptyList()

        val out = mutableListOf<TimedText>()
        var curStart = filtered[0].start
        var curEnd = filtered[0].end
        val curText = StringBuilder(filtered[0].text)

        fun flush() {
            val txt = curText.toString().trim()
            if (txt.isNotEmpty()) {
                val startMs = (curStart * 1000).toLong() + offsetMs
                val endMs = (curEnd * 1000).toLong() + offsetMs
                out.add(TimedText(startMs, endMs, txt))
            }
        }

        for (i in 1 until filtered.size) {
            val w = filtered[i]
            val gap = w.start - curEnd
            val duration = curEnd - curStart
            if (gap > gapThresholdSec || duration > maxDurationSec) {
                flush()
                curStart = w.start
                curEnd = w.end
                curText.clear()
                curText.append(w.text)
            } else {
                curEnd = w.end
                curText.append(w.text)
            }
        }
        flush()
        return out
    }
}
