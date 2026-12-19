package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.1: Whisper 기본 모델이 Groq Large-v3 로 설정됐는지 검증하는 단위 테스트.
 */
class WhisperDefaultModelTest {

    @Test
    fun whisperModel_default_isGroq() {
        assertEquals(WhisperModel.GROQ, WhisperModel.DEFAULT)
        assertEquals("groq", WhisperModel.DEFAULT.id)
        assertEquals("Groq Large-v3", WhisperModel.DEFAULT.displayName)
        assertTrue(WhisperModel.DEFAULT.isCloud)
        assertTrue(WhisperModel.DEFAULT.recommended)
    }

    @Test
    fun whisperModelStatus_defaultModel_isGroq_andInstalled() {
        val status = WhisperModelStatus()
        assertEquals(WhisperModel.GROQ, status.model)
        assertTrue(status.installed)
        assertFalse(status.downloading)
        assertEquals(0f, status.progress, 0f)
        assertEquals(null, status.error)
    }

    @Test
    fun whisperModelStatus_localModelDefaultIsNotInstalled_unlessSpecified() {
        // 로컬 모델을 고르는 기존 흐름은 그대로다: 미설치 로컬 모델은 installed=false 로 시작한다.
        val local = WhisperModelStatus(model = WhisperModel.TINY, installed = false)
        assertEquals(WhisperModel.TINY, local.model)
        assertFalse(local.installed)
        assertFalse(local.model.isCloud)
        assertTrue(WhisperModel.values().any { it == WhisperModel.TINY })
        assertEquals(5, WhisperModel.values().size)
    }
}
