package com.mdkdw1.splayer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

object TexTraTranslator {

    private const val TAG = "TexTra"
    private const val TOKEN_URL = "https://mt-auto-minhon-mlt.ucri.jgn-x.jp/oauth2/token.php"
    private const val API_URL = "https://mt-auto-minhon-mlt.ucri.jgn-x.jp/api/"

    // 로그인 ID (NICT 사이트의 UserID)
    private const val USER_NAME = "kjf6k"

    // 공유 클라이언트 1개 (IPv4 우선 DNS). 이전에는 토큰 요청마다 새 클라이언트를 만들어 누수됐다.
    private val client: OkHttpClient = HttpClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val lock = ReentrantLock()
    @Volatile private var cachedToken: String? = null
    @Volatile private var tokenExpiresAt: Long = 0L

    private fun invalidateToken() {
        cachedToken = null
        tokenExpiresAt = 0L
    }

    private fun getAccessToken(): String? {
        val now = System.currentTimeMillis() / 1000
        cachedToken?.let { if (now < tokenExpiresAt) return it }

        lock.lock()
        try {
            val nowSec = System.currentTimeMillis() / 1000
            cachedToken?.let { if (nowSec < tokenExpiresAt) return it }

            val cid = BuildConfig.TEXTA_CLIENT_ID
            val csec = BuildConfig.TEXTA_CLIENT_SECRET
            if (cid.isBlank() || csec.isBlank()) {
                LogBus.log(TAG, "키 없음")
                return null
            }

            val body = FormBody.Builder()
                .add("grant_type", "client_credentials")
                .add("client_id", cid)
                .add("client_secret", csec)
                .build()

            val req = Request.Builder().url(TOKEN_URL).post(body).build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    LogBus.log(TAG, "토큰 HTTP ${resp.code}")
                    return null
                }
                val json = JSONObject(bodyStr)
                val token = json.optString("access_token", "")
                val expiresIn = json.optLong("expires_in", 3600L)
                if (token.isBlank()) return null
                cachedToken = token
                tokenExpiresAt = nowSec + expiresIn - 60
                LogBus.log(TAG, "토큰 발급 OK")
                return token
            }
        } catch (e: Exception) {
            LogBus.log(TAG, "토큰 예외: ${e.message}")
            return null
        } finally {
            lock.unlock()
        }
    }

    suspend fun translate(
        text: String,
        target: String = "ko",
        source: String = "ja"
    ): String? = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext ""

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

                client.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string() ?: ""
                    if (resp.code == 401 || resp.code == 403) {
                        LogBus.log(TAG, "HTTP ${resp.code} → 토큰 재발급 시도")
                        invalidateToken()
                        retryWithNewToken = attempt == 0
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        LogBus.log(TAG, "HTTP ${resp.code}")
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
                    LogBus.log(TAG, "번역 OK (${translated.length}자)")
                    result = translated
                }
            } catch (e: Exception) {
                LogBus.log(TAG, "번역 예외: ${e.message}")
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
}
