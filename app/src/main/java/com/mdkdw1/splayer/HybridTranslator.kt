package com.mdkdw1.splayer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** v0.9.9: 하이브리드 번역 1단계 결과. */
data class HybridFirstStage(
    val text: String,
    /** 로컬(ML Kit) 1차 결과인지. */
    val fromLocal: Boolean,
    /** 로컬 1차 소요(ms). 시도 안 했으면 -1. */
    val localFirstMs: Long,
    /** 온라인 단일 처리 소요(ms). 로컬 1차로 끝났거나 2차 대기면 -1. */
    val onlineMs: Long,
    /** 사용된 온라인 엔진 라벨(Edge/Google/TexTra/캐시/로컬/빈 값). */
    val engineLabel: String,
    /** 캐시 히트로 즉시 반환했는지. */
    val cached: Boolean,
    /** HYBRID 로컬 1차 성공 → 온라인 2차 교체가 남아 있는지. */
    val needsSecondPass: Boolean,
    /** 로컬 1차를 시도했는지. */
    val localAttempted: Boolean
)

/** v0.9.9: 하이브리드 번역 2차(온라인 교체) 결과. */
data class HybridRefinement(
    /** 2차 번역문. 실패/타임아웃이면 null(1차 유지). */
    val translated: String?,
    val engineLabel: String,
    val elapsedMs: Long,
    /** 1차와 유의미하게 달라 교체할 가치가 있는지. */
    val refined: Boolean,
    val reason: String
)

/**
 * v0.9.9: 하이브리드 2단계 번역 러너 — 로컬 즉시 1차 → (비동기) Edge/Google 2차 교체.
 *
 * 번역 호출 자체는 주입된 람다로 분리해 JVM 단위 테스트에서 네트워크/ML Kit 없이 검증한다.
 * 프로덕션 연결은 [HybridTranslator.runner] 가 담당한다.
 *
 * 캐시는 [Translator.cache] (source|target|text, LRU) 를 재사용한다.
 * 온라인 고품질 결과가 나오면 캐시에 저장해 같은 문장의 반복 발화는 0ms 로 즉시 반환한다.
 * 로컬 1차 결과는 캐시에 저장하지 않는다(고품질 온라인 결과만 캐시).
 */
