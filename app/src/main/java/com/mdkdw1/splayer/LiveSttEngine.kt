package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.LowVolumeAgc
import com.mdkdw1.splayer.audio.TimeStretcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 실시간 시스템 오디오(AudioPlaybackCapture) 전용 VAD + 슬라이딩 청크 STT/번역 엔진.
 *
 * 기존 AudioCaptureService 의 FloatArray(48kHz)를 받아:
 * 1) 저볼륨 자동 게인([LowVolumeAgc]) → 실시간 RMS 기반 VAD 로 말 시작/끝(무음 450ms) 감지
 * 2) 문장 단위(최소 0.9초 ~ 최대 배속별 5.5~9초)로 16kHz PCM WAV 인코딩
 * 3) Groq whisper-large-v3-turbo 로 저지연 STT (429/5xx/네트워크 일시 오류는 백오프 재시도)
 * 4) TexTraTranslator -> GoogleTranslator 자동 폴백 번역
 * 5) 인앱 SubtitleCue + FloatingSubtitleService 동시 전송
 *
 * 외부 브라우저/앱 배속 재생 보정:
 * - 캡처 직후(VAD 진입 전) [TimeStretcher] 를 통과시켜 1.25x~4.0x 입력을
 *   피치 유지한 채 1.0x 타임라인으로 실시간 스트레치한다.
 * - 배속 값은 [SpeedCorrection.current] 를 따르며(플로팅 창 버튼/화면 카드에서 즉시 변경),
 *   1.0x 이면 스트레처는 바이패스된다.
 *
 * 무중단 연속 동작(v0.8.3):
 * - 소리가 멈췄다가 다시 나와도(광고/무음/다음 영상) 루프는 종료되지 않고 계속 대기·자동 재개된다.
 * - 발화 큐는 [BoundedUtteranceQueue] 로 상한을 두어(가득 차면 오래된 것부터 스킵, 대기 12초 초과 스킵)
 *   고배속에서도 자막이 영상보다 수십 초 뒤처지지 않는다.
 * - Groq/번역/콜백 예외가 나도 엔진은 멈추지 않고 다음 발화로 이어진다.
 */
