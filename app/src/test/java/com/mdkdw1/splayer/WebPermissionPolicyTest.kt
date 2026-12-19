package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.2: WebView onPermissionRequest 정책 테스트.
 * 보호 미디어(DRM)만 허용하고 카메라·마이크 등 다른 권한은 거부한다.
 */
class WebPermissionPolicyTest {

    private val protectedMedia = "android.webkit.resource.PROTECTED_MEDIA_ID"
    private val videoCapture = "android.webkit.resource.VIDEO_CAPTURE"
    private val audioCapture = "android.webkit.resource.AUDIO_CAPTURE"

    @Test
    fun protectedMediaConstantMatchesAndroidValue() {
        assertEquals("android.webkit.resource.PROTECTED_MEDIA_ID", WebPermissionPolicy.RESOURCE_PROTECTED_MEDIA_ID)
    }

    @Test
    fun allowsProtectedMediaOnlyRequest() {
        val resources = listOf(protectedMedia)
        assertTrue(WebPermissionPolicy.allowsProtectedMedia(resources))
        assertEquals(listOf(protectedMedia), WebPermissionPolicy.grantedResources(resources))
        assertTrue(WebPermissionPolicy.deniedResources(resources).isEmpty())
    }

    @Test
    fun deniesCameraAndMicrophone() {
        val resources = listOf(videoCapture, audioCapture)
        assertFalse(WebPermissionPolicy.allowsProtectedMedia(resources))
        assertTrue(WebPermissionPolicy.grantedResources(resources).isEmpty())
        assertEquals(resources, WebPermissionPolicy.deniedResources(resources))
    }

    @Test
    fun mixedRequestGrantsOnlyProtectedMedia() {
        val resources = listOf(protectedMedia, videoCapture, audioCapture)
        assertTrue(WebPermissionPolicy.allowsProtectedMedia(resources))
        assertEquals(listOf(protectedMedia), WebPermissionPolicy.grantedResources(resources))
        assertEquals(listOf(videoCapture, audioCapture), WebPermissionPolicy.deniedResources(resources))
    }

    @Test
    fun emptyOrNullRequestIsDenied() {
        assertFalse(WebPermissionPolicy.allowsProtectedMedia(emptyList()))
        assertFalse(WebPermissionPolicy.allowsProtectedMedia(null))
        assertTrue(WebPermissionPolicy.grantedResources(null).isEmpty())
        assertTrue(WebPermissionPolicy.deniedResources(null).isEmpty())
    }
}
