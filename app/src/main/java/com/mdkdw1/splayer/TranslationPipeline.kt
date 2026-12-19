package com.mdkdw1.splayer

import android.content.Context

/**
 * 기존 스텁 TranslationPipeline.kt 의 완성형 교체본.
 * AudioCaptureService.onSamples -> LiveSttEngine -> 인앱 SubtitleCue + FloatingSubtitleService
 */
class TranslationPipeline(
    context: Context,
    private val language: SttLanguage,
    private val targetLang: String = "ko",
    private val onResult: (original: String, translated: String, isFinal: Boolean) -> Unit
) {
    private val engine = LiveSttEngine(
        sourceLangCode = { language.code },
        targetLangCode = { targetLang },
        onResult = onResult
    )

    fun push(samples: FloatArray, sampleRate: Int = 48000) {
        engine.pushSamples(samples, sampleRate)
    }

    fun reset() {
        engine.reset()
    }

    fun close() {
        engine.close()
    }
}
