package com.mdkdw1.splayer

/**
 * 번역 공용 진입점.
 * - TexTra(NICT)가 설정되어 있고 쿨다운 중이 아니면 우선 사용하고, 실패/빈 결과면 Google 로 자동 폴백한다.
 * - v0.9.8: 쿨다운 중인 TexTra 는 아예 건너뛰고 Google 로 직행해 발화마다 500~1000ms 를 버리지 않는다.
 * - v0.9.8: 인메모리 LRU 번역 캐시(동일·반복 문장 즉시 반환)로 체감 번역 시차를 줄인다.
 * - 모든 호출이 하나의 GoogleTranslator(공유 OkHttpClient)를 재사용해 요청마다 클라이언트가
 *   생성되며 스레드가 누수되던 문제를 막는다.
 */
object Translator {

    private val google by lazy { GoogleTranslator() }

    /** v0.9.8: 반복 문장 캐시(최대 256개, LRU). */
    private val cache = TranslationCache()

    internal fun cacheSize(): Int = cache.size()
    internal fun clearCache() = cache.clear()

    suspend fun googleTranslate(text: String, target: String, source: String): String {
        if (text.isBlank()) return ""
        return try {
            google.translate(text, target, source)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LogBus.log("Translator", "Google 예외: ${e.message}")
            ""
        }
    }

    suspend fun translate(text: String, target: String = "ko", source: String = "ja"): String {
        if (text.isBlank()) return ""
        val trimmed = text.trim()
        val cacheKey = TranslationCache.key(trimmed, target, source)
        cache.get(cacheKey)?.let { return it }

        var result = ""
        if (TexTraTranslator.isAvailable()) {
            // TexTra 는 auto 언어를 지원하지 않아 일본어로 가정한다.
            val texSource = if (source == "auto") "ja" else source
            val fromTexTra = try {
                TexTraTranslator.translate(trimmed, target, texSource)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                LogBus.log("Translator", "TexTra 예외: ${e.message}")
                null
            }
            if (!fromTexTra.isNullOrBlank()) {
                result = fromTexTra.trim()
            }
        }
        if (result.isBlank()) {
            result = googleTranslate(trimmed, target, source).trim()
        }
        if (result.isNotBlank()) {
            cache.put(cacheKey, result)
        }
        return result
    }
}
