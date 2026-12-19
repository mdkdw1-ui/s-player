package com.mdkdw1.splayer

import com.mdkdw1.splayer.audio.TimeStretcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * 배속 보정 프리셋(1.0x → 1.25x → 1.5x → 2.0x → 2.5x → 3.0x → 4.0x) 및
 * 전역 상태(SpeedCorrection.current) ↔ TimeStretcher 연동 단위 테스트.
 */
class SpeedCorrectionTest {

    @Before
    fun resetBefore() {
        SpeedCorrection.update(1.0f)
    }

    @After
    fun resetAfter() {
        SpeedCorrection.update(1.0f)
    }

    @Test
    fun presets_coverThrough4x() {
        assertEquals(
            listOf(1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f, 4.0f),
            SpeedCorrection.PRESETS
        )
        assertEquals(4.0f, SpeedCorrection.PRESETS.last(), 0f)
        assertEquals(4.0f, SpeedCorrection.MAX_PRESET, 0f)
    }

    @Test
    fun next_cyclesThroughPresets() {
        assertEquals(1.25f, SpeedCorrection.next(1.0f), 0f)
        assertEquals(1.5f, SpeedCorrection.next(1.25f), 0f)
        assertEquals(2.0f, SpeedCorrection.next(1.5f), 0f)
        assertEquals(2.5f, SpeedCorrection.next(2.0f), 0f)
        assertEquals(3.0f, SpeedCorrection.next(2.5f), 0f)
        assertEquals(4.0f, SpeedCorrection.next(3.0f), 0f)
        assertEquals(1.0f, SpeedCorrection.next(4.0f), 0f)
    }

    @Test
    fun normalize_snapsToNearestPreset() {
        assertEquals(1.0f, SpeedCorrection.normalize(0.5f), 0f)
        assertEquals(1.0f, SpeedCorrection.normalize(1.1f), 0f)
        assertEquals(1.25f, SpeedCorrection.normalize(1.2f), 0f)
        assertEquals(1.5f, SpeedCorrection.normalize(1.55f), 0f)
        assertEquals(2.0f, SpeedCorrection.normalize(1.9f), 0f)
        assertEquals(2.5f, SpeedCorrection.normalize(2.3f), 0f)
        assertEquals(3.0f, SpeedCorrection.normalize(3.0f), 0f)
        assertEquals(3.0f, SpeedCorrection.normalize(2.9f), 0f)
        assertEquals(4.0f, SpeedCorrection.normalize(3.8f), 0f)
        assertEquals(4.0f, SpeedCorrection.normalize(10f), 0f)
        assertEquals(1.0f, SpeedCorrection.normalize(Float.NaN), 0f)
    }

    @Test
    fun labels_showCorrectionBadgeWhenActive() {
        assertEquals("1.0x", SpeedCorrection.label(1.0f))
        assertEquals("1.25x", SpeedCorrection.label(1.25f))
        assertEquals("1.5x", SpeedCorrection.label(1.5f))
        assertEquals("2.0x", SpeedCorrection.label(2.0f))
        assertEquals("2.5x", SpeedCorrection.label(2.5f))
        assertEquals("3.0x", SpeedCorrection.label(3.0f))
        assertEquals("4.0x", SpeedCorrection.label(4.0f))

        assertEquals("1.0x", SpeedCorrection.buttonLabel(1.0f))
        assertEquals("1.25x 보정", SpeedCorrection.buttonLabel(1.25f))
        assertEquals("1.5x 보정", SpeedCorrection.buttonLabel(1.5f))
        assertEquals("2.0x 보정", SpeedCorrection.buttonLabel(2.0f))
        assertEquals("2.5x 보정", SpeedCorrection.buttonLabel(2.5f))
        assertEquals("3.0x 보정", SpeedCorrection.buttonLabel(3.0f))
        assertEquals("4.0x 보정", SpeedCorrection.buttonLabel(4.0f))

        assertFalse(SpeedCorrection.isActive(1.0f))
        assertTrue(SpeedCorrection.isActive(1.25f))
        assertTrue(SpeedCorrection.isActive(1.5f))
        assertTrue(SpeedCorrection.isActive(2.0f))
        assertTrue(SpeedCorrection.isActive(2.5f))
        assertTrue(SpeedCorrection.isActive(3.0f))
        assertTrue(SpeedCorrection.isActive(4.0f))
    }

