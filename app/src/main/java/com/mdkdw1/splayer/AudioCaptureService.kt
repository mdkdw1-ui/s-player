package com.mdkdw1.splayer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RequiresApi(Build.VERSION_CODES.Q)
class AudioCaptureService : Service() {

    companion object {
        const val CHANNEL_ID = "splayer_capture"
        const val NOTIF_ID = 1001

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        var onSamples: ((FloatArray, Int) -> Unit)? = null
        var onLevel: ((Float) -> Unit)? = null      // RMS(증폭 후, 0~1)
        var onRawLevel: ((Float) -> Unit)? = null   // RMS(원본, 0~1)
        @Volatile var isRunning: Boolean = false
            private set

        // AGC 파라미터
        private const val TARGET_RMS = 0.12f        // 목표 RMS (약 -18dB)
        private const val MIN_RMS_TO_GAIN = 0.0015f // 이보다 조용하면 증폭 안 함(무음 취급)
        private const val MAX_GAIN = 15f            // 최대 15배
        private const val SMOOTH = 0.3f             // 게인 스무딩 (0=즉시, 1=고정)

        private const val SAMPLE_RATE = 48000
    }

    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var captureJob: Job? = null

    // 스무딩된 게인 상태
    private var smoothGain = 1f
    private var lastLevelLogAt = 0L
    private var captureBufSize = 16384
    // RECORD_AUDIO 권한 없음 경고는 500ms 재시도 루프마다 반복하지 않고 한 번만 남긴다.
    private var recordPermissionWarned = false
    // 첫 번째 non-zero 오디오 프레임 수신을 로그로 확인했는지
    private var firstFrameLogged = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, -1) ?: -1
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode == -1 || resultData == null) {
            LogBus.log("CAP", "MediaProjection 결과 없음")
            stopSelf()
            return START_NOT_STICKY
        }

        // 이전 캡처가 남아 있으면 정리 (중복 startService 시 누수 방지)
        stopCapture()

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            mpm.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            LogBus.log("CAP", "MediaProjection 획득 실패: ${e.message}")
            null
        }
        if (projection == null) {
            LogBus.log("CAP", "MediaProjection 없음")
            stopSelf()
            return START_NOT_STICKY
        }
        mediaProjection = projection
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                LogBus.log("CAP", "MediaProjection 중지됨")
                stopCapture()
                stopSelf()
            }
        }, null)

        startCapture()
        return START_NOT_STICKY
    }

    /**
     * AudioPlaybackCapture 설정.
     * Android 는 캡처 가능한 usage 로 USAGE_MEDIA / USAGE_GAME / USAGE_UNKNOWN 만 허용하므로
     * 일반 브라우저·유튜브·OTT·음악·게임 앱의 소리가 모두 포함되도록 세 가지를 모두 등록한다.
     */
    private fun buildCaptureConfig(projection: MediaProjection): AudioPlaybackCaptureConfiguration =
        AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

    private fun openStartedRecord(projection: MediaProjection): AudioRecord? {
        // AudioPlaybackCapture 는 RECORD_AUDIO 런타임 권한이 없으면 AudioRecord 생성/초기화에 실패한다.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (!recordPermissionWarned) {
                recordPermissionWarned = true
                LogBus.log("CAP", "RECORD_AUDIO 권한 없음 — 오디오 캡처 불가")
                FloatingSubtitleService.setStatus("권한 필요")
            }
            return null
        }
        recordPermissionWarned = false

        val channelMask = AudioFormat.CHANNEL_IN_STEREO
        val encoding = AudioFormat.ENCODING_PCM_16BIT

        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, channelMask, encoding)
        // 1초 버퍼 대신 짧은 프레임(약 85ms)으로 읽어 실시간 자막 지연을 줄인다.
        val bufSize = maxOf(minBuf, 4096 * 2 * 2)
        captureBufSize = maxOf(bufSize, 16384)

        val config = try {
            buildCaptureConfig(projection)
        } catch (e: Exception) {
            LogBus.log("CAP", "캡처 설정 실패: ${e.message}")
            FloatingSubtitleService.setStatus("캡처 설정 오류")
            return null
        }

        val format = AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(channelMask)
            .build()

        val rec = try {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufSize)
                .setAudioPlaybackCaptureConfig(config)
                .build()
        } catch (e: Exception) {
            LogBus.log("CAP", "AudioRecord 생성 실패: ${e.message}")
            FloatingSubtitleService.setStatus(
                if (e is SecurityException) "권한 필요" else "캡처 생성 오류"
            )
            return null
        }

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            LogBus.log("CAP", "AudioRecord 초기화 실패")
            FloatingSubtitleService.setStatus("초기화 실패")
            try { rec.release() } catch (_: Exception) {}
            return null
        }

        try {
            rec.startRecording()
        } catch (e: Exception) {
            LogBus.log("CAP", "startRecording 실패: ${e.message}")
            FloatingSubtitleService.setStatus(
                if (e is SecurityException) "권한 필요" else "캡처 시작 실패"
            )
            try { rec.release() } catch (_: Exception) {}
            return null
        }
        firstFrameLogged = false
        FloatingSubtitleService.setStatus(null)
        LogBus.log("CAP", "AudioRecord 시작 성공 — ${SAMPLE_RATE}Hz stereo, 첫 오디오 프레임 대기")
        return rec
    }

    private fun startCapture() {
        val projection = mediaProjection ?: return
        isRunning = true
        smoothGain = 1f
        lastLevelLogAt = 0L
        recordPermissionWarned = false
        firstFrameLogged = false
        LogBus.log("CAP", "캡처 시작 sampleRate=$SAMPLE_RATE stereo, AGC on (미디어/게임/기타 앱 소리)")

        captureJob = scope.launch {
            var rec: AudioRecord? = null
            var consecutiveErrors = 0
            var buf = ByteArray(16384)

            while (isActive && isRunning) {
                if (rec == null) {
                    rec = try { openStartedRecord(projection) } catch (e: Throwable) {
                        LogBus.log("CAP", "레코더 준비 예외: ${e.message}")
                        null
                    }
                    audioRecord = rec
                    if (rec == null) {
                        // 레코더를 못 열어도 포기하지 않고 주기적으로 다시 시도한다(사용자가 중지할 때까지).
                        delay(500)
                        continue
                    }
                    buf = ByteArray(captureBufSize)
                    consecutiveErrors = 0
                }

                val n = try {
                    rec.read(buf, 0, buf.size)
                } catch (e: Throwable) {
                    LogBus.log("CAP", "AudioRecord.read 예외: ${e.message}")
                    -1
                }

                if (n < 0) {
                    consecutiveErrors++
                    if (consecutiveErrors == 1 || consecutiveErrors % 10 == 0) {
                        LogBus.log("CAP", "AudioRecord.read 오류($n) → 복구 재시도 $consecutiveErrors (캡처 유지)")
                    }
                    delay(minOf(2000L, 150L * consecutiveErrors))
                    if (consecutiveErrors >= 3) {
                        // 3회 연속 오류면 레코더를 닫고 다음 루프에서 새로 연다.
                        try { rec.stop() } catch (_: Throwable) {}
                        try { rec.release() } catch (_: Throwable) {}
                        rec = null
                        audioRecord = null
                    }
                    continue
                }
                consecutiveErrors = 0
                if (n == 0) {
                    delay(5)
                    continue
                }

                try {
                    handlePcm(buf, n)
                } catch (e: Throwable) {
                    // 한 청크 처리 예외가 캡처 루프를 죽이지 않게 한다.
                    LogBus.log("CAP", "오디오 처리 예외(무시하고 계속): ${e.message}")
                }
            }
        }
    }

    private fun handlePcm(buf: ByteArray, n: Int) {
        val bytes = (n / 4) * 4   // stereo 16bit 프레임 경계 정렬
        if (bytes <= 0) return

        val shorts = ByteBuffer.wrap(buf, 0, bytes)
            .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = shorts.remaining() / 2
        if (frames <= 0) return
        val raw = FloatArray(frames)
        for (i in 0 until frames) {
            val l = shorts.get(i * 2).toFloat() / 32768f
            val r = shorts.get(i * 2 + 1).toFloat() / 32768f
            raw[i] = (l + r) * 0.5f
        }

        // 원본 RMS
        val rawRms = rms(raw)
        try { onRawLevel?.invoke(rawRms) } catch (_: Throwable) {}

        // 첫 non-zero 프레임이 들어오면 로그에 명확히 남겨 정상 작동 여부를 즉시 알 수 있게 한다.
        if (!firstFrameLogged && rawRms > 1e-6f) {
            firstFrameLogged = true
            LogBus.log(
                "CAP",
                "첫 오디오 프레임 수신 — rawRms=%.4f (오디오 캡처 정상 작동 중)".format(rawRms)
            )
        }

        // AGC 적용
        val amplified = applyAgc(raw, rawRms)

        // 증폭 후 RMS
        val ampRms = rms(amplified)
        try { onLevel?.invoke(ampRms) } catch (_: Throwable) {}

        // 3초마다 로그
        val now = System.currentTimeMillis()
        if (now - lastLevelLogAt > 3000) {
            lastLevelLogAt = now
            LogBus.log(
                "CAP",
                "rawRms=%.4f gain=%.2fx outRms=%.4f".format(rawRms, smoothGain, ampRms)
            )
        }

        try { onSamples?.invoke(amplified, SAMPLE_RATE) } catch (e: Throwable) {
            LogBus.log("CAP", "onSamples 예외(무시하고 계속): ${e.message}")
        }
    }

    private fun rms(arr: FloatArray): Float {
        if (arr.isEmpty()) return 0f
        var sum = 0.0
        for (s in arr) sum += s * s
        return kotlin.math.sqrt(sum / arr.size).toFloat()
    }

    /**
     * 자동 게인.
     * - 원본 RMS 가 MIN_RMS_TO_GAIN 보다 작으면 그대로 반환(무음/저잡음 증폭 방지)
     * - 그 외엔 TARGET_RMS 로 정규화, MAX_GAIN 상한
     * - 게인은 SMOOTH 계수로 지수이동평균 → 순간 볼륨 변화에 급격히 반응 안 함
     */
    private fun applyAgc(input: FloatArray, rawRms: Float): FloatArray {
        if (rawRms < MIN_RMS_TO_GAIN) {
            // 저레벨: 게인 서서히 원복
            smoothGain = smoothGain * (1 - SMOOTH) + 1f * SMOOTH
            return input
        }

        val desired = (TARGET_RMS / rawRms).coerceIn(1f, MAX_GAIN)
        smoothGain = smoothGain * (1 - SMOOTH) + desired * SMOOTH
        smoothGain = smoothGain.coerceIn(1f, MAX_GAIN)

        if (kotlin.math.abs(smoothGain - 1f) < 0.02f) {
            return input
        }

        val out = FloatArray(input.size)
        for (i in input.indices) {
            out[i] = (input[i] * smoothGain).coerceIn(-1f, 1f)
        }
        return out
    }

    @Synchronized
    private fun stopCapture() {
        isRunning = false
        // 먼저 참조를 비워 MediaProjection.Callback.onStop 재진입 시 재귀 호출을 막는다.
        val rec = audioRecord
        audioRecord = null
        val projection = mediaProjection
        mediaProjection = null
        try { captureJob?.cancel() } catch (_: Exception) {}
        captureJob = null
        try { rec?.stop() } catch (_: Exception) {}
        try { rec?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        FloatingSubtitleService.setStatus(null)
    }

    override fun onDestroy() {
        stopCapture()
        try { scope.cancel() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "S-Player 캡처",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("S-Player")
            .setContentText("시스템 오디오 번역 중 (AGC)")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }
}
