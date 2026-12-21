package com.mdkdw1.splayer

import java.util.Locale

/**
 * v0.8.7~0.8.8 앱 내 웹(PlayerMode.WEBVIEW)·로컬 플레이어(PlayerMode.LOCAL) 풀사이즈 레이아웃/상태 정책.
 *
 * Android/Compose 의존성이 없으므로 JVM 단위 테스트에서 그대로 검증한다.
 * - 웹 모드: 히어로 카드·배속 슬라이더·바로가기 옵션 줄을 기본 접고(⚙/⋮ 로만 펼침)
 *   초슬림 상단 웹 바(헤더 1줄 + 주소/탐색 1줄)만 남겨 WebView 가 화면의 85% 이상을 차지한다.
 * - v0.8.8 로컬(무음 자막) 모드: 히어로 카드·모델 폴더 카드·Whisper 배너·큰 배속 슬라이더·
 *   자막 컨트롤 패널을 기본 접고(⚙/⋮ 로만 펼침) 초슬림 1줄 컨트롤 바(38dp)만 남겨
 *   ExoPlayerBox 영상 영역이 화면의 80% 이상을 차지한다.
 * - 미디어 스트림 감지 배너는 레이아웃을 밀지 않는 1줄 플로팅 캡슐로만 표시한다.
 * - "영상을 재생하면 자막이 시작됩니다" 큰 배너 대신 작은 상태 점만 표시한다.
 */
object WebLayoutPolicy {

    /** 웹 모드에서 접힌 상태의 상단 크롬 기준 높이(dp): 헤더 34dp + 슬림 주소/탐색 바 40dp. */
    const val COMPACT_WEB_CHROME_HEIGHT_DP = 74f

    /** 접힌 웹 모드에서 허용하는 상단 크롬 최대 비율(웹 화면 85% 이상 보장). */
    const val MAX_WEB_CHROME_FRACTION = 0.15f

    /** 웹 도구(히어로·배속·옵션) 펼침 기본값: 기본은 접힘. */
    const val WEB_TOOLS_DEFAULT_EXPANDED = false

    /** v0.8.8: 로컬(무음 자막) 모드 도구 펼침 기본값: 기본은 접힘. */
    const val LOCAL_TOOLS_DEFAULT_EXPANDED = false

    /** v0.8.8: 로컬 모드 상단 앱바 기준 높이(dp) — Material3 TopAppBar 기본 64dp. */
    const val LOCAL_TOP_BAR_HEIGHT_DP = 64f

    /** v0.8.8: 로컬 모드에서 항상 보이는 초슬림 1줄 컨트롤 바 높이(dp). 요구 범위 36~40dp. */
    const val LOCAL_COMPACT_BAR_HEIGHT_DP = 38f

    /** v0.8.8: 접힌 로컬 모드의 상단 크롬 기준 높이(dp): 상단 앱바 64dp + 1줄 컨트롤 바 38dp. */
    const val COMPACT_LOCAL_CHROME_HEIGHT_DP = LOCAL_TOP_BAR_HEIGHT_DP + LOCAL_COMPACT_BAR_HEIGHT_DP

    /** v0.8.8: 접힌 로컬 모드에서 허용하는 상단 크롬 최대 비율(영상 화면 80% 이상 보장). */
    const val MAX_LOCAL_CHROME_FRACTION = 0.20f

    /** v0.8.8: 로컬 1줄 컨트롤 바 배속 순환 프리셋. */
    val LOCAL_SPEED_PRESETS = listOf(0.5f, 1.0f, 1.5f, 2.0f, 3.0f, 4.0f)

