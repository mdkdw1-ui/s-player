package com.mdkdw1.splayer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object WhisperBridge {
    private const val TAG = "WhisperBridge"

    @Volatile
    private var libraryLoaded = false

    init {
        loadLibrary()
    }

    @Synchronized
    private fun loadLibrary(): Boolean {
        if (libraryLoaded) return true
        libraryLoaded = try {
            System.loadLibrary("splayer_whisper")
            LogBus.log(TAG, "라이브러리 로드 완료")
            true
        } catch (t: Throwable) {
            // 지원하지 않는 ABI 등에서 라이브러리 로드 실패로 앱 전체가 죽지 않도록 방어한다.
            LogBus.log(TAG, "라이브러리 로드 실패: ${t.message}")
            false
        }
        return libraryLoaded
    }

    interface SegmentCallback {
        fun onSegment(startMs: Long, endMs: Long, text: String)
        fun onProgress(percent: Int)
        fun onComplete()
        fun onLog(msg: String)
        fun onLanguage(langCode: String) = Unit   // 기본 no-op
    }

    external fun nativeSystemInfo(): String
    external fun nativeInit(modelPath: String): Long
    external fun nativeRelease(ctxPtr: Long)
    external fun nativeTranscribe(
        ctxPtr: Long,
        wavPath: String,
        lang: String,
        threads: Int,
        callback: SegmentCallback
    ): Int

    suspend fun transcribe(
        modelPath: String,
        wavPath: String,
        language: String = "auto",
        threads: Int = 4,
        callback: SegmentCallback
    ): Boolean = withContext(Dispatchers.Default) {
        if (!loadLibrary()) return@withContext false
        LogBus.log(TAG, "init 시작 (threads=$threads)")
        val ctx = try {
            nativeInit(modelPath)
        } catch (e: Throwable) {
            LogBus.log(TAG, "nativeInit 예외: ${e.message}")
            0L
        }
        if (ctx == 0L) {
            LogBus.log(TAG, "모델 로드 실패")
            return@withContext false
        }
        LogBus.log(TAG, "init 완료")
        try {
            val ret = nativeTranscribe(ctx, wavPath, language, threads, callback)
            LogBus.log(TAG, "transcribe 종료 ret=$ret")
            ret == 0
        } catch (e: Throwable) {
            LogBus.log(TAG, "transcribe 예외: ${e.message}")
            false
        } finally {
            try {
                nativeRelease(ctx)
            } catch (e: Throwable) {
                LogBus.log(TAG, "release 예외: ${e.message}")
            }
            LogBus.log(TAG, "release 완료")
        }
    }
}
