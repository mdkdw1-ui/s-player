package com.mdkdw1.splayer

import androidx.media3.common.PlaybackParameters

/**
 * 배속 재생(0.25x ~ 4.0x) 자막 가독성 & 싱크 보정 헬퍼.
 * ExoPlayerBox.kt 및 PlayerScreen.kt 에서 그대로 호출하여 사용합니다.
 */
object SpeedSubtitleHelper {

    data class ActiveCueResult(
        val current: SubtitlePipeline.Segment?,
        val nextPreview: SubtitlePipeline.Segment?
    )

    /**
     * 재생 배속에 맞춘 피치 유지 PlaybackParameters 생성 (음성 왜곡 방지).
     */
    fun buildPlaybackParameters(speed: Float): PlaybackParameters {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        // pitch = 1.0f 로 고정하여 2x~4x 에서도 목소리가 찢어지지 않도록 유지
        return PlaybackParameters(clamped, 1.0f)
    }

    /**
     * 고배속(>= 1.5x) 자막 읽기 최적화 매처.
     * - 미세한 선행(lookahead) 적용: 1.5x 이상에서 뇌가 자막을 먼저 읽도록 최대 280ms 앞당김
     * - 짧은 무음 구간 브리징: 자막이 0.2초만에 깜빡 사라지는 현상 방지
     * - 다음 줄 미리보기(nextPreview) 제공
     */
    fun findActiveCue(
        track: List<SubtitlePipeline.Segment>,
        positionMs: Long,
        offsetSec: Float,
        playbackSpeed: Float,
        speedAdaptive: Boolean = true
    ): ActiveCueResult {
        if (track.isEmpty()) return ActiveCueResult(null, null)

        val lookaheadMs = if (speedAdaptive && playbackSpeed >= 1.5f) {
            minOf(280L, ((playbackSpeed - 1f) * 110f).toLong())
        } else 0L

        val adjustedPos = positionMs - (offsetSec * 1000f).toLong() + lookaheadMs

        var activeIdx = -1
        for (i in track.indices) {
            val seg = track[i]
            if (adjustedPos in seg.startMs..seg.endMs) {
                activeIdx = i
            } else if (seg.startMs > adjustedPos) {
                break
            }
        }

        // 짧은 간격 브리징
        if (activeIdx == -1 && speedAdaptive && playbackSpeed >= 1.25f) {
            val bridgeMs = minOf(900L, (350f * playbackSpeed).toLong())
            for (i in track.indices.reversed()) {
                val seg = track[i]
                if (adjustedPos > seg.endMs && adjustedPos <= seg.endMs + bridgeMs) {
                    val nextSeg = track.getOrNull(i + 1)
                    if (nextSeg == null || adjustedPos < nextSeg.startMs) {
                        activeIdx = i
                    }
                    break
                }
            }
        }

        if (activeIdx == -1) {
            val upcoming = track.firstOrNull { it.startMs > adjustedPos }
            val showUpcoming = upcoming != null && (upcoming.startMs - adjustedPos) < 1800L
            return ActiveCueResult(null, if (showUpcoming) upcoming else null)
        }

        val current = track[activeIdx]
        val next = if (speedAdaptive && playbackSpeed >= 1.5f) {
            track.getOrNull(activeIdx + 1)
        } else null

        return ActiveCueResult(current, next)
    }
}
