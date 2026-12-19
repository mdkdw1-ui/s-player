package com.mdkdw1.splayer

/**
 * v0.9.1: WebView `shouldInterceptRequest` / JS 브리지처럼 여러 스레드에서 동시에 불릴 수 있는
 * 스트림 감지 콜백을 하나의 락으로 직렬화해 선택 상태를 갱신하는 조정기.
 *
 * 실제 상태([PlayerViewModel] 의 `_detectedMediaUrl` / `_detectedAudioUrl`)는 호출자가 읽기/쓰기 람다로
 * 넘겨주고, 이 조정기는 순수 Kotlin 으로 락 안에서 `classifyStream` → `selectionAfterDetection` →
 * 변경분만 쓰기 를 수행한다. Android 의존이 없어 JVM 단위 테스트로 동시성을 검증한다.
 */
object MediaDetectionCoordinator {

    /** 감지 한 건의 처리 결과. */
    data class Outcome(
        val selection: MediaUrlUtils.StreamSelection,
        val info: MediaUrlUtils.MediaStreamInfo,
        val changedVideo: Boolean,
        val changedAudio: Boolean,
        /** 본편 비디오가 이미 있을 때 무시된 루프 영상인지. */
        val ignoredLoop: Boolean
    )

    /**
     * [lock] 으로 동기화하여 [rawUrl] 감지 결과를 [current] → [next] 로 반영한다.
     * - 미디어가 아니거나 비어 있으면 null.
     * - 선택이 바뀐 경우에만 [write] 를 호출한다.
     * - 선택이 그대로면 [Outcome.changedVideo] / [Outcome.changedAudio] 가 false.
     */
    fun detect(
        lock: Any,
        current: () -> MediaUrlUtils.StreamSelection,
        write: (MediaUrlUtils.StreamSelection) -> Unit,
        rawUrl: String?
    ): Outcome? {
        val raw = rawUrl?.trim().orEmpty()
        if (raw.isEmpty()) return null
        synchronized(lock) {
            val info = MediaUrlUtils.classifyStream(raw)
            if (!info.isMedia) return null
            val cur = current()
            val next = MediaUrlUtils.selectionAfterDetection(cur, raw)
            val changedVideo = next.videoUrl != cur.videoUrl
            val changedAudio = next.audioUrl != cur.audioUrl
            if (!changedVideo && !changedAudio) {
                val ignoredLoop = info.isLoop && cur.videoUrl != null
                return Outcome(next, info, false, false, ignoredLoop)
            }
            try {
                write(next)
            } catch (t: Throwable) {
                // 쓰기 실패 시 상태를 바꾸지 않은 것으로 돌려준다.
                return Outcome(cur, info, false, false, false)
            }
            return Outcome(next, info, changedVideo, changedAudio, false)
        }
    }
}
