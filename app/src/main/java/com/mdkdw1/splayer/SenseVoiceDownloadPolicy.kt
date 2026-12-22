package com.mdkdw1.splayer

/**
 * v0.9.10: WorkManager 기반 SenseVoice 모델 다운로드 순수 정책(Android/WorkManager 타입 없음 → JVM 단위 테스트 가능).
 *
 * - 고유 작업 이름([UNIQUE_WORK_NAME]) + `ExistingWorkPolicy.KEEP` 으로 중복 다운로드 방지
 * - `NetworkType.CONNECTED` 제약 + 지수 백오프([INITIAL_BACKOFF_MS] 시작)
 * - 실패 원인(retryable)과 시도 횟수([MAX_ATTEMPTS])로 `Result.retry()` / `Result.failure()` 판정
 * - WorkManager `setProgress` 호출 스로틀(DB 쓰기 최소화, 단계 변경·완료는 즉시)
 * - WorkInfo 스냅샷 선택 로직(앱 재시작 시 진행 중/완료 작업 상태 복원)
 */
object SenseVoiceDownloadPolicy {

    const val UNIQUE_WORK_NAME = "sensevoice_model_download"
    const val WORK_TAG = "sensevoice-model-download"
    const val NOTIFICATION_CHANNEL_ID = "splayer_model_download"
    const val NOTIFICATION_CHANNEL_NAME = "S-Player 모델 다운로드"
    const val NOTIFICATION_ID = 4202

    /** 최초 재시도 백오프(30초) — 이후 지수적으로 증가(30s → 60s → 120s …). */
    const val INITIAL_BACKOFF_MS = 30_000L

    /** 최초 실행 포함 총 시도 횟수 상한. */
    const val MAX_ATTEMPTS = 5

    // ===== WorkManager Data 키 — 진행률(WorkInfo.progress) =====
    const val KEY_FRACTION = "fraction"
    const val KEY_DOWNLOADED_BYTES = "downloadedBytes"
    const val KEY_TOTAL_BYTES = "totalBytes"
    const val KEY_STAGE = "stage"            // SenseVoiceModelManager.Stage.name
    const val KEY_MESSAGE = "message"
    const val KEY_UPDATED_AT = "updatedAt"

    // ===== WorkManager Data 키 — 결과(WorkInfo.outputData) =====
    const val KEY_SUCCESS = "success"
    const val KEY_CANCELLED = "cancelled"
    const val KEY_ERROR = "error"
    const val KEY_RETRYABLE = "retryable"
    const val KEY_INSTALLED_BYTES = "installedBytes"
    const val KEY_PARTIAL_BYTES = "partialBytes"

    /** 진행률 Data 를 다시 쓸 최소 간격(ms). */
    const val PROGRESS_MIN_INTERVAL_MS = 250L

    /** 진행률 Data 를 다시 쓸 최소 변화량(전체 대비 비율). */
    const val PROGRESS_MIN_FRACTION_DELTA = 0.005f

    enum class Outcome { SUCCESS, RETRY, FAILURE }

    /** WorkInfo.State 를 Android 의존 없이 옮긴 상태. */
    enum class Phase { IDLE, ENQUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }

    data class Snapshot(
        val workId: String = "",
        val phase: Phase = Phase.IDLE,
        val runAttemptCount: Int = 0,
        val fraction: Float = 0f,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES,
        val stage: String = "",
        val message: String = "",
        val error: String? = null,
        val cancelled: Boolean = false,
        val installedBytes: Long = 0L,
        val partialBytes: Long = 0L,
        val updatedAt: Long = 0L
    ) {
        /** 현재 실행 중이거나 실행 대기 중(제약 충족 대기 포함). */
        val active: Boolean get() = phase == Phase.ENQUEUED || phase == Phase.RUNNING
    }

    /**
     * Worker 결과 판정.
     * - success → SUCCESS
     * - cancelled(사용자 취소/중지) → FAILURE (실제 작업 상태는 WorkManager 가 CANCELLED 로 기록)
     * - retryable 이고 시도 횟수가 남아 있으면 → RETRY (Result.retry())
     * - 그 외(저장 공간 부족, HTTP 4xx, SHA-256 불일치 등) → FAILURE
     */
    fun decideOutcome(
        success: Boolean,
        cancelled: Boolean,
        retryable: Boolean,
        runAttemptCount: Int,
        maxAttempts: Int = MAX_ATTEMPTS
    ): Outcome = when {
        success -> Outcome.SUCCESS
        cancelled -> Outcome.FAILURE
        retryable && runAttemptCount + 1 < maxAttempts -> Outcome.RETRY
        else -> Outcome.FAILURE
    }

    /** HTTP 응답 코드가 일시 오류(재시도 가치 있음)인지 — 408 요청 시간 초과, 429 한도 초과, 5xx 서버 오류. */
    fun isRetryableHttpCode(code: Int): Boolean = code == 408 || code == 429 || code >= 500

    /**
     * 진행률 WorkManager Data 를 갱신할지 판단한다.
     * - 최초 emit / 단계 변경 / 100% 도달 → 즉시
     * - 그 외엔 최소 간격([PROGRESS_MIN_INTERVAL_MS])을 지키고,
     *   진행률이 [PROGRESS_MIN_FRACTION_DELTA] 이상 변했거나 메시지가 바뀐 경우에만.
     */
    fun shouldEmitProgress(
        hasEmitted: Boolean,
        prevFraction: Float,
        newFraction: Float,
        prevStage: String,
        newStage: String,
        prevMessage: String,
        newMessage: String,
        elapsedMs: Long
    ): Boolean {
        if (!hasEmitted) return true
        if (newFraction >= 1f && prevFraction < 1f) return true
        if (newStage != prevStage) return true
        if (elapsedMs < PROGRESS_MIN_INTERVAL_MS) return false
        if (newFraction - prevFraction >= PROGRESS_MIN_FRACTION_DELTA) return true
        return newMessage != prevMessage
    }

    /**
     * 같은 고유 작업 이름으로 쌓인 스냅샷 중 UI 에 보여줄 하나를 고른다.
     * 우선순위: 1) 활성(ENQUEUED/RUNNING)  2) [savedWorkId] 와 일치  3) updatedAt 최신  4) 목록 마지막.
     */
    fun selectSnapshot(snapshots: List<Snapshot>, savedWorkId: String?): Snapshot? {
        if (snapshots.isEmpty()) return null
        snapshots.lastOrNull { it.active }?.let { return it }
        if (!savedWorkId.isNullOrEmpty()) {
            snapshots.lastOrNull { it.workId == savedWorkId }?.let { return it }
        }
        snapshots.maxByOrNull { it.updatedAt }?.let { if (it.updatedAt > 0L) return it }
        return snapshots.last()
    }

    /** 이미 진행 중인 다운로드가 있으면 새 시작 요청을 무시한다(중복 실행 방지). */
    fun shouldIgnoreStart(downloading: Boolean, activeWork: Boolean): Boolean = downloading || activeWork

    /** 진행률 Data 가 비어 있을 때 파일 크기로 계산하는 폴백 진행률. */
    fun fallbackFraction(partialBytes: Long, installedBytes: Long): Float {
        if (installedBytes > 0L) return 1f
        if (partialBytes <= 0L) return 0f
        return (partialBytes.toDouble() / SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES.toDouble())
            .toFloat().coerceIn(0f, 1f)
    }
}
