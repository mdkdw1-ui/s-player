package com.mdkdw1.splayer

/**
 * v0.9.8: 실시간 자막용 인메모리 번역 캐시(LRU, access-order).
 *
 * 같은 문장·인사말·광고 멘트처럼 반복되는 발화는 번역 API 를 다시 부르지 않고
 * 즉시 반환해 원문과 번역 사이의 체감 시차를 없앤다.
 * 순수 Kotlin — JVM 단위 테스트로 검증한다.
 */
class TranslationCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {

    private val lock = Any()

    // accessOrder = true → get 으로 읽은 항목을 최근 사용으로 올려 LRU 로 방출한다.
    private val map = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > maxEntries.coerceAtLeast(1)
    }

    fun get(key: String): String? = synchronized(lock) { map[key] }

    fun put(key: String, value: String) {
        if (key.isBlank() || value.isBlank()) return
        synchronized(lock) { map[key] = value }
    }

    fun size(): Int = synchronized(lock) { map.size }

    fun clear() {
        synchronized(lock) { map.clear() }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 256

        /** 언어쌍 + 공백을 정리한 원문으로 캐시 키를 만든다. */
        fun key(text: String, target: String, source: String): String =
            "${source.trim().lowercase()}|${target.trim().lowercase()}|${text.trim()}"
    }
}
