package com.mdkdw1.splayer

import kotlin.math.roundToInt

/**
 * v0.9.9: 하이브리드 번역 정책 — 순수 Kotlin(JVM 단위 테스트 대상).
 *
 * - [TranslationMode.HYBRID] (기본): 로컬(ML Kit) 즉시 1차 표시 → Edge(실패 시 Google) 2차 고품질 교체
 * - [TranslationMode.LOCAL]: 로컬만(미설치·실패 시 온라인 폴백)
 * - [TranslationMode.ONLINE]: Edge → Google (TexTra 설정 시 TexTra → Edge → Google)
 *
 * 2차(온라인) 타임아웃은 3,200ms 이하. 2차가 실패·쿨다운·seq/세대 변경이면 1차 결과를 그대로 유지한다.
 */
enum class TranslationMode(val label: String) {
    HYBRID("하이브리드"),
    ONLINE("온라인"),
    LOCAL("로컬");

    fun next(): TranslationMode = entries[(ordinal + 1) % entries.size]

    companion object {
        val DEFAULT: TranslationMode = HYBRID

        fun fromName(name: String?): TranslationMode =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

object HybridTranslationPolicy {

    /** 2차(온라인 개선) 및 단일 온라인 번역의 최대 대기(ms) — 3,200ms 이하. */
    const val SECOND_PASS_TIMEOUT_MS = 3_200L
    const val ONLINE_TIMEOUT_MS = 3_200L
    const val EDGE_GRACE_MS = 300L

    enum class Engine(val label: String) {
        TEXTTRA("TexTra"),
        EDGE("Edge"),
        GOOGLE("Google")
    }

    data class Plan(
        val mode: TranslationMode,
        /** 로컬 1차를 먼저 시도하는지. */
        val localFirst: Boolean,
        /** 로컬 1차 성공 후 온라인 2차 교체를 실행하는지. */
        val secondPass: Boolean,
        /** 온라인 시도 순서(로컬 1차가 없거나 실패했을 때, 또는 2차 교체). */
        val onlineOrder: List<Engine>
    )

    /** Edge → Google 순서. Edge 를 못 쓰면( auto 원문 / 쿨다운 / 미지원 언어) Google 만. */
    fun edgeGoogleOrder(edgeEligible: Boolean, edgeCircuitOpen: Boolean): List<Engine> =
        if (edgeEligible && !edgeCircuitOpen) listOf(Engine.EDGE, Engine.GOOGLE) else listOf(Engine.GOOGLE)

    @Suppress("UNUSED_PARAMETER")
    fun plan(
        mode: TranslationMode,
        localReady: Boolean,
        localEligible: Boolean,
        source: String,
        target: String,
        texTraAvailable: Boolean,
        edgeCircuitOpen: Boolean,
        edgeEligible: Boolean
    ): Plan {
        val edgeGoogle = edgeGoogleOrder(edgeEligible, edgeCircuitOpen)
        return when (mode) {
            TranslationMode.HYBRID ->
                if (localEligible && localReady) {
                    // 로컬 1차 즉시 표시 → Edge → Google 2차 교체
                    Plan(mode, localFirst = true, secondPass = true, onlineOrder = edgeGoogle)
                } else {
                    // 로컬 모델 없음/미지원 → 온라인 단일 결과
                    Plan(mode, localFirst = false, secondPass = false, onlineOrder = edgeGoogle)
                }
            TranslationMode.LOCAL ->
                // 로컬 우선, 로컬이 불가하면 온라인(Edge → Google) 폴백. 2차 교체는 하지 않는다.
                Plan(mode, localFirst = localEligible && localReady, secondPass = false, onlineOrder = edgeGoogle)
            TranslationMode.ONLINE -> {
                val order = if (texTraAvailable) listOf(Engine.TEXTTRA) + edgeGoogle else edgeGoogle
                Plan(mode, localFirst = false, secondPass = false, onlineOrder = order)
            }
        }
    }

    /** 비교용 정규화 — 공백 축소·소문자·끝 문장부호 제거. */
    fun normalizeForCompare(text: String): String {
        val collapsed = text.trim().replace(Regex("\\s+"), " ").lowercase()
        return collapsed.trimEnd('.', '。', '!', '！', '?', '？', '…', '‥', ',', '，', '~', '-')
    }

    /** 1차와 2차 결과가 유의미하게 다른지(공백·대소문자·끝 문장부호 차이는 같은 것으로 본다). */
    fun isMeaningfullyDifferent(first: String, refined: String): Boolean {
        val a = normalizeForCompare(first)
        val b = normalizeForCompare(refined)
        if (a.isEmpty() || b.isEmpty()) return false
        return a != b
    }

    /**
     * 2차 결과로 1차를 제자리 교체할지.
     * 1차가 실제로 표시됐고, 시크/다음 발화로 폐기되지 않았고(stillCurrent), 유의미하게 다를 때만.
     */
    fun shouldReplaceFirstPass(
        first: String,
        refined: String,
        firstPassDelivered: Boolean,
        stillCurrent: Boolean
    ): Boolean {
        if (!firstPassDelivered || !stillCurrent) return false
        if (refined.isBlank()) return false
        return isMeaningfullyDifferent(first, refined)
    }

    /** 진단 로그용 한 줄: `로컬1차 …ms | 2차(Edge/Google) …ms | 교체여부`. */
    fun formatDiag(firstPassMs: Long, secondEngine: String, secondMs: Long, replace: String): String {
        val first = if (firstPassMs >= 0) "${firstPassMs}ms" else "없음"
        val engine = secondEngine.ifBlank { "-" }
        val second = if (secondMs >= 0) "${secondMs}ms" else "-"
        return "로컬1차 $first | 2차($engine) $second | 교체=$replace"
    }

    // ===== v0.9.11: 번역 회복탄력성 · 상태 표시 =====

    /** v0.9.11: 온라인 번역이 모두 실패했을 때 로컬(ML Kit) 1차 결과로 폴백할지. */
    fun shouldFallbackToLocal(
        mode: TranslationMode,
        onlineText: String?,
        localEligible: Boolean,
        localReady: Boolean
    ): Boolean = mode != TranslationMode.LOCAL && onlineText.isNullOrBlank() && localEligible && localReady

    /** v0.9.11: 온라인 실패 → 로컬 폴백으로 나온 결과의 엔진 라벨. */
    const val LOCAL_FALLBACK_LABEL = "로컬(폴백)"

    /** v0.9.11: Edge 서킷 상태 한 줄 — 정상이면 "Edge 정상", 쿨다운 중이면 남은 초와 Google 직행 안내. */
    fun edgeHealthLabel(edgeOpen: Boolean, remainingCooldownMs: Long): String {
        if (!edgeOpen) return "Edge 정상"
        val sec = (remainingCooldownMs.coerceAtLeast(0L) + 999L) / 1000L
        return if (sec > 0L) "Edge 쿨다운 ${sec}초 · Google 직행" else "Edge 쿨다운 해제 중 · Google 직행"
    }

    /** v0.9.11: 번역 캐시 상태 한 줄 — "캐시 12/256 · 적중 8/20 (40%)". */
    fun cacheStatsLabel(size: Int, maxEntries: Int, hits: Int, misses: Int): String {
        val total = hits.coerceAtLeast(0) + misses.coerceAtLeast(0)
        val rate = if (total <= 0) 0 else (hits.coerceAtLeast(0) * 100.0 / total).roundToInt()
        return "캐시 ${size.coerceAtLeast(0)}/${maxEntries.coerceAtLeast(1)} · 적중 ${hits.coerceAtLeast(0)}/$total (${rate}%)"
    }
}