    /**
     * 웹·로컬 공통: 히어로 카드·모델 폴더 카드·Whisper 배너·큰 배속 슬라이더·
     * 자막 컨트롤 패널 같은 대형 도구를 표시할지.
     * v0.8.8 부터 로컬 모드도 기본 접힘이며 ⚙/⋮ 로 펼친 경우에만 보인다.
     * STT 결과 패널이 열려 있으면 영상/결과 영역을 위해 항상 숨긴다.
     */
    @Suppress("UNUSED_PARAMETER")
    fun showExpandedControls(isWebMode: Boolean, webToolsExpanded: Boolean, sttPanelOpen: Boolean = false): Boolean =
        webToolsExpanded && !sttPanelOpen

    // ===== v0.9.8: 펼친 설정(도구) 패널 세로 스크롤 =====
    /** 도구 펼침 설정 패널이 화면 높이에서 차지할 수 있는 최대 비율. 나머지는 영상/웹 영역. */
    const val EXPANDED_SETTINGS_MAX_FRACTION = 0.58f

    /** 설정 패널이 아무리 길어도 영상/웹 영역에 남겨 둘 최소 높이(dp). */
    const val EXPANDED_SETTINGS_MIN_VIDEO_DP = 110f

    /** 설정 패널 스크롤 상자의 최소 높이(dp). */
    const val EXPANDED_SETTINGS_MIN_HEIGHT_DP = 140f

    /**
     * v0.9.8: 도구 펼침 설정 패널(스크롤 상자)의 최대 높이(dp).
     * - 화면 높이의 [EXPANDED_SETTINGS_MAX_FRACTION] 이하
     * - 영상/웹 영역에 [EXPANDED_SETTINGS_MIN_VIDEO_DP] 이상을 남기도록 제한
     * - 너무 작은 화면에서도 [EXPANDED_SETTINGS_MIN_HEIGHT_DP] 는 확보(단 화면보다 커지지 않음)
     */
    fun expandedSettingsMaxHeight(screenHeightDp: Float): Float {
        if (screenHeightDp.isNaN() || screenHeightDp <= 0f) return EXPANDED_SETTINGS_MIN_HEIGHT_DP
        val cap = screenHeightDp * EXPANDED_SETTINGS_MAX_FRACTION
        val leaveVideo = screenHeightDp - EXPANDED_SETTINGS_MIN_VIDEO_DP
        val limited = cap.coerceAtMost(leaveVideo)
        return limited.coerceAtLeast(minOf(EXPANDED_SETTINGS_MIN_HEIGHT_DP, screenHeightDp))
    }

    /** 웹 모드에서 바로가기 칩·데스크톱 UA·URL 복사 옵션 줄을 펼칠지. */
    fun showWebOptionChips(isWebMode: Boolean, webToolsExpanded: Boolean, sttPanelOpen: Boolean = false): Boolean =
        isWebMode && webToolsExpanded && !sttPanelOpen

    /** v0.8.8: 로컬 모드에서 초슬림 1줄 컨트롤 바 표시 여부. STT 결과 패널이 열리면 숨긴다. */
    fun showLocalCompactBar(isLocalMode: Boolean, sttPanelOpen: Boolean): Boolean =
        isLocalMode && !sttPanelOpen

    /** v0.8.8: 로컬 모드 상단 앱바의 웹 복귀 원탭 버튼 라벨. */
    fun webReturnLabel(): String = "🌐 웹"

    /** v0.8.8: 로컬 1줄 컨트롤 바의 웹 복귀 칩 라벨. */
    fun localWebReturnChipLabel(): String = "🌐 웹으로"

    /** v0.8.8: 로컬 1줄 컨트롤 바 높이가 목표 범위(36~40dp) 안인지. */
    fun isCompactLocalBarHeight(heightDp: Float = LOCAL_COMPACT_BAR_HEIGHT_DP): Boolean =
        heightDp in 36f..40f

