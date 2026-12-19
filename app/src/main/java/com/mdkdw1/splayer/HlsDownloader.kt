package com.mdkdw1.splayer

import android.content.Context
import android.webkit.CookieManager
import com.mdkdw1.splayer.audio.AudioPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * HLS(.m3u8) 스트림을 세그먼트 단위로 내려받아 하나의 로컬 파일로 합친다.
 * - 마스터 플레이리스트면 가장 낮은 대역폭(용량 최소) 변형을 선택한다(STT 용도).
 * - `#EXT-X-MAP` 초기화 세그먼트(fMP4)를 지원한다.
 * - WebView 쿠키를 붙여 로그인/토큰 쿠키가 필요한 스트림도 받는다.
 * - AES-128 암호화 세그먼트는 지원하지 않는다(로그 후 실패).
 */
object HlsDownloader {

    private const val TAG = "HLS"
    private const val MAX_SEGMENTS = 3000
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; SM-S908B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private val client: OkHttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    suspend fun download(
        context: Context,
        url: String,
        tag: String,
        onProgress: (Float) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        try {
            val root = url.toHttpUrlOrNull()
            if (root == null) {
                LogBus.log(TAG, "잘못된 URL")
                return@withContext null
            }
            val cookie = cookieFor(url)
            val first = fetchText(root, cookie) ?: return@withContext null

            val mediaUrl: HttpUrl
            val mediaText: String
            if (first.contains("#EXT-X-STREAM-INF")) {
                val variant = pickLowestBandwidthVariant(first, root)
                if (variant == null) {
                    LogBus.log(TAG, "변형 스트림 없음")
                    return@withContext null
                }
                mediaUrl = variant
                mediaText = fetchText(mediaUrl, cookie) ?: return@withContext null
                LogBus.log(TAG, "마스터 플레이리스트 → ${mediaUrl.host}${mediaUrl.encodedPath}")
            } else {
                mediaUrl = root
                mediaText = first
            }

            if (mediaText.contains("#EXT-X-KEY") &&
                Regex("METHOD\\s*=\\s*AES-128").containsMatchIn(mediaText)
            ) {
                LogBus.log(TAG, "AES-128 암호화 HLS 는 지원하지 않음")
                return@withContext null
            }

            val mapUri = Regex("#EXT-X-MAP:.*URI=\"([^\"]+)\"").find(mediaText)?.groupValues?.get(1)
            val segmentUris = mediaText.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toList()
            if (segmentUris.isEmpty()) {
                LogBus.log(TAG, "세그먼트 없음")
                return@withContext null
            }
            val limited = segmentUris.take(MAX_SEGMENTS)

            val dest = AudioPaths.tempAudioInput(context, tag, if (mapUri != null) "mp4" else "ts")
            if (dest.exists()) dest.delete()

            var written = 0
            dest.outputStream().buffered().use { out ->
                if (mapUri != null) {
                    val mapUrl = mediaUrl.resolve(mapUri)
                    if (mapUrl == null || !appendUrl(mapUrl, cookie, out)) {
                        LogBus.log(TAG, "초기화 세그먼트 실패")
                        return@withContext null
                    }
                }
                for ((idx, seg) in limited.withIndex()) {
                    val segUrl = mediaUrl.resolve(seg)
                    if (segUrl == null) {
                        LogBus.log(TAG, "세그먼트 URL 해석 실패: ${seg.take(80)}")
                        continue
                    }
                    var ok = false
                    for (attempt in 0..1) {
                        if (appendUrl(segUrl, cookie, out)) {
                            ok = true
                            break
                        }
                    }
                    if (!ok) {
                        LogBus.log(TAG, "세그먼트 ${idx + 1}/${limited.size} 실패 → 건너뜀")
                        continue
                    }
                    written++
                    if (idx % 5 == 0 || idx == limited.size - 1) {
                        try {
                            onProgress((idx + 1).toFloat() / limited.size)
                        } catch (_: Throwable) {
                        }
                    }
                }
            }

            if (written == 0) {
                dest.delete()
                LogBus.log(TAG, "HLS 세그먼트를 하나도 받지 못함")
                return@withContext null
            }
            LogBus.log(TAG, "HLS 완료: 세그먼트 $written/${limited.size}, ${dest.length() / 1024}KB")
            dest
        } catch (e: Exception) {
            LogBus.log(TAG, "HLS 다운로드 실패: ${e.message}")
            null
        }
    }

    private fun cookieFor(url: String): String? = try {
        CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
        null
    }

    private fun buildRequest(url: HttpUrl, cookie: String?): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .apply { if (!cookie.isNullOrBlank()) header("Cookie", cookie) }
            .build()

    private fun fetchText(url: HttpUrl, cookie: String?): String? {
        try {
            client.newCall(buildRequest(url, cookie)).execute().use { resp ->
                if (!resp.isSuccessful) {
                    LogBus.log(TAG, "HTTP ${resp.code} ${url.encodedPath}")
                    return null
                }
                return resp.body?.string()
            }
        } catch (e: Exception) {
            LogBus.log(TAG, "요청 실패: ${e.message}")
            return null
        }
    }

    private fun appendUrl(url: HttpUrl, cookie: String?, out: OutputStream): Boolean {
        return try {
            client.newCall(buildRequest(url, cookie)).execute().use { resp ->
                if (!resp.isSuccessful) {
                    LogBus.log(TAG, "세그먼트 HTTP ${resp.code}")
                    return false
                }
                val body = resp.body ?: return false
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
                true
            }
        } catch (e: Exception) {
            LogBus.log(TAG, "세그먼트 실패: ${e.message}")
            false
        }
    }

    private fun pickLowestBandwidthVariant(playlist: String, base: HttpUrl): HttpUrl? {
        var bestUrl: HttpUrl? = null
        var bestBw = Long.MAX_VALUE
        var pendingBw: Long? = null
        for (raw in playlist.lines()) {
            val line = raw.trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                pendingBw = Regex("BANDWIDTH=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull()
            } else if (line.isNotEmpty() && !line.startsWith("#") && pendingBw != null) {
                val u = base.resolve(line)
                if (u != null && pendingBw < bestBw) {
                    bestBw = pendingBw
                    bestUrl = u
                }
                pendingBw = null
            }
        }
        return bestUrl
    }
}
