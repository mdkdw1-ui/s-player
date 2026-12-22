package com.mdkdw1.splayer

import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import com.google.mlkit.nl.translate.Translator as MlKitTranslator

/**
 * v0.9.9: ML Kit 온디바이스 번역(com.google.mlkit:translate) — 실시간 자막용 빠른 로컬 1차 경로.
 *
 * - 언어 모델이 기기에 이미 있을 때만 빠른 경로로 번역한다(allowDownload=false 기본).
 * - 모델 미설치면 절대 블로킹 다운로드로 멈추지 않고 즉시 null 을 돌려준다.
 *   대신 호출부가 [requestBackgroundDownload] 로 백그라운드 1회 다운로드만 트리거한다.
 * - auto 는 거부하고, SenseVoice / Groq / 사용자 지정 sourceLang 이 확정한 언어(ja/zh/en 등)만 받는다.
 * - 클라이언트는 언어쌍마다 하나씩 만들어 재사용하고, 타임아웃은 짧게 잡는다
 *   (TRANSLATE_TIMEOUT_MS = 1200ms, CHECK_TIMEOUT_MS = 500ms), 준비 여부는 readyCache TTL 로 캐시한다.
 */
object LocalMlKitTranslator {

    private const val TAG = "LocalMlKit"

    private data class ReadyStamp(val at: Long, val ready: Boolean)

    private val lock = Any()
    private val clients = HashMap<String, MlKitTranslator>()
    private val readyCache = HashMap<String, ReadyStamp>()
    private val backgroundRequested = HashSet<String>()
    private val downloading = HashSet<String>()