    /** v0.8.8: 현재 배속에서 다음 배속 프리셋으로 순환한다(가장 가까운 프리셋 기준). */
    fun cycleSpeedPreset(current: Float): Float {
        val v = if (current.isNaN()) 1f else current.coerceIn(0.25f, 4.0f)
        val idx = LOCAL_SPEED_PRESETS.indices.minByOrNull {
            kotlin.math.abs(LOCAL_SPEED_PRESETS[it] - v)
        } ?: 0
        return LOCAL_SPEED_PRESETS[(idx + 1) % LOCAL_SPEED_PRESETS.size]
    }

    /** v0.8.8: 로컬 1줄 컨트롤 바의 배속 사이클 칩 라벨. */
    fun localSpeedChipLabel(speed: Float): String = "⚡ ${speedLabel(speed)}"

    /** v0.8.8: 로컬 1줄 컨트롤 바의 자막 토글 라벨. */
    fun localSubtitleToggleLabel(enabled: Boolean): String = if (enabled) "자막 ON" else "자막 OFF"

    /** v0.8.8: 로컬 1줄 컨트롤 바의 무음 자막 모드 토글 라벨. */
    fun localSilentToggleLabel(on: Boolean): String = if (on) "🔇 무음 ON" else "🔇 무음"

    /** v0.8.8: 로컬 1줄 컨트롤 바의 STT 상태 칩 라벨. */
    fun localSttChipLabel(running: Boolean, percent: Int, segments: Int): String =
        if (running) "📝 STT ${percent.coerceIn(0, 100)}%" else "📝 자막 $segments"

    // ===== v0.8.9: ExoPlayer PCM 실시간 자막 상태 배지 =====
    /**
     * 실시간 자막 상태 문구. null 이면 배지를 숨긴다.
     * - listening → "🎧 듣는 중..."
     * - transcribing → "📝 인식 중..."
     * - translating → "🌐 번역 중..."
     * - error → "⚠ 메시지" (비어 있으면 "자막 오류", 너무 길면 24자로 자름)
     */
    fun liveCaptionBadgeText(stage: String, message: String = ""): String? = when (stage) {
        "listening" -> "🎧 듣는 중..."
        "transcribing" -> "📝 인식 중..."
        "translating" -> "🌐 번역 중..."
        "error" -> "⚠ " + message.trim().ifBlank { "자막 오류" }.take(24)
        else -> null
    }

    fun isLiveCaptionError(stage: String): Boolean = stage == "error"

    /** v0.8.9: 로컬 1줄 컨트롤 바의 실시간 자막 상태 칩 라벨 (null 이면 칩 숨김). */
    fun localLiveStatusChipLabel(stage: String, message: String = ""): String? =
        liveCaptionBadgeText(stage, message)

    /** v0.8.8: STT 결과 패널에서 영상으로 돌아가는 닫기 버튼 라벨. */
    fun sttPanelCloseLabel(): String = "▶ 영상으로"

    /** v0.8.8: 로컬 모드 상단 크롬(앱바+1줄 컨트롤 바)이 화면에서 차지하는 비율(0~1). */
    fun localChromeFraction(
        screenHeightDp: Float,
        chromeHeightDp: Float = COMPACT_LOCAL_CHROME_HEIGHT_DP
    ): Float = chromeFraction(chromeHeightDp, screenHeightDp)

    /** v0.8.8: 접힌 로컬 모드에서 ExoPlayerBox 영상이 화면의 80% 이상을 차지하는지. */
    fun meetsLocalFullSizeTarget(
        screenHeightDp: Float,
        chromeHeightDp: Float = COMPACT_LOCAL_CHROME_HEIGHT_DP
    ): Boolean = chromeFraction(chromeHeightDp, screenHeightDp) <= MAX_LOCAL_CHROME_FRACTION

    /** v0.8.8: 접힌 로컬 모드에서 ExoPlayerBox 가 차지하는 세로 비율(0~1). */
    fun localVideoViewportFraction(
        screenHeightDp: Float,
        chromeHeightDp: Float = COMPACT_LOCAL_CHROME_HEIGHT_DP
    ): Float = (1f - chromeFraction(chromeHeightDp, screenHeightDp)).coerceIn(0f, 1f)

