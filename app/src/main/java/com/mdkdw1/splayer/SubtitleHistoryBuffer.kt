package com.mdkdw1.splayer

/**
 * LiveBridge 스타일 "문맥 이어보기" 자막 히스토리 링버퍼.
 *
 * 확정(isFinal=true) 문장만 쌓아 두고, 새 문장이 확정되면 직전 확정 번역문을
 * 플로팅 자막창의 흐릿한 이전 문맥 줄로 보여줄 수 있게 한다.
 * 번역이 뚝뚝 끊겨 보이지 않도록 대화/뉴스 흐름을 이어 주는 용도.
 * 순수 Kotlin (Android 의존성 없음 → JVM 단위 테스트 대상).
 */
class SubtitleHistoryBuffer(private val capacity: Int = DEFAULT_CAPACITY) {

    init {
        require(capacity >= 1) { "capacity must be >= 1" }
    }

    private val buffer = ArrayDeque<String>()

    /** 현재 보관 중인 확정 문장 수 (<= capacity). */
    val size: Int get() = buffer.size

    /**
     * 확정 문장을 추가한다.
     * - 빈/공백 문장은 무시
     * - 직전 확정 문장과 같으면(공백 정규화 후) 중복으로 보고 무시
     * - capacity 를 넘으면 가장 오래된 문장부터 제거 (링버퍼)
     * @return 실제로 추가되었으면 true
     */
    fun push(text: String): Boolean {
        val norm = normalizeText(text)
        if (norm.isEmpty()) return false
        if (buffer.lastOrNull() == norm) return false
        buffer.addLast(norm)
        while (buffer.size > capacity) buffer.removeFirst()
        return true
    }

    /**
     * v0.9.6: 문맥 이어 번역으로 합쳐진 문장으로 직전 확정 문장을 교체한다.
     * 앞 발화와 이어 붙인 전체 문장이 새 확정 문장이 되므로 중복 줄이 쌓이지 않는다.
     * @return 실제로 교체/추가되었으면 true
     */
    fun replaceLast(text: String): Boolean {
        val norm = normalizeText(text)
        if (norm.isEmpty()) return false
        if (buffer.isEmpty()) {
            buffer.addLast(norm)
            return true
        }
        if (buffer.lastOrNull() == norm) return true
        buffer[buffer.size - 1] = norm
        return true
    }

    /** 가장 최근 확정 문장. */
    fun latest(): String? = buffer.lastOrNull()

    /** 직전 확정 문장 (이전 문맥 줄). 확정 문장이 2개 이상일 때만 존재. */
    fun previous(): String? = if (buffer.size >= 2) buffer[buffer.size - 2] else null

    /** 오래된 순 스냅샷. */
    fun snapshot(): List<String> = buffer.toList()

    /** 최근 n 개를 오래된 순으로. */
    fun last(n: Int): List<String> = if (n <= 0) emptyList() else buffer.takeLast(n)

    fun clear() = buffer.clear()

    /**
     * 현재 표시 중인 문장(확정/중간 인식)에 대해 위에 흐릿하게 보여줄 "직전 문맥" 문장을 계산한다.
     * - isFinal=true: 이 문장을 히스토리에 확정 추가한 뒤 그 직전 확정 문장을 반환.
     * - isFinal=false(중간 인식): 히스토리는 그대로 두고, 마지막 확정 문장이 현재 문장과 다르면 그 문장을 반환.
     */
    fun contextFor(text: String, isFinal: Boolean, replacesPrevious: Boolean = false): String? {
        val norm = normalizeText(text)
        if (norm.isEmpty()) return latest()
        if (isFinal) {
            if (replacesPrevious) replaceLast(norm) else push(norm)
        }
        return if (latest() == norm) previous() else latest()
    }

    companion object {
        const val DEFAULT_CAPACITY = 3

        /** 연속 공백/줄바꿈을 한 칸으로 접고 앞뒤 공백을 제거한다. */
        fun normalizeText(text: String): String = text.replace(WHITESPACE, " ").trim()

        private val WHITESPACE = Regex("\\s+")
    }
}
