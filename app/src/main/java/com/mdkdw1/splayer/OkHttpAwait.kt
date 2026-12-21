package com.mdkdw1.splayer

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * v0.9.8: OkHttp [Call] 을 코루틴 취소와 연동해 기다린다.
 *
 * 기존 `execute()` 는 블로킹이라 번역 타임아웃으로 코루틴이 취소돼도 HTTP 호출이
 * read 타임아웃까지 스레드를 붙잡고 있었다. 이 확장은 취소 시 실제 Call 도 abort 해
 * 실시간 자막에서 오래된 요청이 큐·스레드를 막지 않게 한다.
 */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        try {
            cancel()
        } catch (_: Throwable) {
        }
    }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response)
            else try {
                response.close()
            } catch (_: Throwable) {
            }
        }
    })
}
