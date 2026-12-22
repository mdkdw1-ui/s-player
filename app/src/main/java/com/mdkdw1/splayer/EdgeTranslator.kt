package com.mdkdw1.splayer

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * v0.9.9: Microsoft Edge 무료 번역 호출(키·결제 없음).
 *
 * - [EdgeTranslation] / [EdgeTranslationPolicy] 의 규칙을 OkHttp 로 실행한다.
 * - 공유 OkHttpClient(HTTP/2 커넥션 재사용) + [Call.await] 로 코루틴 취소와 연동.
 * - 짧은 타임아웃: connect 2.5s / read 3.5s / call 4.5s.
 * - 연속 2회 실패(429/5xx/타임아웃/네트워크) → [EdgeCircuitBreaker] 쿨다운(기본 240초) → 즉시 Google 직행.
 * - auto 원문은 호출하지 않고 null 을 돌려준다(호출부가 Google 로 처리).
 */
object EdgeTranslator {

    private const val TAG = "EdgeTranslator"

    private val sharedClient: OkHttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(EdgeTranslationPolicy.CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(EdgeTranslationPolicy.READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(EdgeTranslationPolicy.WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(EdgeTranslationPolicy.CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    internal val breaker = EdgeCircuitBreaker()

    fun isCircuitOpen(): Boolean = breaker.isOpen()

    /** Edge 로 시도할 가치가 있는지(언어쌍 허용 && 쿨다운 아님). */
    fun isAvailable(source: String, target: String): Boolean =
        !breaker.isOpen() && EdgeTranslationPolicy.canUseEdge(source, target)

    fun cooldownRemainingMs(): Long = breaker.remainingCooldownMs()

    @VisibleForTesting
    internal fun resetCircuit() = breaker.reset()

    private fun noteFailure(reason: String) {
        if (breaker.onFailure()) {
            LogBus.log(
                TAG,
                "$reason 연속 실패 → ${EdgeTranslationPolicy.DEFAULT_COOLDOWN_MS / 1000}초 쿨다운 시작 (Google 직행)"
            )
        }
    }

    /**
     * 한 문자열 번역. 실패·미지원( auto 포함)·쿨다운이면 null.
     */
    suspend fun translate(text: String, target: String, source: String): String? =
        withContext(Dispatchers.IO) {
            if (text.isBlank()) return@withContext ""
            if (breaker.isOpen()) return@withContext null
            if (!EdgeTranslationPolicy.canUseEdge(source, target)) return@withContext null

            val url = EdgeTranslation.buildUrl(EdgeTranslation.DEFAULT_ENDPOINT, source, target)
            val payload = EdgeTranslation.buildBody(listOf(text))
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", EdgeTranslation.USER_AGENT)
                .header("Accept", "*/*")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            try {
                sharedClient.newCall(request).await().use { resp ->
                    val body = resp.body?.string() ?: ""
                    if (!resp.isSuccessful) {
                        LogBus.log(TAG, "HTTP ${resp.code}")
                        if (EdgeTranslationPolicy.isFailureStatus(resp.code)) {
                            noteFailure("HTTP ${resp.code}")
                        }
                        return@withContext null
                    }
                    val translated = EdgeTranslation.parseResponse(body, 1).firstOrNull()?.trim()
                    if (!EdgeTranslationPolicy.isValidTranslation(translated)) {
                        LogBus.log(TAG, "빈/부적합 응답")
                        return@withContext null
                    }
                    breaker.onSuccess()
                    translated
                }
            } catch (e: TimeoutCancellationException) {
                // 상위 2차 타임아웃(3.2s) 등으로 취소된 경우도 실패(타임아웃)로 기록한다.
                noteFailure("타임아웃")
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogBus.log(TAG, "예외: ${e.message}")
                noteFailure("네트워크 오류")
                null
            }
        }
}
