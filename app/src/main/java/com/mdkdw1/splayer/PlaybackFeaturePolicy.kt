package com.mdkdw1.splayer

/**
 * v0.9.3 웹/로컬 모드 PIP(화면 속 화면) 와 백그라운드 오디오 유지 옵션의 순수 정책.
 * Android / Compose 의존성 없음 → JVM 단위 테스트 대상.
 */
object PlaybackFeaturePolicy {

    /** PIP 는 Android 8.0(API 26, Oreo)부터 지원된다. */
    const val PIP_MIN_SDK = 26

    /** PIP 창 기본 가로세로 비율 (16:9). */
    const val PIP_ASPECT_WIDTH = 16
    const val PIP_ASPECT_HEIGHT = 9

    /** 홈 버튼으로 앱을 나갈 때 PIP 진입이 가능한지. */
    fun canEnterPip(sdkInt: Int, hasPipFeature: Boolean, alreadyInPip: Boolean): Boolean =
        sdkInt >= PIP_MIN_SDK && hasPipFeature && !alreadyInPip

    /** onUserLeaveHint 에서 자동으로 PIP 로 전환할지. */
    fun shouldAutoEnterPip(pipEnabled: Boolean, sdkInt: Int, hasPipFeature: Boolean, alreadyInPip: Boolean): Boolean =
        pipEnabled && canEnterPip(sdkInt, hasPipFeature, alreadyInPip)

    fun pipAspectWidth(): Int = PIP_ASPECT_WIDTH
    fun pipAspectHeight(): Int = PIP_ASPECT_HEIGHT

    fun pipChipLabel(enabled: Boolean): String = if (enabled) "🪟 PIP ON" else "🪟 PIP"
    fun pipStatusText(enabled: Boolean): String =
        if (enabled) "홈으로 나가면 작은 화면(PIP)에서 계속 재생" else "PIP 자동 전환 꺼짐"
    fun pipUnsupportedText(): String = "이 기기에서는 PIP 를 지원하지 않습니다"

    fun backgroundAudioChipLabel(enabled: Boolean): String =
        if (enabled) "🎧 백오디오 ON" else "🎧 백오디오"
    fun backgroundAudioStatusText(enabled: Boolean): String =
        if (enabled) "다른 앱을 열어도 소리·자막 엔진 유지" else "다른 앱으로 가면 재생 중지"

    /** ExoPlayer 가 오디오 포커스를 관리할지(백오디오 ON 이면 포커스를 놓고도 계속 재생). */
    fun exoHandleAudioFocus(backgroundAudioEnabled: Boolean): Boolean = !backgroundAudioEnabled

    /** ExoPlayer 에 WAKE_MODE 를 설정할지(백오디오 ON 이면 화면이 꺼져도 네트워크 스트림 유지). */
    fun useWakeMode(backgroundAudioEnabled: Boolean): Boolean = backgroundAudioEnabled

    /** WebView 가 오디오 포커스 상실·백그라운드에서도 계속 재생하도록 AUDIOFOCUS_NONE 을 요청할지. */
    fun webIgnoreAudioFocus(backgroundAudioEnabled: Boolean): Boolean = backgroundAudioEnabled

    /** 백그라운드 오디오 ON 이어도 무음 자막 모드(음소거)면 소리를 내지 않는다. */
    @Suppress("UNUSED_PARAMETER")
    fun effectiveVolume(backgroundAudioEnabled: Boolean, muted: Boolean): Float =
        if (muted) 0f else 1f

    /** 옵션 한 줄 요약(설정 카드 배지용). */
    fun optionsSummary(pipEnabled: Boolean, backgroundAudioEnabled: Boolean): String {
        val parts = ArrayList<String>(2)
        if (pipEnabled) parts.add("PIP ON")
        if (backgroundAudioEnabled) parts.add("백오디오 ON")
        return if (parts.isEmpty()) "옵션 꺼짐" else parts.joinToString(" · ")
    }
}
