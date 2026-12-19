package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.3 PIP · 백그라운드 오디오 유지 옵션 순수 정책 테스트.
 */
class PlaybackFeaturePolicyV093Test {

    @Test
    fun canEnterPip_requiresSdk26FeatureAndNotAlreadyInPip() {
        assertFalse(PlaybackFeaturePolicy.canEnterPip(25, hasPipFeature = true, alreadyInPip = false))
        assertTrue(PlaybackFeaturePolicy.canEnterPip(26, hasPipFeature = true, alreadyInPip = false))
        assertFalse(PlaybackFeaturePolicy.canEnterPip(34, hasPipFeature = false, alreadyInPip = false))
        assertFalse(PlaybackFeaturePolicy.canEnterPip(34, hasPipFeature = true, alreadyInPip = true))
    }

    @Test
    fun shouldAutoEnterPip_requiresEnabledAndCapable() {
        assertTrue(PlaybackFeaturePolicy.shouldAutoEnterPip(true, 34, true, false))
        assertFalse(PlaybackFeaturePolicy.shouldAutoEnterPip(false, 34, true, false))
        assertFalse(PlaybackFeaturePolicy.shouldAutoEnterPip(true, 34, false, false))
        assertFalse(PlaybackFeaturePolicy.shouldAutoEnterPip(true, 26, true, true))
    }

    @Test
    fun pipAspectRatio_is16by9() {
        assertEquals(16, PlaybackFeaturePolicy.pipAspectWidth())
        assertEquals(9, PlaybackFeaturePolicy.pipAspectHeight())
        assertEquals(PlaybackFeaturePolicy.PIP_MIN_SDK, 26)
    }

    @Test
    fun labels_reflectEnabledState() {
        assertEquals("🪟 PIP ON", PlaybackFeaturePolicy.pipChipLabel(true))
        assertEquals("🪟 PIP", PlaybackFeaturePolicy.pipChipLabel(false))
        assertTrue(PlaybackFeaturePolicy.pipStatusText(true).contains("PIP"))
        assertTrue(PlaybackFeaturePolicy.pipStatusText(false).contains("꺼짐"))
        assertTrue(PlaybackFeaturePolicy.pipUnsupportedText().contains("지원하지"))
        assertEquals("🎧 백오디오 ON", PlaybackFeaturePolicy.backgroundAudioChipLabel(true))
        assertEquals("🎧 백오디오", PlaybackFeaturePolicy.backgroundAudioChipLabel(false))
        assertTrue(PlaybackFeaturePolicy.backgroundAudioStatusText(true).contains("유지"))
        assertTrue(PlaybackFeaturePolicy.backgroundAudioStatusText(false).contains("중지"))
    }

    @Test
    fun exoAudioFocus_isReleasedOnlyWhenBackgroundAudioOn() {
        assertTrue(PlaybackFeaturePolicy.exoHandleAudioFocus(false))
        assertFalse(PlaybackFeaturePolicy.exoHandleAudioFocus(true))
        assertFalse(PlaybackFeaturePolicy.useWakeMode(false))
        assertTrue(PlaybackFeaturePolicy.useWakeMode(true))
        assertFalse(PlaybackFeaturePolicy.webIgnoreAudioFocus(false))
        assertTrue(PlaybackFeaturePolicy.webIgnoreAudioFocus(true))
    }

    @Test
    fun effectiveVolume_respectsMuteRegardlessOfBackground() {
        assertEquals(1f, PlaybackFeaturePolicy.effectiveVolume(false, false), 0.0001f)
        assertEquals(1f, PlaybackFeaturePolicy.effectiveVolume(true, false), 0.0001f)
        assertEquals(0f, PlaybackFeaturePolicy.effectiveVolume(false, true), 0.0001f)
        assertEquals(0f, PlaybackFeaturePolicy.effectiveVolume(true, true), 0.0001f)
    }

    @Test
    fun optionsSummary_listsActiveOptions() {
        assertEquals("옵션 꺼짐", PlaybackFeaturePolicy.optionsSummary(false, false))
        assertEquals("PIP ON", PlaybackFeaturePolicy.optionsSummary(true, false))
        assertEquals("백오디오 ON", PlaybackFeaturePolicy.optionsSummary(false, true))
        assertEquals("PIP ON · 백오디오 ON", PlaybackFeaturePolicy.optionsSummary(true, true))
    }
}
