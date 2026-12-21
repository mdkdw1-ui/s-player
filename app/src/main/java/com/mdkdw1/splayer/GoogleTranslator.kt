package com.mdkdw1.splayer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class GoogleTranslator {

    companion object {
        private const val TAG = "GoogleTranslator"

        // v0.9.8: 실시간 자막용 짧은 타임아웃 + 공유 클라이언트(HTTP/2 커넥션 재사용).
        // 이전 connect 15s / read 30s 는 응답이 없을 때 한 건이 너무 오래 붙잡았다.
        private val sharedClient: OkHttpClient by lazy {
            HttpClient.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .writeTimeout(3, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.SECONDS)
                .build()
        }
    }

    // dict-chrome-ex 가 gtx 보다 차단이 덜함 (2024년 기준)
    private val CLIENT = "dict-chrome-ex"

    suspend fun translate(text: String, target: String = "ko", source: String = "auto"): String =
        withContext(Dispatchers.IO) {
            if (text.isBlank()) return@withContext ""

            val url = "https://translate.googleapis.com/translate_a/single" +
                "?client=$CLIENT&sl=$source&tl=$target&dt=t&q=" +
                URLEncoder.encode(text, "UTF-8")

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36")
                .header("Accept", "application/json")
                .build()

            var lastError: Exception? = null
            // 일시적인 네트워크 오류/5xx 는 한 번 즉시 재시도한다.
            for (attempt in 0..1) {
                try {
                    // v0.9.8: suspend 대기 — 번역 타임아웃으로 취소되면 HTTP 호출도 abort 된다.
                    sharedClient.newCall(req).await().use { resp ->
                        val body = resp.body?.string() ?: ""
                        if (!resp.isSuccessful) {
                            LogBus.log(TAG, "HTTP ${resp.code}")
                            if (resp.code in 500..599 && attempt == 0) return@use
                            return@withContext ""
                        }

                        // HTML 응답이면 차단됨
                        if (body.startsWith("<")) {
                            LogBus.log(TAG, "차단됨 (HTML 응답)")
                            return@withContext ""
                        }

                        // JSON 파싱
                        return@withContext try {
                            val root = JSONArray(body)
                            val arr = root.getJSONArray(0)
                            val sb = StringBuilder()
                            for (i in 0 until arr.length()) {
                                val seg = arr.getJSONArray(i)
                                val piece = seg.optString(0, "")
                                sb.append(piece)
                            }
                            sb.toString().trim()
                        } catch (e: Exception) {
                            LogBus.log(TAG, "파싱 실패: ${body.take(100)}")
                            ""
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    LogBus.log(TAG, "예외: ${e.message}")
                }
            }
            lastError?.let { LogBus.log(TAG, "재시도 후 실패: ${it.message}") }
            ""
        }
}
