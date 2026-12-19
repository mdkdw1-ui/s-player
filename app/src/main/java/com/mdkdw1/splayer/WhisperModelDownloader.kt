package com.mdkdw1.splayer

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

object WhisperModelDownloader {

    private const val TAG = "WhisperModelDL"

    private val client: OkHttpClient by lazy {
        HttpClient.newBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(600, TimeUnit.SECONDS)
            .build()
    }

    /** 모델 파일 경로 (JNI 용, 캐시에 복사본) */
    fun modelFile(context: Context, model: WhisperModel): File =
        File(context.cacheDir, "ggml-${model.id}.bin")

    /** 모델 설치 여부 (SAF 저장소 확인) */
    fun isInstalled(context: Context, model: WhisperModel): Boolean {
        return WhisperModelStorage.exists(context, model)
    }

    /**
     * 모델 다운로드 → SAF 폴더 (Download/SPlayer/models/) 에 저장
     * 다운로드 완료 후 캐시에도 복사 (JNI 가 file path 요구)
     */
    suspend fun download(
        context: Context,
        model: WhisperModel,
        onProgress: (Float) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        var targetDoc: DocumentFile? = null
        try {
            if (!WhisperModelStorage.isFolderReady(context)) {
                LogBus.log(TAG, "저장 폴더 미지정")
                return@withContext false
            }

            if (WhisperModelStorage.exists(context, model)) {
                LogBus.log(TAG, "이미 존재: ${model.id}")
                // 캐시에도 복사 (없으면)
                WhisperModelStorage.copyToCache(context, model)
                onProgress(1f)
                return@withContext true
            }

            val doc = getOrCreateModelFileForOverwrite(context, model)
            if (doc == null) {
                LogBus.log(TAG, "파일 생성 실패")
                return@withContext false
            }
            targetDoc = doc

            LogBus.log(TAG, "다운로드 시작: ${model.id} (${model.sizeMb}MB)")

            val req = Request.Builder()
                .url(model.url)
                .header("User-Agent", "SPlayer/1.0")
                .build()

            var success = false
            var incompleteReason: String? = null
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    LogBus.log(TAG, "HTTP ${resp.code}")
                    incompleteReason = "HTTP ${resp.code}"
                    return@use
                }
                val body = resp.body
                if (body == null) {
                    incompleteReason = "빈 응답"
                    return@use
                }
                val total = body.contentLength()
                var read = 0L

                context.contentResolver.openOutputStream(doc.uri, "wt")?.use { output ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            read += n
                            if (total > 0) onProgress((read.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                } ?: run {
                    incompleteReason = "출력 스트림 열기 실패"
                    return@use
                }

                if (total > 0 && read != total) {
                    incompleteReason = "용량 불일치 ($read/$total)"
                } else if (read <= 1_000_000) {
                    incompleteReason = "파일이 너무 작음 ($read bytes)"
                } else {
                    success = true
                }
            }

            if (!success) {
                LogBus.log(TAG, "다운로드 실패: ${incompleteReason ?: "알 수 없음"}")
                // 부분 파일이 남아 설치된 것처럼 보이는 문제를 막는다.
                try { targetDoc?.delete() } catch (_: Exception) {}
                return@withContext false
            }

            LogBus.log(TAG, "다운로드 완료: ${targetDoc?.length() ?: 0} bytes")

            // 캐시에 복사 (JNI 용)
            WhisperModelStorage.copyToCache(context, model)

            onProgress(1f)
            true
        } catch (e: Exception) {
            LogBus.log(TAG, "실패: ${e.message}")
            try { targetDoc?.delete() } catch (_: Exception) {}
            false
        }
    }

    /** 기존에 남아 있을 수 있는 부분 파일을 지우고 새 DocumentFile 을 만든다. */
    private fun getOrCreateModelFileForOverwrite(context: Context, model: WhisperModel): DocumentFile? {
        val dir = WhisperModelStorage.getModelsDir(context, createIfMissing = true) ?: return null
        val fileName = "ggml-${model.id}.bin"
        dir.findFile(fileName)?.let { existing ->
            try { existing.delete() } catch (_: Exception) {}
        }
        return dir.createFile("application/octet-stream", fileName)
    }

    suspend fun delete(context: Context, model: WhisperModel): Boolean =
        withContext(Dispatchers.IO) {
            var ok = false
            // SAF 파일 삭제
            WhisperModelStorage.getModelsDir(context, createIfMissing = false)
                ?.findFile("ggml-${model.id}.bin")?.let { if (it.delete()) ok = true }
            // 캐시 파일 삭제
            val cache = File(context.cacheDir, "ggml-${model.id}.bin")
            if (cache.exists()) cache.delete()
            ok
        }
}
