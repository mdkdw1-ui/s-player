package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedSubtitleHelperTest {

    private val s1 = SubtitlePipeline.Segment(1000, 2000, "one", "하나")
    private val s2 = SubtitlePipeline.Segment(2500, 3500, "two", "둘")
    private val s3 = SubtitlePipeline.Segment(5000, 6000, "three", "셋")
    private val track = listOf(s1, s2, s3)

    @Test
    fun emptyTrack_returnsNulls() {
        val r = SpeedSubtitleHelper.findActiveCue(emptyList(), 1000, 0f, 1f)
        assertNull(r.current)
        assertNull(r.nextPreview)
    }

    @Test
    fun exactBoundaries_findCurrent() {
        assertEquals(s1, SpeedSubtitleHelper.findActiveCue(track, 1000, 0f, 1f).current)
        assertEquals(s1, SpeedSubtitleHelper.findActiveCue(track, 2000, 0f, 1f).current)
        assertNull(SpeedSubtitleHelper.findActiveCue(track, 2001, 0f, 1f).current)
        assertEquals(s2, SpeedSubtitleHelper.findActiveCue(track, 2500, 0f, 1f).current)
    }

    @Test
    fun offset_shiftsCueTiming() {
        // offsetSec = +1초 → 자막이 1초 늦게 표시: position 2100 일 때 s1
        assertEquals(s1, SpeedSubtitleHelper.findActiveCue(track, 2100, 1f, 1f).current)
        assertNull(SpeedSubtitleHelper.findActiveCue(track, 1500, 1f, 1f).current)
        // offsetSec = -0.5초 → 0.5초 앞당김: position 500 일 때 s1
        assertEquals(s1, SpeedSubtitleHelper.findActiveCue(track, 500, -0.5f, 1f).current)
    }

    @Test
    fun highSpeed_lookaheadShowsCueEarly() {
        // 2x: lookahead = min(280, (2-1)*110) = 110ms → position 1890 → adjusted 2000 → s1
        assertEquals(s1, SpeedSubtitleHelper.findActiveCue(track, 1890, 0f, 2f).current)
        // 1x 에서는 아직 s1 전
        assertNull(SpeedSubtitleHelper.findActiveCue(track, 890, 0f, 1f).current)
        // 1.5x: lookahead 55ms
        assertEquals(s1, SpeedSubtitleHelper.findActiveCue(track, 1945, 0f, 1.5f).current)
    }

    @Test
    fun bridging_whenNextCueIsFar() {
        // 1.5x: lookahead 55ms. s1 종료 2000, 다음 2500 → 브리징(525ms)
        // position 2300 → adjusted 2355: s1 유지
        assertEquals(s1, SpeedSubtitleHelper.findActiveCue(track, 2300, 0f, 1.5f).current)
        // 1x 에서는 브리징 없음
        assertNull(SpeedSubtitleHelper.findActiveCue(track, 2300, 0f, 1f).current)
        // adjusted 2495 → 아직 s1 브리징, adjusted 2500 → s2
        assertEquals(s1, SpeedSubtitleHelper.findActiveCue(track, 2440, 0f, 1.5f).current)
        assertEquals(s2, SpeedSubtitleHelper.findActiveCue(track, 2445, 0f, 1.5f).current)
    }

    @Test
    fun nextPreviewAtHighSpeed() {
        val r = SpeedSubtitleHelper.findActiveCue(track, 1200, 0f, 2f)
        assertEquals(s1, r.current)
        assertEquals(s2, r.nextPreview)
        // 1x 에서는 미리보기 없음
        assertNull(SpeedSubtitleHelper.findActiveCue(track, 1200, 0f, 1f).nextPreview)
    }

    @Test
    fun speed4x_lookaheadClampedTo280ms_andPreviewWorks() {
        // 4x: lookahead = min(280, (4-1)*110=330) = 280ms
        assertEquals(s1, SpeedSubtitleHelper.findActiveCue(track, 720, 0f, 4f).current) // 720+280=1000
        assertNull(SpeedSubtitleHelper.findActiveCue(track, 719, 0f, 4f).current)        // 719+280=999
        // 1x 에서는 아직 s1 전
        assertNull(SpeedSubtitleHelper.findActiveCue(track, 719, 0f, 1f).current)
        // 다음 줄 미리보기(>=1.5x)
        val r = SpeedSubtitleHelper.findActiveCue(track, 1200, 0f, 4f)
        assertEquals(s1, r.current)
        assertEquals(s2, r.nextPreview)
    }

    @Test
    fun speed4x_bridgingIsCappedTo900ms() {
        // s2 종료 3500, 다음 s3 시작 5000 → 4x 브리징 = min(900, 350*4=1400) = 900ms
        // adjusted = position + 280
        assertEquals(s2, SpeedSubtitleHelper.findActiveCue(track, 4120, 0f, 4f).current) // 4120+280=4400 = 3500+900
        val afterBridge = SpeedSubtitleHelper.findActiveCue(track, 4121, 0f, 4f)         // 4401 → 브리징 끝
        assertNull(afterBridge.current)
        assertEquals(s3, afterBridge.nextPreview) // 4401 → 5000 거리 599 < 1800 미리보기
        // 내부 구간은 4x 에서도 정상 매칭
        assertEquals(s2, SpeedSubtitleHelper.findActiveCue(track, 3000, 0f, 4f).current)
    }

    @Test
    fun speed4x_playbackParametersKeepPitchAndClampRange() {
        // SpeedSubtitleHelper 와 ExoPlayerBox 가 0.25x~4.0x 를 피치 유지(pitch=1.0)로 다룰 수 있는지 확인
        assertEquals(4.0f, SpeedSubtitleHelper.buildPlaybackParameters(4.0f).speed, 0f)
        assertEquals(1.0f, SpeedSubtitleHelper.buildPlaybackParameters(4.0f).pitch, 0f)
        assertEquals(4.0f, SpeedSubtitleHelper.buildPlaybackParameters(8.0f).speed, 0f)
    }

    @Test
    fun upcomingPreviewWithin1800ms() {
        val r = SpeedSubtitleHelper.findActiveCue(track, 500, 0f, 1f)
        assertNull(r.current)
        assertEquals(s1, r.nextPreview)   // 1000-500=500ms < 1800
        val far = SpeedSubtitleHelper.findActiveCue(listOf(s3), 1000, 0f, 1f)
        assertNotNull(far)
        assertNull(far.current)
        assertNull(far.nextPreview)       // 5000-1000=4000ms >= 1800
    }
}