class LiveSttEngine(
    private val sourceLangCode: () -> String,
    private val targetLangCode: () -> String,
    private val onResult: (original: String, translated: String, isFinal: Boolean) -> Unit
) {
    companion object {
        private const val TAG = "LiveSttEngine"
        private const val GROQ_ENDPOINT = "https://api.groq.com/openai/v1/audio/transcriptions"
        private const val MODEL = "whisper-large-v3-turbo"

        // VAD 파라미터
        private const val SPEECH_RMS_THRESHOLD = 0.015f
        private const val SILENCE_FLUSH_MS = 450L

        /** 이만큼(1.0x 타임라인) 소리가 없으면 플로팅 창에 "소리 대기 중..." 을 조용히 표시한다. */
        private const val IDLE_WAIT_MS = 2500L

        /** 대기 상태 폴링 간격(큐가 비었을 때 깨어 있는 주기). */
        private const val IDLE_POLL_MS = 200L
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val httpClient: OkHttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private data class Utterance(val samples: FloatArray, val sampleRate: Int)
    private data class GroqResult(val text: String, val language: String?)

    // 고배속에서 밀린 발화는 오래된 것부터 버리고, 최대 대기 시간을 넘긴 발화는 건너뛴다.
    private val utteranceQueue = BoundedUtteranceQueue<Utterance>(LiveSttPolicy.QUEUE_CAPACITY)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val closed = AtomicBoolean(false)

    // 오디오 캡처 직후(VAD 전) 저볼륨 증폭 + 1.0x 타임라인으로 되돌리는 스트리밍 타임 스트레처
    private val agc = LowVolumeAgc()
    private val stretcher = TimeStretcher()

    /** 배속 보정 값 즉시 적용 (TimeStretcher). 1.0x 이면 바이패스. */
    fun setSpeedCorrection(speed: Float) {
        val prev = stretcher.currentSpeed
        stretcher.setSpeed(speed)
        if (abs(stretcher.currentSpeed - prev) > 0.0001f) {
            LogBus.log(
                TAG,
                "역배속 보정 %.2fx (%s)".format(
                    stretcher.currentSpeed,
                    if (stretcher.isBypass) "바이패스" else "WSOLA 스트리밍"
                )
            )
        }
    }

    val speedCorrection: Float get() = stretcher.currentSpeed

    private fun syncSpeedCorrection() {
        val target = SpeedCorrection.current
        if (abs(target - stretcher.currentSpeed) > 0.0001f) {
            setSpeedCorrection(target)
        }
    }

    private val bufferLock = Any()
    private val sampleBuffer = ArrayList<Float>(48000 * 10)
    private var currentSampleRate = 48000
    private var speechDetectedInChunk = false
    private var silenceAccumMs = 0L
    private var chunkAccumMs = 0L
    private var noSpeechMs = 0L

    @Volatile
    private var idleWaiting = false

    init {
        scope.launch {
            while (!closed.get()) {
                val item = utteranceQueue.takeNext(LiveSttPolicy.MAX_QUEUE_AGE_MS)
                if (item == null) {
                    // 큐가 비면 신호/타임아웃을 기다렸다가 다시 확인한다(사용자가 중지할 때까지 계속).
                    withTimeoutOrNull(IDLE_POLL_MS) {
                        try {
                            wake.receive()
                        } catch (_: Exception) {
                        }
                    }
                    continue
                }
                try {
                    processUtterance(item)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 어떤 예외가 나도 소비 루프는 죽지 않고 다음 발화로 계속 이어진다.
                    LogBus.log(TAG, "발화 처리 예외(엔진 계속): ${e.message}")
                }
            }
        }
    }

    fun pushSamples(samples: FloatArray, sampleRate: Int) {
        if (samples.isEmpty()) return
        try {
            // 외부 배속 재생 보정: VAD/문장 분할 전에 저볼륨 증폭 → 1.0x 타임라인으로 스트레치.
            // (1.0x 이면 바이패스 — 입력 배열을 그대로 돌려받아 오버헤드 없음)
            syncSpeedCorrection()
            val leveled = agc.process(samples)
            val processed = stretcher.process(leveled, sampleRate)
            if (processed.isEmpty()) return

            val rms = computeRms(processed)
            val durationMs = (processed.size * 1000L) / sampleRate.coerceAtLeast(1)

            var toFlush: Utterance? = null
            var speechNow = false
            synchronized(bufferLock) {
                currentSampleRate = sampleRate

                if (rms >= SPEECH_RMS_THRESHOLD) {
                    speechDetectedInChunk = true
                    silenceAccumMs = 0L
                    noSpeechMs = 0L
                    speechNow = true
                } else {
                    silenceAccumMs += durationMs
                    noSpeechMs += durationMs
                }

                if (speechDetectedInChunk) {
                    for (s in processed) sampleBuffer.add(s)
                    chunkAccumMs += durationMs
                }

                // 고배속에서는 1.0x 환산 청크가 너무 길어지지 않게 배속별 상한을 쓴다.
                val maxChunkMs = LiveSttPolicy.maxChunkMs(stretcher.currentSpeed)

                val hitSilenceEnd = speechDetectedInChunk &&
                    chunkAccumMs >= LiveSttPolicy.MIN_CHUNK_MS &&
                    silenceAccumMs >= SILENCE_FLUSH_MS

                val hitMaxLength = speechDetectedInChunk && chunkAccumMs >= maxChunkMs

                if (hitSilenceEnd || hitMaxLength) {
                    toFlush = Utterance(sampleBuffer.toFloatArray(), currentSampleRate)
                    sampleBuffer.clear()
                    speechDetectedInChunk = false
                    silenceAccumMs = 0L
                    chunkAccumMs = 0L
                }
            }

            updateIdleState(speechNow)
            toFlush?.let { enqueueUtterance(it) }
        } catch (e: Throwable) {
            // 캡처 스레드를 절대 죽이지 않는다.
            LogBus.log(TAG, "pushSamples 예외(무시하고 계속): ${e.message}")
        }
    }

    private fun enqueueUtterance(u: Utterance) {
        val dropped = utteranceQueue.offer(u)
        if (dropped > 0) {
            val n = utteranceQueue.droppedCount
            if (n == 1L || n % 10L == 0L) {
                LogBus.log(TAG, "큐 포화 → 가장 오래된 발화 건너뜀 (누적 ${n}개)")
            }
        }
        try {
            wake.trySend(Unit)
        } catch (_: Throwable) {
        }
    }

    /** 소리가 잠시 없을 때 플로팅 창에만 "소리 대기 중..." 상태를 표시한다(자막 내용은 유지). */
    private fun updateIdleState(speechNow: Boolean) {
        if (!FloatingSubtitleService.isRunning) {
            idleWaiting = false
            return
        }
        val noSpeech = synchronized(bufferLock) { noSpeechMs }
        val waiting = !speechNow && noSpeech >= IDLE_WAIT_MS
        if (waiting != idleWaiting) {
            idleWaiting = waiting
            try {
                FloatingSubtitleService.setIdle(waiting)
            } catch (_: Throwable) {
            }
        }
    }

    fun reset() {
        stretcher.reset()
        agc.reset()
        utteranceQueue.clear()
        synchronized(bufferLock) {
            sampleBuffer.clear()
            speechDetectedInChunk = false
            silenceAccumMs = 0L
            chunkAccumMs = 0L
            noSpeechMs = 0L
        }
        if (idleWaiting) {
            idleWaiting = false
            try {
                FloatingSubtitleService.setIdle(false)
            } catch (_: Throwable) {
            }
        }
    }

    fun close() {
        closed.set(true)
        reset()
        try {
            wake.close()
        } catch (_: Throwable) {
        }
        scope.cancel()
    }

    private suspend fun processUtterance(utterance: Utterance) {
        val apiKey = BuildConfig.GROQ_API_KEY
        if (apiKey.isBlank()) {
            LogBus.log(TAG, "GROQ_API_KEY 미설정")
            return
        }

        val wavBytes = try {
            WavEncoder.encode(utterance.samples, utterance.sampleRate, 16000)
        } catch (e: Exception) {
            LogBus.log(TAG, "WAV 인코딩 실패: ${e.message}")
            return
        }

        val srcLang = sourceLangCode()
        val tgtLang = targetLangCode()

        // 1) Groq STT 호출 (429/5xx/네트워크 일시 오류는 백오프 재시도, 실패해도 다음 발화로 계속)
        val groq = callGroqWhisper(wavBytes, srcLang, apiKey)
        if (groq == null) {
            LogBus.log(TAG, "Groq 실패 → 이 발화는 건너뛰고 다음 발화 계속")
            return
        }
        val cleaned = groq.text.trim()
        if (isHallucination(cleaned)) return

        // 원문 즉시 표시 (isFinal = false)
        safeOnResult(cleaned, "", false)
        if (FloatingSubtitleService.isRunning) {
            try {
                FloatingSubtitleService.updateCue(cleaned, "", isFinal = false)
            } catch (_: Throwable) {
            }
        }

        // 2) 번역 (TexTra 우선 -> Google 폴백). 번역 실패 시 원문 유지.
        val actualSource = SubtitleTextUtils.resolveSourceLang(srcLang, groq.language)
        val translated = if (actualSource != "auto" && actualSource == tgtLang) {
            cleaned
        } else {
            try {
                Translator.translate(cleaned, tgtLang, actualSource).ifBlank { cleaned }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogBus.log(TAG, "번역 실패(원문 유지): ${e.message}")
                cleaned
            }
        }

        // 3) 인앱 & 플로팅 자막 최종 갱신
        safeOnResult(cleaned, translated, true)
        if (FloatingSubtitleService.isRunning) {
            try {
                FloatingSubtitleService.updateCue(cleaned, translated, isFinal = true)
            } catch (_: Throwable) {
            }
        }
    }

    private fun safeOnResult(original: String, translated: String, isFinal: Boolean) {
        try {
            onResult(original, translated, isFinal)
        } catch (_: Throwable) {
        }
    }

    private suspend fun callGroqWhisper(wavBytes: ByteArray, language: String, apiKey: String): GroqResult? {
        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "live.wav",
                wavBytes.toRequestBody("audio/wav".toMediaType())
            )
            .addFormDataPart("model", MODEL)
            // verbose_json 이면 text 와 함께 감지 언어(language) 를 돌려줘 자동 모드 번역에 쓴다.
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")

        if (language != "auto") {
            bodyBuilder.addFormDataPart("language", language)
        }

        val req = Request.Builder()
            .url(GROQ_ENDPOINT)
            .header("Authorization", "Bearer $apiKey")
            .post(bodyBuilder.build())
            .build()

        var retryAfterSec: Long? = null
        for (attempt in 0 until LiveSttPolicy.MAX_GROQ_ATTEMPTS) {
            var retryable = false
            try {
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string() ?: ""
                    if (!resp.isSuccessful) {
                        LogBus.log(
                            TAG,
                            "Groq HTTP ${resp.code} (시도 ${attempt + 1}/${LiveSttPolicy.MAX_GROQ_ATTEMPTS}): ${body.take(120)}"
                        )
                        retryable = LiveSttPolicy.isRetryableHttp(resp.code)
                        retryAfterSec = LiveSttPolicy.parseRetryAfterSeconds(resp.header("Retry-After"))
                    } else {
                        val json = JSONObject(body)
                        val detected = if (json.has("language") && !json.isNull("language")) {
                            json.optString("language", "").takeIf { it.isNotBlank() }
                        } else null
                        return GroqResult(json.optString("text", ""), detected)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogBus.log(
                    TAG,
                    "Groq 예외 (시도 ${attempt + 1}/${LiveSttPolicy.MAX_GROQ_ATTEMPTS}): ${e.message}"
                )
                retryable = true
            }

            if (!retryable) return null
            if (attempt < LiveSttPolicy.MAX_GROQ_ATTEMPTS - 1) {
                val waitMs = LiveSttPolicy.retryDelayMs(attempt, retryAfterSec)
                LogBus.log(TAG, "Groq 일시 오류 → ${waitMs}ms 후 재시도")
                delay(waitMs)
            }
        }
        return null
    }

    private fun isHallucination(text: String): Boolean {
        if (text.length < 2) return true
        val patterns = listOf(
            "ご視聴ありがとうございました",
            "視聴ありがとうございました",
            "Thank you for watching",
            "Thanks for watching",
            "구독과 좋아요",
            "시청해주셔서 감사합니다",
            "MBC 뉴스",
            "Subtitles by"
        )
        if (patterns.any { text.contains(it, ignoreCase = true) }) return true
        return text.matches(Regex("^[.。,、♪\\s]+$"))
    }

    private fun computeRms(arr: FloatArray): Float {
        if (arr.isEmpty()) return 0f
        var sum = 0.0
        for (v in arr) sum += v * v
        return sqrt(sum / arr.size).toFloat()
    }
}