    /**
     * 한 문자열을 로컬 번역합니다. 실패·미설치·미지원이면 null.
     * [allowDownload] 가 false(기본)이면 이미 받아 둔 모델이 있을 때만 번역한다.
     */
    suspend fun translate(
        text: String,
        target: String,
        source: String,
        allowDownload: Boolean = false
    ): String? = withContext(Dispatchers.IO) {
        if (text.isBlank()) return@withContext ""
        if (!LocalTranslatePolicy.canTranslate(source, target)) return@withContext null
        val sourceTag = LocalTranslatePolicy.mlKitTag(source)
        val targetTag = LocalTranslatePolicy.mlKitTag(target)
        if (sourceTag == targetTag) return@withContext text

        val ready = isReadyTags(sourceTag, targetTag, SystemClock.elapsedRealtime())
        if (!ready && !allowDownload) return@withContext null
        val client = clientFor(sourceTag, targetTag) ?: return@withContext null

        try {
            if (!ready) {
                val conditions = DownloadConditions.Builder().build()
                Tasks.await(
                    client.downloadModelIfNeeded(conditions),
                    LocalTranslatePolicy.DOWNLOAD_TIMEOUT_MS,
                    TimeUnit.MILLISECONDS
                )
                invalidate(sourceTag, targetTag)
            }
            val result = Tasks.await(
                client.translate(text),
                LocalTranslatePolicy.TRANSLATE_TIMEOUT_MS,
                TimeUnit.MILLISECONDS
            )
            result?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogBus.log(TAG, "로컬 번역 실패: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    /** 이 언어쌍을 지금 로컬로 번역할 수 있는지(모델이 기기에 있는지) 확인한다. 최대 CHECK_TIMEOUT_MS. */
    fun isReady(source: String, target: String): Boolean {
        if (!LocalTranslatePolicy.canTranslate(source, target)) return false
        val sourceTag = LocalTranslatePolicy.mlKitTag(source)
        val targetTag = LocalTranslatePolicy.mlKitTag(target)
        if (sourceTag == targetTag) return true
        return isReadyTags(sourceTag, targetTag, SystemClock.elapsedRealtime())
    }

    fun isDownloading(source: String, target: String): Boolean {
        if (!LocalTranslatePolicy.canTranslate(source, target)) return false
        val key = keyOf(LocalTranslatePolicy.mlKitTag(source), LocalTranslatePolicy.mlKitTag(target))
        return synchronized(lock) { key in downloading }
    }

    /**
     * 모델이 없을 때 백그라운드에서 한 번만 다운로드합니다(번역 경로를 막지 않음).
     * 같은 언어쌍은 앱 프로세스당 한 번만 시도한다.
     */
    fun requestBackgroundDownload(source: String, target: String) {
        if (!LocalTranslatePolicy.canTranslate(source, target)) return
        val sourceTag = LocalTranslatePolicy.mlKitTag(source)
        val targetTag = LocalTranslatePolicy.mlKitTag(target)
        if (sourceTag == targetTag) return
        val key = keyOf(sourceTag, targetTag)
        synchronized(lock) {
            val alreadyReady = readyCache[key]?.ready == true
            if (!LocalTranslatePolicy.shouldRequestBackgroundDownload(true, alreadyReady, key in backgroundRequested)) {
                return
            }
            backgroundRequested.add(key)
            downloading.add(key)
        }
        Thread({
            var ok = false
            try {
                ok = downloadTagSet(
                    LocalTranslatePolicy.requiredTags(sourceTag, targetTag),
                    LocalTranslatePolicy.DOWNLOAD_TIMEOUT_MS
                )
            } catch (_: Throwable) {
            } finally {
                val now = SystemClock.elapsedRealtime()
                synchronized(lock) {
                    downloading.remove(key)
                    readyCache.clear()
                    readyCache[key] = ReadyStamp(now, ok)
                }
                LogBus.log(TAG, "백그라운드 모델 다운로드 ${if (ok) "완료" else "실패"} ($sourceTag→$targetTag)")
            }
        }, "mlkit-model-download").apply { isDaemon = true }.start()
    }

    /** 필요한 언어 모델을 모두 받습니다(명시적 다운로드용 — 실시간 경로에서는 쓰지 않음). */
    fun downloadLanguages(codes: Collection<String>, timeoutMs: Long): Boolean {
        val tags = LinkedHashSet<String>()
        for (code in codes) {
            val tag = LocalTranslatePolicy.mlKitTag(code)
            if (tag.isNotEmpty()) tags.add(tag)
        }
        if (tags.isEmpty()) return true
        val ok = downloadTagSet(tags, timeoutMs)
        synchronized(lock) { readyCache.clear(); backgroundRequested.clear() }
        return ok
    }

    /**
     * 설정 패널의 ML Kit 모델 상태 한 줄.
     * auto 면 주요 원문 언어(일본어·영어) 모델 상태를 함께 보여준다.
     */
    suspend fun statusLine(sourceCode: String, targetCode: String = "ko"): String = withContext(Dispatchers.IO) {
        val src = LocalTranslatePolicy.normalizeLang(sourceCode)
        if (src == LocalTranslatePolicy.AUTO) {
            val parts = listOf("ja", "en", "zh").map { code ->
                val ready = isReady(code, targetCode)
                val dl = isDownloading(code, targetCode)
                LocalTranslatePolicy.statusText(code, targetCode, ready, dl).removePrefix("ML Kit ")
            }
            "ML Kit: " + parts.joinToString(" · ")
        } else {
            LocalTranslatePolicy.statusText(src, targetCode, isReady(src, targetCode), isDownloading(src, targetCode))
        }
    }

    private fun keyOf(sourceTag: String, targetTag: String): String = "$sourceTag>$targetTag"

    private fun isReadyTags(source: String, target: String, now: Long): Boolean {
        val key = keyOf(source, target)
        synchronized(lock) {
            val stamp = readyCache[key]
            if (stamp != null && now - stamp.at in 0..LocalTranslatePolicy.READY_TTL_MS) return stamp.ready
        }
        val downloaded = downloadedTags()
        val ready = LocalTranslatePolicy.requiredTags(source, target).all { it in downloaded }
        synchronized(lock) { readyCache[key] = ReadyStamp(now, ready) }
        return ready
    }

    private fun downloadedTags(): Set<String> = runCatching {
        Tasks.await(
            RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java),
            LocalTranslatePolicy.CHECK_TIMEOUT_MS,
            TimeUnit.MILLISECONDS
        ).map { it.language }.toSet()
    }.getOrNull() ?: emptySet()

    private fun downloadTagSet(tags: Set<String>, timeoutMs: Long): Boolean {
        if (tags.isEmpty()) return true
        val downloaded = downloadedTags()
        val missing = tags - downloaded
        if (missing.isEmpty()) return true
        val perLanguageTimeout = (timeoutMs / missing.size).coerceAtLeast(5_000L)
        val manager = RemoteModelManager.getInstance()
        var allOk = true
        for (tag in missing) {
            val model = TranslateRemoteModel.Builder(tag).build()
            val result = runCatching {
                Tasks.await(
                    manager.download(model, DownloadConditions.Builder().build()),
                    perLanguageTimeout,
                    TimeUnit.MILLISECONDS
                )
            }
            if (result.isFailure) allOk = false
        }
        return allOk
    }

    private fun clientFor(source: String, target: String): MlKitTranslator? {
        val key = keyOf(source, target)
        synchronized(lock) { clients[key]?.let { return it } }
        return try {
            val sourceLanguage = TranslateLanguage.fromLanguageTag(source) ?: return null
            val targetLanguage = TranslateLanguage.fromLanguageTag(target) ?: return null
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(sourceLanguage)
                .setTargetLanguage(targetLanguage)
                .build()
            val client = Translation.getClient(options)
            synchronized(lock) { clients[key] = client }
            client
        } catch (e: Exception) {
            null
        }
    }

    private fun invalidate(source: String, target: String) {
        synchronized(lock) {
            readyCache.remove(keyOf(source, target))
            readyCache.remove(keyOf(target, source))
        }
    }
}
