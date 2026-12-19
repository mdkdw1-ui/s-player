package com.mdkdw1.splayer

/**
 * v0.9.2: WebView `WebChromeClient.onPermissionRequest` 처리 정책.
 *
 * DRM(Encrypted Media Extensions) 재생을 위한 `RESOURCE_PROTECTED_MEDIA_ID` 요청만 허용하고,
 * 카메라·마이크 등 그 밖의 권한 요청은 기존대로 거부한다. 순수 Kotlin (JVM 단위 테스트 가능).
 */
object WebPermissionPolicy {

    /** `android.webkit.PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID` 와 같은 값. */
    const val RESOURCE_PROTECTED_MEDIA_ID = "android.webkit.resource.PROTECTED_MEDIA_ID"

    /** 요청 목록에 보호 미디어(DRM) 권한이 있으면 그것만 허용한다(다른 권한은 grant 하지 않음). */
    fun allowsProtectedMedia(resources: List<String>?): Boolean {
        if (resources.isNullOrEmpty()) return false
        return resources.any { it == RESOURCE_PROTECTED_MEDIA_ID }
    }

    /** grant 하는 권한 목록. 보호 미디어가 없으면 빈 목록(→ 호출부에서 deny). */
    fun grantedResources(resources: List<String>?): List<String> =
        if (allowsProtectedMedia(resources)) listOf(RESOURCE_PROTECTED_MEDIA_ID) else emptyList()

    /** 허용되지 않거나 미허용으로 남는 다른 권한(카메라·마이크 등) 목록. */
    fun deniedResources(resources: List<String>?): List<String> =
        resources?.filter { it != RESOURCE_PROTECTED_MEDIA_ID } ?: emptyList()
}
