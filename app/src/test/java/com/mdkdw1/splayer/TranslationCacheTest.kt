package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.8: 인메모리 번역 캐시(LRU) 순수 로직 테스트.
 */
class TranslationCacheTest {

    @Test
    fun putAndGet_returnsCachedValue() {
        val c = TranslationCache(maxEntries = 4)
        c.put("en|ko|hello", "안녕")
        assertEquals("안녕", c.get("en|ko|hello"))
        assertNull(c.get("en|ko|missing"))
        assertEquals(1, c.size())
    }

    @Test
    fun blankKeyOrValue_isIgnored() {
        val c = TranslationCache()
        c.put("", "값")
        c.put("key", "")
        c.put("key", "   ")
        assertEquals(0, c.size())
        assertNull(c.get("key"))
    }

    @Test
    fun evictsLeastRecentlyUsed_whenOverCapacity() {
        val c = TranslationCache(maxEntries = 2)
        c.put("a", "1")
        c.put("b", "2")
        // a 를 최근 사용으로 올린다 → 가장 오래된 것은 b
        assertEquals("1", c.get("a"))
        c.put("c", "3")
        assertEquals(2, c.size())
        assertEquals("1", c.get("a"))
        assertNull("LRU 인 b 가 방출돼야 한다", c.get("b"))
        assertEquals("3", c.get("c"))
    }

    @Test
    fun overwritingSameKey_doesNotGrow() {
        val c = TranslationCache(maxEntries = 2)
        c.put("k", "v1")
        c.put("k", "v2")
        assertEquals(1, c.size())
        assertEquals("v2", c.get("k"))
    }

    @Test
    fun clear_emptiesCache() {
        val c = TranslationCache()
        c.put("a", "1")
        c.clear()
        assertEquals(0, c.size())
        assertNull(c.get("a"))
    }

    @Test
    fun key_includesLanguagesAndTrimsText() {
        assertEquals("en|ko|hello world", TranslationCache.key("  hello world  ", "ko", "en"))
        assertEquals("auto|ko|hi", TranslationCache.key("hi", "KO", "Auto"))
        // 같은 원문이라도 언어쌍이 다르면 다른 키
        assertTrue(TranslationCache.key("hi", "ko", "en") != TranslationCache.key("hi", "ja", "en"))
    }

    @Test
    fun translatorCache_exposesSizeAndClear() {
        Translator.clearCache()
        assertEquals(0, Translator.cacheSize())
        Translator.clearCache()
    }

    @Test
    fun largeCache_keepsBound() {
        val c = TranslationCache(maxEntries = 256)
        for (i in 0 until 1000) c.put("k$i", "v$i")
        assertEquals(256, c.size())
        assertNull("가장 오래된 항목은 방출", c.get("k0"))
        assertEquals("v999", c.get("k999"))
    }
}
