package com.mdkdw1.splayer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object TexTraTranslator {

    private const val TAG = "TexTra"
    private const val TOKEN_URL = "https://mt-auto-minhon-mlt.ucri.jgn-x.jp/oauth2/token.php"
    private const val API_URL = "https://mt-auto-minhon-mlt.ucri.jgn-x.jp/api/"

    // 로그인 ID (NICT 사이트의 UserID)
    private const val USER_NAME = "kjf6k"

    // v0.9.8: 실시간 자막에 맞춘 짧은 타임아웃(connect 3s / read 4s / call 5s).
    // 이전에는 connect 15s / read 30s 라 서버가 응답하지 않으면 한 건이 수십 초를 붙잡았다.
    private val client: OkHttpClient = HttpClient.newBuilder()
        .connectTimeout(TexTraCircuitBreaker.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(TexTraCircuitBreaker.READ_TIMEOUT_SEC, TimeUnit.SECONDS)
        .writeTimeout(TexTraCircuitBreaker.WRITE_TIMEOUT_SEC, TimeUnit.SECONDS)
        .callTimeout(TexTraCircuitBreaker.CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
        .build()

    /**
     * v0.9.8: 5xx/네트워크 예외가 연속(기본 2회) 발생하면 5분 쿨다운.
     * 쿨다운 동안에는 토큰 발급도 시도하지 않고 즉시 null(→ Google 폴백)을 돌려준다.
     */
    internal val breaker = TexTraCircuitBreaker()

    private val tokenMutex = Mutex()
    @Volatile private var cachedToken: String? = null
    @Volatile private var tokenExpiresAt: Long = 0L

    private fun invalidateToken() {
        cachedToken = null
        tokenExpiresAt = 0L
    }

    /** 실패를 기록하고, 이번 실패로 쿨다운이 시작되면 1회 로그를 남긴다. */
    private fun noteFailure(reason: String) {
        if (breaker.onFailure()) {
            LogBus.log(
                TAG,
                "$reason 연속 실패 → ${TexTraCircuitBreaker.DEFAULT_COOLDOWN_MS / 1000}초 쿨다운 시작 (Google 직행)"
            )
        }
    }

    /** 테스트/디버그에서 쿨다운 상태를 초기화한다. */
    internal fun resetCircuit() = breaker.reset()

    /** 쿨다운 중인지(남은 시간 ms). 0 이면 정상 시도 가능. */
    fun cooldownRemainingMs(): Long = breaker.remainingCooldownMs()

    /**
     * v0.9.8: 토큰 발급을 suspend + Mutex 로 바꿔 코루틴 취소(번역 타임아웃)와 연동한다.
     * 이전에는 블로킹 execute() 라 타임아웃으로 취소돼도 토큰 요청이 스레드를 붙잡고 있었다.
     */
    private suspend fun getAccessToken(): String? {
        val now = System.currentTimeMillis() / 1000
        cachedToken?.let { if (now < tokenExpiresAt) return it }

        return tokenMutex.withLock {
            val nowSec = System.currentTimeMillis() / 1000
            cachedToken?.let { if (nowSec < tokenExpiresAt) return@withLock it }

            val cid = BuildConfig.TEXTA_CLIENT_ID
            val csec = BuildConfig.TEXTA_CLIENT_SECRET
            if (cid.isBlank() || csec.isBlank()) {
                LogBus.log(TAG, "키 없음")
                return@withLock null
            }

            val body = FormBody.Builder()
                .add("grant_type", "client_credentials")
                .add("client_id", cid)
                .add("client_secret", csec)
                .build()

            val req = Request.Builder().url(TOKEN_URL).post(body).build()
            try {
                client.newCall(req).await().use { resp ->
                    val bodyStr = resp.body?.string() ?: ""
                    if (!resp.isSuccessful) {
                        LogBus.log(TAG, "토큰 HTTP ${resp.code}")
                        if (TexTraCircuitBreaker.isServerFailureHttp(resp.code)) {
                            noteFailure("토큰 HTTP ${resp.code}")
                        }
                        return@use null
                    }
                    val json = JSONObject(bodyStr)
                    val token = json.optString("access_token", "")
                    val expiresIn = json.optLong("expires_in", 3600L)
                    if (token.isBlank()) return@use null
                    cachedToken = token
                    tokenExpiresAt = nowSec + expiresIn - 60
                    LogBus.log(TAG, "토큰 발급 OK")
                    token
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogBus.log(TAG, "토큰 예외: ${e.message}")
                noteFailure("토큰 예외")
                null
            }
        }
    }

    suspend fun translate(
        text: String,
        target: String = "ko",
        source: String = "ja"
    ): String? = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext ""

        // v0.9.8: 쿨다운 중이면 토큰·번역 API 를 아예 건드리지 않는다(매 발화 수백 ms 낭비 제거).
        if (breaker.isOpen()) return@withContext null

        val s = if (source == "auto") "ja" else source
        val apiParam = "generalNT_${s}_${target}"

        // 토큰 만료(401/403) 시 토큰을 폐기하고 한 번 재시도한다.
        for (attempt in 0..1) {
            val token = getAccessToken() ?: return@withContext null
            var retryWithNewToken = false
            var result: String? = null

            try {
                val body = FormBody.Builder()
                    .add("access_token", token)
                    .add("key", BuildConfig.TEXTA_CLIENT_ID)
                    .add("api_name", "mt")
                    .add("api_param", apiParam)
                    .add("name", USER_NAME)
                    .add("type", "json")
                    .add("text", text)
                    .build()

                val req = Request.Builder().url(API_URL).post(body).build()

                // v0.9.8: 코루틴 취소(번역 타임아웃)와 연동 — 취소되면 HTTP 호출도 바로 abort 된다.
                client.newCall(req).await().use { resp ->
                    val bodyStr = resp.body?.string() ?: ""
                    if (resp.code == 401 || resp.code == 403) {
                        LogBus.log(TAG, "HTTP ${resp.code} → 토큰 재발급 시도")
                        invalidateToken()
                        retryWithNewToken = attempt == 0
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        LogBus.log(TAG, "HTTP ${resp.code}")
                        if (TexTraCircuitBreaker.isServerFailureHttp(resp.code)) {
                            noteFailure("번역 HTTP ${resp.code}")
                        }
                        return@use
                    }

                    val json = JSONObject(bodyStr)
                    val rs = json.optJSONObject("resultset")
                    if (rs == null) {
                        LogBus.log(TAG, "resultset 없음")
                        return@use
                    }
                    val code = rs.optInt("code", -1)
                    // 성공은 0
                    if (code != 0) {
                        LogBus.log(TAG, "code=$code (실패)")
                        return@use
                    }

                    val translated = rs.optJSONObject("result")?.optString("text", "") ?: ""
                    if (translated.isBlank()) {
                        LogBus.log(TAG, "빈 결과")
                        return@use
                    }
                    breaker.onSuccess()
                    LogBus.log(TAG, "번역 OK (${translated.length}자)")
                    result = translated
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogBus.log(TAG, "번역 예외: ${e.message}")
                noteFailure("번역 예외")
                return@withContext null
            }

            if (result != null) return@withContext result
            if (!retryWithNewToken) return@withContext null
        }
        null
    }

    fun isConfigured(): Boolean =
        BuildConfig.TEXTA_CLIENT_ID.isNotBlank() &&
            BuildConfig.TEXTA_CLIENT_SECRET.isNotBlank()

    /** v0.9.8: 설정돼 있고 쿨다운 중이 아닐 때만 실제로 시도할 가치가 있다. */
    fun isAvailable(): Boolean = isConfigured() && !breaker.isOpen()
}