    /** 초슬림 1줄 주소/검색 입력칸 표시 여부. STT 결과 패널이 열리면 웹 크롬을 감춘다. */
    fun showSlimAddressBar(isWebMode: Boolean, sttPanelOpen: Boolean): Boolean =
        isWebMode && !sttPanelOpen

    /** 상단 툴바 ⚙/▾ 토글 라벨. */
    fun toolsToggleLabel(expanded: Boolean): String = if (expanded) "▾" else "⚙"

    /** 웹 주소창 입력 힌트. */
    fun addressPlaceholder(): String = "URL 또는 검색어"

    /** 배속 슬라이더 라벨("1.00x" — 로케일 고정). */
    fun speedLabel(speed: Float): String {
        val v = if (speed.isNaN()) 1f else speed.coerceIn(0.25f, 4.0f)
        return String.format(Locale.US, "%.2fx", v)
    }

    /** 미디어 스트림 감지 플로팅 캡슐 제목. */
    fun mediaCapsuleTitle(): String = "🎬 스트림 감지"

    /** 플로팅 캡슐의 무음 자막 버튼 문구. */
    fun mediaCapsuleSilentLabel(): String = "🔇 무음 자막"

    /** 플로팅 캡슐의 재생 버튼 문구. */
    fun mediaCapsulePlayLabel(): String = "▶ 재생"

    /** 북마크 별표: 등록된 URL 이면 채운 별, 아니면 빈 별. */
    fun bookmarkStarSymbol(bookmarked: Boolean): String = if (bookmarked) "★" else "☆"

    /** 현재 URL 이 북마크 URL 목록에 있는지(앞뒤 공백 무시). */
    fun isBookmarked(currentUrl: String, bookmarkUrls: List<String>): Boolean {
        val cur = currentUrl.trim()
        if (cur.isEmpty()) return false
        return bookmarkUrls.any { it.trim() == cur }
    }

    /** 미디어 스트림 감지 플로팅 캡슐 표시: 웹 모드 · URL 있음 · STT 결과 패널 닫힘. */
    fun showMediaCapsule(isWebMode: Boolean, detectedMediaUrl: String?, sttPanelOpen: Boolean): Boolean =
        isWebMode && !detectedMediaUrl.isNullOrBlank() && !sttPanelOpen

    /** 영상 발견 안내를 큰 배너 대신 작은 상태 점으로 대체: 웹 모드 · 영상 감지 · 자막 미실행. */
    fun showVideoStatusDot(isWebMode: Boolean, videoFound: Boolean, sttRunning: Boolean): Boolean =
        isWebMode && videoFound && !sttRunning

    /** 상단 크롬 높이(dp)가 화면 높이에서 차지하는 비율(0~1). */
    fun chromeFraction(chromeHeightDp: Float, screenHeightDp: Float): Float {
        if (screenHeightDp <= 0f || chromeHeightDp.isNaN() || chromeHeightDp <= 0f) return 0f
        return (chromeHeightDp / screenHeightDp).coerceIn(0f, 1f)
    }

    /** 웹 화면이 화면의 85% 이상을 차지하는지(접힘 상태 기준). */
    fun meetsFullSizeTarget(
        screenHeightDp: Float,
        chromeHeightDp: Float = COMPACT_WEB_CHROME_HEIGHT_DP
    ): Boolean = chromeFraction(chromeHeightDp, screenHeightDp) <= MAX_WEB_CHROME_FRACTION

    /** 접힌 웹 모드에서 WebView 가 차지하는 세로 비율(0~1). */
    fun webViewportFraction(
        screenHeightDp: Float,
        chromeHeightDp: Float = COMPACT_WEB_CHROME_HEIGHT_DP
    ): Float = (1f - chromeFraction(chromeHeightDp, screenHeightDp)).coerceIn(0f, 1f)
}