class HybridTranslationRunner(
    private val localTranslate: suspend (text: String, target: String, source: String) -> String?,
    private val localReady: (source: String, target: String) -> Boolean,
    private val requestLocalDownload: (source: String, target: String) -> Unit,
    private val edgeTranslate: suspend (text: String, target: String, source: String) -> String?,
    private val edgeCircuitOpen: () -> Boolean,
    private val googleTranslate: suspend (text: String, target: String, source: String) -> String,
    private val texTraTranslate: suspend (text: String, target: String, source: String) -> String?,
    private val texTraAvailable: () -> Boolean,
    private val cache: TranslationCache = TranslationCache(),
    private val secondPassTimeoutMs: Long = HybridTranslationPolicy.SECOND_PASS_TIMEOUT_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val edgeGraceMs: Long = 0L
) {

    /**
     * 1단계: 캐시 히트면 즉시 반환(1차 생략). 아니면 계획에 따라 로컬 1차 → onFirstPass 즉시 호출,
     * 또는 온라인(Edge/Google, ONLINE 모드에선 TexTra 포함) 단일 번역.
     * 로컬 1차가 성공하고 HYBRID 면 [HybridFirstStage.needsSecondPass] = true 로 반환한다.
     */
    suspend fun translateFirst(
        text: String,
        target: String,
        source: String,
        mode: TranslationMode = TranslationMode.HYBRID,
        onFirstPass: suspend (String) -> Unit = {}
    ): HybridFirstStage {
        if (text.isBlank()) return HybridFirstStage("", false, -1L, -1L, "", false, false, false)
        val trimmed = text.trim()
        val tgt = target.ifBlank { "ko" }
        if (source.trim() == tgt) {
            return HybridFirstStage(trimmed, false, -1L, 0L, "원문", false, false, false)
        }
        val cacheKey = TranslationCache.key(trimmed, tgt, source)
        cache.get(cacheKey)?.let { cached ->
            // 캐시 히트 → 1차 생략, 0ms 즉시 고품질 반환
            return HybridFirstStage(cached, false, -1L, 0L, "캐시", true, false, false)
        }

        val localEligible = LocalTranslatePolicy.canTranslate(source, tgt)
        val localReadyNow = localEligible && safeLocalReady(source, tgt)
        val edgeEligible = EdgeTranslationPolicy.canUseEdge(source, tgt)
        val edgeOpen = safeEdgeCircuitOpen()
        val plan = HybridTranslationPolicy.plan(
            mode = mode,
            localReady = localReadyNow,
            localEligible = localEligible,
            source = source,
            target = tgt,
            texTraAvailable = safeTexTraAvailable(),
            edgeCircuitOpen = edgeOpen,
            edgeEligible = edgeEligible
        )

        // 모델 미설치: 블로킹 다운로드 금지 — 백그라운드 1회 다운로드만 트리거
        if (mode != TranslationMode.ONLINE && LocalTranslatePolicy.shouldRequestBackgroundDownload(localEligible, localReadyNow, false)) {
            try {
                requestLocalDownload(source, tgt)
            } catch (_: Throwable) {
            }
        }

        var localMs = -1L
        var localAttempted = false
        val useEdgeGrace = plan.localFirst && plan.secondPass && edgeGraceMs > 0L && edgeEligible && !edgeOpen
        if (useEdgeGrace) {
            localAttempted = true
            val graceResult: HybridFirstStage? = coroutineScope {
                val localDeferred = async {
                    val t0 = clock()
                    val r = try { localTranslate(trimmed, tgt, source)?.trim()?.ifBlank { null } } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
                    Pair(r, (clock() - t0).coerceAtLeast(0L))
                }
                val edgeDeferred = async {
                    val t0 = clock()
                    val r = try {
                        withTimeoutOrNull(edgeGraceMs) {
                            if (safeEdgeCircuitOpen()) null else edgeTranslate(trimmed, tgt, source)?.trim()?.ifBlank { null }
                        }
                    } catch (e: CancellationException) { throw e } catch (_: Throwable) { null }
                    Pair(r, (clock() - t0).coerceAtLeast(0L))
                }
                val (edgeText, edgeElapsed) = edgeDeferred.await()
                if (!edgeText.isNullOrBlank()) {
                    localDeferred.cancel()
                    cache.put(cacheKey, edgeText)
                    HybridFirstStage(edgeText, false, -1L, edgeElapsed, HybridTranslationPolicy.Engine.EDGE.label, false, false, true)
                } else {
                    val (localText, localElapsed) = localDeferred.await()
                    localMs = localElapsed
                    if (!localText.isNullOrBlank()) {
                        try { onFirstPass(localText) } catch (e: CancellationException) { throw e } catch (_: Throwable) {}
                        HybridFirstStage(localText, true, localElapsed, -1L, "로컬", false, true, true)
                    } else null
                }
            }
            if (graceResult != null) return graceResult
        } else if (plan.localFirst) {
            localAttempted = true
            val started = clock()
            val local = try {
                localTranslate(trimmed, tgt, source)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            localMs = (clock() - started).coerceAtLeast(0L)
            val cleaned = local?.trim()
            if (!cleaned.isNullOrEmpty()) {
                try {
                    onFirstPass(cleaned)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                }
                if (!plan.secondPass) {
                    // LOCAL_ONLY: 로컬만으로 완료
                    return HybridFirstStage(cleaned, true, localMs, 0L, "로컬", false, false, true)
                }
                return HybridFirstStage(cleaned, true, localMs, -1L, "로컬", false, true, true)
            }
        }

        // 로컬 1차 없음(미설치/실패/ONLINE) → 온라인 단일 처리
        val startedOnline = clock()
        val (onlineText, onlineEngine) = runOnline(trimmed, tgt, source, plan.onlineOrder)
        val onlineMs = (clock() - startedOnline).coerceAtLeast(0L)
        if (!onlineText.isNullOrEmpty() && onlineText.isNotBlank()) {
            cache.put(cacheKey, onlineText)
            return HybridFirstStage(onlineText, false, localMs, onlineMs, onlineEngine, false, false, localAttempted)
        }
        // v0.9.11: 온라인 번역이 모두 실패하면(ONLINE 모드 등) 로컬 ML Kit 로 폴백해 원문 노출을 줄인다.
        if (HybridTranslationPolicy.shouldFallbackToLocal(mode, onlineText, localEligible, localReadyNow)) {
            val fallbackStarted = clock()
            val localFallback = try {
                localTranslate(trimmed, tgt, source)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            val cleaned = localFallback?.trim()
            if (!cleaned.isNullOrEmpty()) {
                try {
                    onFirstPass(cleaned)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                }
                val fallbackMs = (clock() - fallbackStarted).coerceAtLeast(0L)
                return HybridFirstStage(
                    text = cleaned,
                    fromLocal = true,
                    localFirstMs = fallbackMs,
                    onlineMs = onlineMs,
                    engineLabel = HybridTranslationPolicy.LOCAL_FALLBACK_LABEL,
                    cached = false,
                    needsSecondPass = false,
                    localAttempted = true
                )
            }
        }
        // 온라인도 실패 → 원문 유지(기존 동작과 동일)
        return HybridFirstStage(trimmed, false, localMs, onlineMs, onlineEngine, false, false, localAttempted)
    }

    /**
     * 2단계: HYBRID 로컬 1차 성공 뒤 Edge → Google 로 더 나은 번역을 받아온다(3,200ms 이하).
     * 실패·타임아웃이면 [HybridRefinement.translated] = null → 호출부가 1차를 유지한다.
     */
    suspend fun refine(
        text: String,
        target: String,
        source: String,
        firstText: String
    ): HybridRefinement {
        val trimmed = text.trim()
        val tgt = target.ifBlank { "ko" }
        if (trimmed.isEmpty()) return HybridRefinement(null, "", 0L, false, "빈 원문")
        val cacheKey = TranslationCache.key(trimmed, tgt, source)
        cache.get(cacheKey)?.let { cached ->
            val replace = HybridTranslationPolicy.shouldReplaceFirstPass(firstText, cached, true, true)
            return HybridRefinement(cached, "캐시", 0L, replace, if (replace) "캐시 교체" else "동일")
        }
        val order = HybridTranslationPolicy.edgeGoogleOrder(
            EdgeTranslationPolicy.canUseEdge(source, tgt),
            safeEdgeCircuitOpen()
        )
        val started = clock()
        val (onlineText, engineLabel) = runOnline(trimmed, tgt, source, order)
        val elapsed = (clock() - started).coerceAtLeast(0L)
        if (onlineText.isNullOrBlank()) {
            return HybridRefinement(null, engineLabel, elapsed, false, "실패·1차 유지")
        }
        cache.put(cacheKey, onlineText)
        val replace = HybridTranslationPolicy.shouldReplaceFirstPass(firstText, onlineText, true, true)
        return HybridRefinement(onlineText, engineLabel, elapsed, replace, if (replace) "예" else "아니오(동일)")
    }

    private suspend fun runOnline(
        text: String,
        target: String,
        source: String,
        order: List<HybridTranslationPolicy.Engine>
    ): Pair<String?, String> {
        if (order.isEmpty()) return Pair(null, "")
        var engineLabel = ""
        val result: String? = try {
            withTimeoutOrNull(secondPassTimeoutMs) {
                for (engine in order) {
                    val translated: String? = when (engine) {
                        HybridTranslationPolicy.Engine.TEXTTRA ->
                            texTraTranslate(text, target, source)?.ifBlank { null }
                        HybridTranslationPolicy.Engine.EDGE ->
                            if (safeEdgeCircuitOpen()) null else edgeTranslate(text, target, source)?.ifBlank { null }
                        HybridTranslationPolicy.Engine.GOOGLE ->
                            googleTranslate(text, target, source).ifBlank { null }
                    }
                    if (!translated.isNullOrBlank()) {
                        engineLabel = engine.label
                        return@withTimeoutOrNull translated.trim()
                    }
                }
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        return Pair(result, engineLabel)
    }

    private fun safeLocalReady(source: String, target: String): Boolean = try {
        localReady(source, target)
    } catch (_: Throwable) {
        false
    }

    private fun safeEdgeCircuitOpen(): Boolean = try {
        edgeCircuitOpen()
    } catch (_: Throwable) {
        false
    }

    private fun safeTexTraAvailable(): Boolean = try {
        texTraAvailable()
    } catch (_: Throwable) {
        false
    }
}

/** v0.9.9: 프로덕션 하이브리드 번역 러너(ML Kit 로컬 → Edge → Google / TexTra) 싱글턴 연결. */
object HybridTranslator {

    val runner: HybridTranslationRunner by lazy {
        HybridTranslationRunner(
            localTranslate = { text, target, source ->
                LocalMlKitTranslator.translate(text, target, source)
            },
            localReady = { source, target ->
                LocalMlKitTranslator.isReady(source, target)
            },
            requestLocalDownload = { source, target ->
                LocalMlKitTranslator.requestBackgroundDownload(source, target)
            },
            edgeTranslate = { text, target, source ->
                EdgeTranslator.translate(text, target, source)
            },
            edgeCircuitOpen = { EdgeTranslator.isCircuitOpen() },
            googleTranslate = { text, target, source ->
                Translator.googleTranslate(text, target, source)
            },
            texTraTranslate = { text, target, source ->
                TexTraTranslator.translate(text, target, source)
            },
            texTraAvailable = { TexTraTranslator.isAvailable() },
            cache = Translator.cache,
            edgeGraceMs = HybridTranslationPolicy.EDGE_GRACE_MS
        )
    }
}
