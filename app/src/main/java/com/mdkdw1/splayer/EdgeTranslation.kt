package com.mdkdw1.splayer

/**
 * v0.9.9: 마이크로소프트 Edge 무료 번역(키 없음) 요청·응답 규칙 — 순수 Kotlin(JVM 단위 테스트 대상).
 *
 * - 요청: `POST https://edge.microsoft.com/translate/translatetext?from=ja&to=ko`
 *   본문은 번역할 문자열의 JSON 배열: `["첫 줄","둘째 줄"]`
 *   `from` 을 생략하면 자동 감지(`from=auto` 는 400).
 * - 응답: 입력과 같은 순서의 배열: `[{"translations":[{"text":"..."}]}]`
 * - 브라우저 User-Agent 가 없으면 400 `Client Browser Version not supported`.
 *
 * (같은 사용자 mdkdw1-ui 의 test02 앱에서 검증된 프로토콜을 s-player 실시간 자막용으로 옮겼다.)
 */
object EdgeTranslation {

    const val DEFAULT_ENDPOINT = "https://edge.microsoft.com/translate/translatetext"

    /** 이 헤더가 없으면 400. */
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36 Edg/141.0.0.0"

    /** 한 번에 묶는 최대 원문 글자 수(실시간 자막은 보통 한 줄이므로 1건 단위로 쓴다). */
    const val MAX_CHARS_PER_REQUEST = 2_000

    /** 앱 언어 코드 → Edge 언어 코드 (정책 위임). */
    fun code(lang: String): String = EdgeTranslationPolicy.code(lang)

    fun buildUrl(endpoint: String, source: String, target: String): String {
        val raw = endpoint.trim().ifBlank { DEFAULT_ENDPOINT }
        val base = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
        val params = ArrayList<String>(2)
        val from = EdgeTranslationPolicy.fromParam(source)
        // from=auto 는 400 이므로 자동일 때는 파라미터를 뺀다.
        if (from.isNotEmpty()) params.add("from=$from")
        val to = EdgeTranslationPolicy.toParam(target)
        params.add("to=$to")
        val separator = if (base.contains('?')) '&' else '?'
        return base + separator + params.joinToString("&")
    }

    /** 문자열 목록을 JSON 배열 본문으로 만든다. */
    fun buildBody(texts: List<String>): String {
        val out = StringBuilder()
        out.append('[')
        texts.forEachIndexed { index, text ->
            if (index > 0) out.append(',')
            out.append(quote(text))
        }
        out.append(']')
        return out.toString()
    }

    /**
     * 응답 본문을 입력 개수에 맞춰 펼친다. 순서는 입력과 같고,
     * 비었거나 해석할 수 없는 자리는 null 로 남겨 호출 쪽이 다음 엔진으로 넘어가게 한다.
     */
    fun parseResponse(body: String?, expected: Int): List<String?> {
        val out = ArrayList<String?>(expected.coerceAtLeast(0))
        for (index in 0 until expected.coerceAtLeast(0)) out.add(null)
        if (expected <= 0) return out
        val root = parseJson(body) as? List<*> ?: return out
        val limit = minOf(expected, root.size)
        for (index in 0 until limit) {
            val item = root[index] as? Map<*, *> ?: continue
            val translations = item["translations"] as? List<*> ?: continue
            val first = translations.firstOrNull() as? Map<*, *> ?: continue
            val text = (first["text"] as? String)?.trim()
            if (!text.isNullOrEmpty()) out[index] = text
        }
        return out
    }

    /** JSON 문자열 하나를 따옴표까지 붙여 돌려준다. */
    fun quote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (ch.code < 0x20) {
                    val hex = Integer.toHexString(ch.code)
                    out.append("\\u").append("0".repeat(4 - hex.length)).append(hex)
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
        return out.toString()
    }

    // ===== 최소 JSON 파서 (응답 해석용, Android 비의존) =====

    private fun parseJson(text: String?): Any? {
        val body = text?.trim().orEmpty()
        if (body.isEmpty()) return null
        return runCatching {
            val parser = Parser(body)
            val value = parser.parseValue()
            parser.skipSpace()
            value
        }.getOrNull()
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun skipSpace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseValue(): Any? {
            skipSpace()
            if (pos >= src.length) return null
            return when (val ch = src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                else -> if (ch == '-' || ch.isDigit()) parseNumber() else null
            }
        }

        private fun parseObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            pos++ // {
            skipSpace()
            if (peek() == '}') { pos++; return map }
            while (pos < src.length) {
                skipSpace()
                if (peek() != '"') break
                val key = parseString() ?: break
                skipSpace()
                if (peek() != ':') break
                pos++
                map[key] = parseValue()
                skipSpace()
                val ch = peek()
                if (ch == ',') { pos++; continue }
                if (ch == '}') { pos++; break }
                break
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            val list = ArrayList<Any?>()
            pos++ // [
            skipSpace()
            if (peek() == ']') { pos++; return list }
            while (pos < src.length) {
                list.add(parseValue())
                skipSpace()
                val ch = peek()
                if (ch == ',') { pos++; continue }
                if (ch == ']') { pos++; break }
                break
            }
            return list
        }

        private fun parseString(): String? {
            if (peek() != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) return null
                        val esc = src[pos++]
                        when (esc) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) return null
                                val hex = src.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return null
        }

        private fun parseNumber(): Any? {
            val start = pos
            while (pos < src.length && (src[pos].isDigit() || src[pos] in "-+.eE")) pos++
            return src.substring(start, pos).toDoubleOrNull()
        }

        private fun expect(word: String) {
            if (src.startsWith(word, pos)) pos += word.length
        }

        private fun peek(): Char = if (pos < src.length) src[pos] else '\u0000'
    }
}
