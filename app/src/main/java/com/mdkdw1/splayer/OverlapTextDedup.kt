package com.mdkdw1.splayer

/**
 * v0.8.9: 0.3초 오버랩으로 인접 청크가 같은 말머리를 두 번 인식했을 때 중복을 제거한다.
 *
 * - 공백이 있는 언어(영/한/중 등)는 단어 토큰 단위로, 공백이 없는 문장(일본어 등)은
 *   문자 단위로 직전 텍스트의 접미사와 현재 텍스트의 접두사가 겹치는 최대 길이를 찾아 자른다.
 * - 겹친 부분이 없으면 현재 텍스트를 그대로 돌려준다.
 * - 현재 텍스트 전체가 직전의 중복이면 빈 문자열을 돌려준다(자막 갱신 생략용).
 *
 * 순수 Kotlin (JVM 단위 테스트 가능).
 */
object OverlapTextDedup {

    fun removeOverlap(previous: String, current: String): String {
        val prev = previous.trim()
        val cur = current.trim()
        if (prev.isEmpty() || cur.isEmpty()) return cur
        return if (prev.contains(' ') || cur.contains(' ')) removeWordOverlap(prev, cur) else removeCharOverlap(prev, cur)
    }

    private fun removeWordOverlap(prev: String, cur: String): String {
        val prevTokens = prev.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val curTokens = cur.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val maxK = minOf(prevTokens.size, curTokens.size)
        for (k in maxK downTo 1) {
            val p = (prevTokens.size - k until prevTokens.size).map { normalize(prevTokens[it]) }
            val c = (0 until k).map { normalize(curTokens[it]) }
            if (p == c && (k >= 2 || c[0].length >= 3)) {
                // 현재 텍스트 전체가 중복이면 빈 문자열
                if (k == curTokens.size) return ""
                return curTokens.drop(k).joinToString(" ")
            }
        }
        return cur
    }

    private fun removeCharOverlap(prev: String, cur: String): String {
        val maxK = minOf(prev.length, cur.length)
        for (k in maxK downTo 2) {
            if (prev.endsWith(cur.substring(0, k))) {
                return cur.substring(k).trim()
            }
        }
        return cur
    }

    private fun normalize(token: String): String =
        token.trim().trim('.', ',', '!', '?', '。', '、', '！', '？', '"', '\'', '“', '”', '(', ')', '[', ']').lowercase()
}
