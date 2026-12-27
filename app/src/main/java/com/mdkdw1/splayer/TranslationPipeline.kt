package com.mdkdw1.splayer

import android.content.Context
import com.mdkdw1.splayer.audio.SpeechHint

/**
 * 기존 스텁 TranslationPipeline.kt 의 완성형 교체본.
 * AudioCaptureService.onSamples -> LiveSttEngine -> 인앱 SubtitleCue + FloatingSubtitleService
 *
 * 실시간 캡처(Groq Whisper / v0.9.5 SenseVoice 오프라인)는 Vosk 모델과 무관하게 동작하며,
 * 입력 언어는 [sourceLangProvider] 로 매 발화마다 최신 선택값(자동/영/중/일)을 읽는다.
 *
 * v0.9.5: SenseVoice 오프라인 엔진·Silero VAD 힌트·자막 대본(onSegment) 콜백을 전달한다.
 */
@Suppress("UNUSED_PARAMETER")
class TranslationPipeline(
    context: Context,
    private val language: SttLanguage,
    private val targetLang: String = "ko",
    private val sourceLangProvider: () -> String = { language.code },
    private val senseVoiceInstalled: () -> Boolean = { false },
    private val senseVoiceTranscribe: (suspend (samples16k: FloatArray, language: String) -> PcmSttResult)? = null,
    private val sttModeProvider: () -> SttEngineMode = { SttEngineMode.AUTO },
    private val vadHintFactory: (() -> SpeechHint?)? = null,
    /** v0.9.6: 문맥 이어 번역 ON/OFF 공급자. */
    private val sentenceContextEnabled: () -> Boolean = { true },
    /** v0.9.9: 하이브리드 2단계 번역 러너(로컬 1차 → Edge/Google 2차 교체). */
    private val hybridRunner: HybridTranslationRunner? = null,
    /** v0.9.9: 번역 방식(하이브리드/온라인/로컬). */
    private val translationModeProvider: () -> TranslationMode = { TranslationMode.HYBRID },
    private val onSegment: (original: String, translated: String, mergedFromPrevious: Boolean) -> Unit = { _, _, _ -> },
    private val onResult: (original: String, translated: String, isFinal: Boolean) -> Unit
) {
    private val engine = LiveSttEngine(
        sourceLangCode = sourceLangProvider,
        targetLangCode = { targetLang },
        onResult = onResult,
        senseVoiceInstalled = senseVoiceInstalled,
        senseVoiceTranscribe = senseVoiceTranscribe,
        sttModeProvider = sttModeProvider,
        vadHintFactory = vadHintFactory,
        onSegment = onSegment,
        sentenceContextEnabled = sentenceContextEnabled,
        hybridRunner = hybridRunner,
        translationModeProvider = translationModeProvider
    )

    init {
        // 저장되어 있던 배속 보정 값(1.0x ~ 4.0x)을 즉시 반영
        engine.setSpeedCorrection(SpeedCorrection.current)
    }

    fun push(samples: FloatArray, sampleRate: Int = 48000) {
        engine.pushSamples(samples, sampleRate)
    }

    /** 외부 브라우저/앱 배속 보정 값 즉시 반영 (1.0x 이면 바이패스). */
    fun setSpeedCorrection(speed: Float) {
        engine.setSpeedCorrection(speed)
    }

    fun speedCorrection(): Float = engine.speedCorrection

    fun reset() {
        engine.reset()
    }

    fun close() {
        engine.close()
    }
}
