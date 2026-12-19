package com.mdkdw1.splayer

import java.util.Locale

/**
 * v0.8.7 앱 내 웹(PlayerMode.WEBVIEW) 풀사이즈·스크롤 개선용 순수 Kotlin 레이아웃/상태 정책.
 *
 * Android/Compose 의존성이 없으므로 JVM 단위 테스트에서 그대로 검증한다.
 * - 웹 모드에서는 히어로 카드·배속 슬라이더·바로가기 옵션 줄을 기본 접고(⚙/⋮ 로만 펼침)
 *   초슬림 상단 웹 바(헤더 1줄 + 주소/탐색 1줄)만 남겨 WebView 가 화면의 85% 이상을 차지한다.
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

    /** 웹 모드에서 히어로 카드·배속 슬라이더를 큰 패널로 표시할지. 로컬 모드는 항상 표시. */
    fun showExpandedControls(isWebMode: Boolean, webToolsExpanded: Boolean): Boolean =
        !isWebMode || webToolsExpanded

    /** 웹 모드에서 바로가기 칩·데스크톱 UA·URL 복사 옵션 줄을 펼칠지. */
    fun showWebOptionChips(isWebMode: Boolean, webToolsExpanded: Boolean): Boolean =
        !isWebMode || webToolsExpanded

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
