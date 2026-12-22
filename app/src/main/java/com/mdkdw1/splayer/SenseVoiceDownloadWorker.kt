package com.mdkdw1.splayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * v0.9.10: SenseVoice 오프라인 STT 모델(약 156MB) 다운로드를 WorkManager 로 옮긴 CoroutineWorker.
 *
 * - 앱이 백그라운드로 가거나 화면/프로세스가 사라져도 WorkManager 가 작업을 유지·재개한다.
 * - `NetworkType.CONNECTED` 제약: 네트워크가 끊기면 WorkManager 가 작업을 멈추고 연결되면 다시 실행.
 * - 일시 오류는 `Result.retry()` + `BackoffPolicy.EXPONENTIAL`(30초 시작), 최대 [SenseVoiceDownloadPolicy.MAX_ATTEMPTS] 회.
 * - 기존 [SenseVoiceModelManager] 의 이어받기(HTTP Range `.part`), SHA-256 검증, `.tmp` → 원자적 rename,
 *   스트리밍 압축 해제 로직은 그대로 재사용한다(핵심 기능 무변경).
 * - 진행률은 스로틀해서 `setProgress(Data)` 로 기록 → UI 는 `WorkManager.getWorkInfosForUniqueWorkFlow` 로
 *   앱 재시작 후에도 상태·진행률을 복원한다.
 * - 장시간 다운로드를 위해 포그라운드 서비스(dataSync)로 실행하며, 백그라운드 FGS 제한 등으로 실패하면
 *   일반 백그라운드 작업으로 계속 진행한다.
 */
class SenseVoiceDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        LogBus.log(TAG, "WorkManager 시작: 시도 ${runAttemptCount + 1}/${SenseVoiceDownloadPolicy.MAX_ATTEMPTS}")

        var foregroundActive = false
        try {
            setForeground(buildForegroundInfo(null))
            foregroundActive = true
        } catch (e: Throwable) {
            // Android 12+ 백그라운드 FGS 시작 제한, 알림 권한 등 — 일반 백그라운드 작업으로 계속한다.
            LogBus.log(TAG, "포그라운드 전환 실패(백그라운드로 계속): ${e.message ?: e.javaClass.simpleName}")
        }

        var hasEmitted = false
        var lastEmitAt = 0L
        var lastFraction = 0f
        var lastStage = ""
        var lastMessage = ""
        var lastNotifAt = 0L
        var lastNotifStage = ""

        val result: SenseVoiceModelManager.DownloadResult = try {
            SenseVoiceModelManager.download(ctx) { p ->
                val now = SystemClock.elapsedRealtime()
                val fraction = p.fraction.coerceIn(0f, 1f)
                val stageName = p.stage.name
                if (SenseVoiceDownloadPolicy.shouldEmitProgress(
                        hasEmitted = hasEmitted,
                        prevFraction = lastFraction,
                        newFraction = fraction,
                        prevStage = lastStage,
                        newStage = stageName,
                        prevMessage = lastMessage,
                        newMessage = p.message,
                        elapsedMs = now - lastEmitAt
                    )
                ) {
                    hasEmitted = true
                    lastEmitAt = now
                    lastFraction = fraction
                    lastStage = stageName
                    lastMessage = p.message
                    val data = Data.Builder()
                        .putFloat(SenseVoiceDownloadPolicy.KEY_FRACTION, fraction)
                        .putLong(SenseVoiceDownloadPolicy.KEY_DOWNLOADED_BYTES, p.downloadedBytes)
                        .putLong(SenseVoiceDownloadPolicy.KEY_TOTAL_BYTES, p.totalBytes)
                        .putString(SenseVoiceDownloadPolicy.KEY_STAGE, stageName)
                        .putString(SenseVoiceDownloadPolicy.KEY_MESSAGE, p.message)
                        .putLong(SenseVoiceDownloadPolicy.KEY_UPDATED_AT, System.currentTimeMillis())
                        .build()
                    try {
                        setProgressAsync(data)
                    } catch (_: Throwable) {
                    }
                    if (foregroundActive && (now - lastNotifAt >= NOTIFICATION_UPDATE_INTERVAL_MS || stageName != lastNotifStage)) {
                        lastNotifAt = now
                        lastNotifStage = stageName
                        try {
                            setForegroundAsync(buildForegroundInfo(p))
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            LogBus.log(TAG, "다운로드 예외: ${e.message ?: e.javaClass.simpleName}")
            SenseVoiceModelManager.DownloadResult(false, error = e.message ?: "다운로드 실패", retryable = true)
        }

        val st = SenseVoiceModelManager.state(ctx)
        val output = Data.Builder()
            .putBoolean(SenseVoiceDownloadPolicy.KEY_SUCCESS, result.success)
            .putBoolean(SenseVoiceDownloadPolicy.KEY_CANCELLED, result.cancelled)
            .putString(SenseVoiceDownloadPolicy.KEY_ERROR, result.error)
            .putBoolean(SenseVoiceDownloadPolicy.KEY_RETRYABLE, result.retryable)
            .putLong(SenseVoiceDownloadPolicy.KEY_INSTALLED_BYTES, st.totalInstalledBytes)
            .putLong(SenseVoiceDownloadPolicy.KEY_PARTIAL_BYTES, st.partialBytes)
            .putLong(SenseVoiceDownloadPolicy.KEY_UPDATED_AT, System.currentTimeMillis())
            .build()

        // 제약(네트워크 등) 변경으로 WorkManager 가 중지한 경우 — 부분 파일은 남아 있으므로 다시 시도한다.
        // 사용자 취소(cancelUniqueWork)인 경우 WorkManager 가 이미 CANCELLED 상태로 확정한다.
        if (isStopped) {
            LogBus.log(TAG, "중지됨(제약/취소) — 부분 파일 유지: ${SenseVoiceModelSpec.formatMb(st.partialBytes)}")
            return Result.retry()
        }

        return when (SenseVoiceDownloadPolicy.decideOutcome(
            success = result.success,
            cancelled = result.cancelled,
            retryable = result.retryable,
            runAttemptCount = runAttemptCount
        )) {
            SenseVoiceDownloadPolicy.Outcome.SUCCESS -> {
                LogBus.log(TAG, "완료: 설치 ${SenseVoiceModelSpec.formatMb(st.totalInstalledBytes)}")
                Result.success(output)
            }
            SenseVoiceDownloadPolicy.Outcome.RETRY -> {
                LogBus.log(
                    TAG,
                    "재시도 예약(시도 ${runAttemptCount + 1}/${SenseVoiceDownloadPolicy.MAX_ATTEMPTS}): ${result.error}"
                )
                Result.retry()
            }
            SenseVoiceDownloadPolicy.Outcome.FAILURE -> {
                LogBus.log(TAG, "실패: ${result.error ?: if (result.cancelled) "취소됨" else "알 수 없음"}")
                Result.failure(output)
            }
        }
    }

    private fun buildForegroundInfo(progress: SenseVoiceModelManager.Progress?): ForegroundInfo {
        val ctx = applicationContext
        ensureNotificationChannel(ctx)
        val pct = ((progress?.fraction ?: 0f) * 100f).toInt().coerceIn(0, 100)
        val text = progress?.message?.takeIf { it.isNotBlank() } ?: "다운로드 준비 중..."
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(ctx, SenseVoiceDownloadPolicy.NOTIFICATION_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx)
        }
        val notification: Notification = builder
            .setContentTitle("SenseVoice 모델 다운로드 중 ($pct%)")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(contentPendingIntent(ctx))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                SenseVoiceDownloadPolicy.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(SenseVoiceDownloadPolicy.NOTIFICATION_ID, notification)
        }
    }

    private fun contentPendingIntent(ctx: Context): PendingIntent? {
        return try {
            val intent = Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags = flags or PendingIntent.FLAG_IMMUTABLE
            PendingIntent.getActivity(ctx, SenseVoiceDownloadPolicy.NOTIFICATION_ID, intent, flags)
        } catch (_: Throwable) {
            null
        }
    }

    private fun ensureNotificationChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            val mgr = ctx.getSystemService(NotificationManager::class.java)
            if (mgr != null && mgr.getNotificationChannel(SenseVoiceDownloadPolicy.NOTIFICATION_CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        SenseVoiceDownloadPolicy.NOTIFICATION_CHANNEL_ID,
                        SenseVoiceDownloadPolicy.NOTIFICATION_CHANNEL_NAME,
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "SenseVoiceWork"
        private const val NOTIFICATION_UPDATE_INTERVAL_MS = 1_000L
    }
}

/**
 * SenseVoice 다운로드 WorkManager 진입점 — 요청 생성/등록/취소/관찰 유틸.
 */
object SenseVoiceDownloadWork {

    private const val TAG = "SenseVoiceWork"
    private const val PREFS_NAME = "sensevoice_download_work"
    private const val KEY_SAVED_WORK_ID = "last_work_id"

    /**
     * WorkManager 요청:
     * - `NetworkType.CONNECTED` 제약(네트워크 끊김 시 대기 → 연결되면 자동 재개)
     * - `BackoffPolicy.EXPONENTIAL` 30초 시작
     * - 고유 태그([SenseVoiceDownloadPolicy.WORK_TAG])
     */
    fun buildRequest(): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<SenseVoiceDownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                SenseVoiceDownloadPolicy.INITIAL_BACKOFF_MS,
                TimeUnit.MILLISECONDS
            )
            .addTag(SenseVoiceDownloadPolicy.WORK_TAG)
            .build()

    /**
     * 고유 작업 이름 + `ExistingWorkPolicy.KEEP` — 진행 중인 다운로드가 있으면 아무것도 하지 않아
     * 중복 다운로드/중복 실행을 막는다.
     */
    fun enqueue(context: Context) {
        val app = context.applicationContext
        try {
            val wm = WorkManager.getInstance(app)
            val op = wm.enqueueUniqueWork(
                SenseVoiceDownloadPolicy.UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                buildRequest()
            )
            // KEEP 으로 기존 작업이 유지된 경우에도 그 작업의 ID 가 돌아온다 → UI 복원용으로 저장.
            op.result.addListener(
                {
                    try {
                        saveWorkId(app, op.result.get().toString())
                    } catch (_: Throwable) {
                    }
                },
                Executor { it.run() }
            )
        } catch (e: Throwable) {
            LogBus.log(TAG, "WorkManager 등록 실패: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun cancel(context: Context) {
        try {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(SenseVoiceDownloadPolicy.UNIQUE_WORK_NAME)
        } catch (e: Throwable) {
            LogBus.log(TAG, "WorkManager 취소 실패: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 앱 시작 시에도 진행 중/완료 작업 상태를 복원할 수 있도록 고유 작업의 상태 Flow 를 관찰한다. */
    fun observe(context: Context): Flow<List<SenseVoiceDownloadPolicy.Snapshot>> =
        WorkManager.getInstance(context.applicationContext)
            .getWorkInfosForUniqueWorkFlow(SenseVoiceDownloadPolicy.UNIQUE_WORK_NAME)
            .map { infos -> infos.map { it.toSnapshot() } }

    fun savedWorkId(context: Context): String? = try {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SAVED_WORK_ID, null)
    } catch (_: Throwable) {
        null
    }

    fun saveWorkId(context: Context, id: String) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SAVED_WORK_ID, id)
                .apply()
        } catch (_: Throwable) {
        }
    }

    /** WorkInfo → 정책 스냅샷(진행률 Data + 결과 Data + 상태). */
    internal fun WorkInfo.toSnapshot(): SenseVoiceDownloadPolicy.Snapshot {
        val phase = when (state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> SenseVoiceDownloadPolicy.Phase.ENQUEUED
            WorkInfo.State.RUNNING -> SenseVoiceDownloadPolicy.Phase.RUNNING
            WorkInfo.State.SUCCEEDED -> SenseVoiceDownloadPolicy.Phase.SUCCEEDED
            WorkInfo.State.FAILED -> SenseVoiceDownloadPolicy.Phase.FAILED
            WorkInfo.State.CANCELLED -> SenseVoiceDownloadPolicy.Phase.CANCELLED
            else -> SenseVoiceDownloadPolicy.Phase.IDLE
        }
        val prog = progress
        val out = outputData
        val updatedAt = maxOf(
            prog.getLong(SenseVoiceDownloadPolicy.KEY_UPDATED_AT, 0L),
            out.getLong(SenseVoiceDownloadPolicy.KEY_UPDATED_AT, 0L)
        )
        val totalFromProgress = prog.getLong(SenseVoiceDownloadPolicy.KEY_TOTAL_BYTES, 0L)
        return SenseVoiceDownloadPolicy.Snapshot(
            workId = id.toString(),
            phase = phase,
            runAttemptCount = runAttemptCount,
            fraction = prog.getFloat(SenseVoiceDownloadPolicy.KEY_FRACTION, 0f).coerceIn(0f, 1f),
            downloadedBytes = prog.getLong(SenseVoiceDownloadPolicy.KEY_DOWNLOADED_BYTES, 0L),
            totalBytes = if (totalFromProgress > 0L) totalFromProgress else SenseVoiceModelSpec.TOTAL_DOWNLOAD_BYTES,
            stage = prog.getString(SenseVoiceDownloadPolicy.KEY_STAGE) ?: "",
            message = prog.getString(SenseVoiceDownloadPolicy.KEY_MESSAGE) ?: "",
            error = out.getString(SenseVoiceDownloadPolicy.KEY_ERROR),
            cancelled = out.getBoolean(SenseVoiceDownloadPolicy.KEY_CANCELLED, false),
            installedBytes = out.getLong(SenseVoiceDownloadPolicy.KEY_INSTALLED_BYTES, 0L),
            partialBytes = out.getLong(SenseVoiceDownloadPolicy.KEY_PARTIAL_BYTES, 0L),
            updatedAt = updatedAt
        )
    }
}