    @Test
    fun update_and_cycle_updateGlobalCurrent() {
        assertEquals(1.0f, SpeedCorrection.current, 0f)
        assertEquals(1.5f, SpeedCorrection.update(1.5f), 0f)
        assertEquals(1.5f, SpeedCorrection.current, 0f)
        assertEquals(2.0f, SpeedCorrection.cycle(), 0f)
        assertEquals(2.0f, SpeedCorrection.current, 0f)
        assertEquals(2.5f, SpeedCorrection.cycle(), 0f)
        assertEquals(3.0f, SpeedCorrection.cycle(), 0f)
        assertEquals(4.0f, SpeedCorrection.cycle(), 0f)
        assertEquals(4.0f, SpeedCorrection.current, 0f)
        assertEquals(1.0f, SpeedCorrection.cycle(), 0f)
        assertEquals(1.0f, SpeedCorrection.current, 0f)
    }

    @Test
    fun listener_isNotifiedOnlyWhenValueChanges() {
        val received = ArrayList<Float>()
        val listener: (Float) -> Unit = { received.add(it) }
        SpeedCorrection.addListener(listener)
        try {
            SpeedCorrection.update(1.5f)   // 변경 → 통지
            SpeedCorrection.update(1.5f)   // 동일 → 통지 없음
            SpeedCorrection.cycle()        // 1.5 → 2.0 통지
            SpeedCorrection.update(4.0f)   // 2.0 → 4.0 통지
            SpeedCorrection.update(4.0f)   // 동일 → 통지 없음
            assertEquals(listOf(1.5f, 2.0f, 4.0f), received)
        } finally {
            SpeedCorrection.removeListener(listener)
        }
    }

    @Test
    fun sharedState_drivesTimeStretcherImmediately() {
        val rate = 16000
        val input = FloatArray(rate) { i -> (0.5 * sin(2.0 * PI * 440.0 * i / rate)).toFloat() }

        // 카드/버튼에서 2.0x 로 바꾸면 전역 상태 → 엔진 스트레처가 같은 값으로 동작
        SpeedCorrection.update(2.0f)
        val ts = TimeStretcher()
        ts.setSpeed(SpeedCorrection.current)
        assertEquals(2.0f, ts.currentSpeed, 0f)
        assertFalse(ts.isBypass)

        var produced = 0
        var pos = 0
        while (pos < input.size) {
            val end = minOf(input.size, pos + 320)
            produced += ts.process(input.copyOfRange(pos, end), rate).size
            pos = end
        }
        produced += ts.flush().size
        assertTrue("2.0x 보정 출력=$produced (1.8초 이상 기대)", produced > rate * 1.8)

        // 4.0x: v0.8.2 의 MAX_SPEED=2.0f 클램프에 걸리지 않고 실제로 약 4배 길이로 늘어나야 한다.
        SpeedCorrection.update(4.0f)
        ts.setSpeed(SpeedCorrection.current)
        assertEquals(4.0f, ts.currentSpeed, 0f)
        assertFalse(ts.isBypass)

        var produced4x = 0
        pos = 0
        while (pos < input.size) {
            val end = minOf(input.size, pos + 320)
            produced4x += ts.process(input.copyOfRange(pos, end), rate).size
            pos = end
        }
        produced4x += ts.flush().size
        assertTrue("4.0x 보정 출력=$produced4x (3.6초 이상 기대)", produced4x > rate * 3.6)

        // 다시 1.0x 로 바꾸면 즉시 바이패스(0 오버헤드)
        SpeedCorrection.update(1.0f)
        ts.setSpeed(SpeedCorrection.current)
        assertTrue(ts.isBypass)
        assertEquals(1.0f, ts.currentSpeed, 0f)
    }
}
