package com.mdkdw1.splayer

/**
 * 번역 공용 진입점.
 * - TexTra(NICT)가 설정되어 있으면 우선 사용하고, 실패/빈 결과면 Google 로 자동 폴백한다.
 * - 모든 호출이 하나의 GoogleTranslator(공유 OkHttpClient)를 재사용해 요청마다 클라이언트가
 *   생성되며 스레드가 누수되던 문제를 막는다.
 */
object Translator {

    private val google by lazy { GoogleTranslator() }

    suspend fun googleTranslate(text: String, target: String, source: String): String {
        if (text.isBlank()) return ""
        return try {
            google.translate(text, target, source)
        } catch (e: Exception) {
            LogBus.log("Translator", "Google 예외: ${e.message}")
            ""
        }
    }

    suspend fun translate(text: String, target: String = "ko", source: String = "ja"): String {
        if (text.isBlank()) return ""
        if (TexTraTranslator.isConfigured()) {
            // TexTra 는 auto 언어를 지원하지 않아 일본어로 가정한다.
            val texSource = if (source == "auto") "ja" else source
            val fromTexTra = try {
                TexTraTranslator.translate(text, target, texSource)
            } catch (e: Exception) {
                LogBus.log("Translator", "TexTra 예외: ${e.message}")
                null
            }
            if (!fromTexTra.isNullOrBlank()) return fromTexTra
        }
        return googleTranslate(text, target, source)
    }
}
