package com.mdkdw1.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.9.9: 하이브리드 번역 모드/순서/교체 규칙 테스트.
 */
class HybridTranslationPolicyTest {

    @Test
    fun defaultMode_isHybrid_andLabelsMatchChips() {
        assertEquals(TranslationMode.HYBRID, TranslationMode.DEFAULT)
        assertEquals(TranslationMode.HYBRID, TranslationMode.fromName(null))
        assertEquals(TranslationMode.HYBRID, TranslationMode.fromName("HYBRID"))
        assertEquals(TranslationMode.ONLINE, TranslationMode.fromName("online"))
        assertEquals(TranslationMode.LOCAL, TranslationMode.fromName("LOCAL"))
        assertEquals(TranslationMode.HYBRID, TranslationMode.fromName("bogus"))
        assertEquals("하이브리드", TranslationMode.HYBRID.label)
        assertEquals("온라인", TranslationMode.ONLINE.label)
        assertEquals("로컬", TranslationMode.LOCAL.label)
    }

    @Test
    fun secondPassTimeout_isAtMost3200ms() {
        assertTrue(HybridTranslationPolicy.SECOND_PASS_TIMEOUT_MS <= 3_200L)
        assertTrue(HybridTranslationPolicy.ONLINE_TIMEOUT_MS <= 3_200L)
    }

    @Test
    fun hybrid_localReady_usesLocalFirstThenEdgeGoogleSecondPass() {
        val plan = HybridTranslationPolicy.plan(
            mode = TranslationMode.HYBRID,
            localReady = true,
            localEligible = true,
            source = "ja",
            target = "ko",
            texTraAvailable = false,
            edgeCircuitOpen = false,
            edgeEligible = true
        )
        assertTrue(plan.localFirst)
        assertTrue(plan.secondPass)
        assertEquals(listOf(HybridTranslationPolicy.Engine.EDGE, HybridTranslationPolicy.Engine.GOOGLE), plan.onlineOrder)
    }

    @Test
    fun hybrid_localNotReady_singleOnlinePass() {
        val plan = HybridTranslationPolicy.plan(
            mode = TranslationMode.HYBRID,
            localReady = false,
            localEligible = true,
            source = "ja",
            target = "ko",
            texTraAvailable = true,
            edgeCircuitOpen = false,
            edgeEligible = true
        )
        assertFalse(plan.localFirst)
        assertFalse(plan.secondPass)
        // HYBRID 2차/단일 온라인은 TexTra 없이 Edge → Google
        assertEquals(listOf(HybridTranslationPolicy.Engine.EDGE, HybridTranslationPolicy.Engine.GOOGLE), plan.onlineOrder)
    }

    @Test
    fun onlineMode_withTexTraOrderIsTexTraEdgeGoogle() {
        val plan = HybridTranslationPolicy.plan(
            mode = TranslationMode.ONLINE,
            localReady = true,
            localEligible = true,
            source = "ja",
            target = "ko",
            texTraAvailable = true,
            edgeCircuitOpen = false,
            edgeEligible = true
        )
        assertFalse(plan.localFirst)
        assertEquals(
            listOf(
                HybridTranslationPolicy.Engine.TEXTTRA,
                HybridTranslationPolicy.Engine.EDGE,
                HybridTranslationPolicy.Engine.GOOGLE
            ),
            plan.onlineOrder
        )
    }

    @Test
    fun onlineMode_withoutTexTra_isEdgeGoogle() {
        val plan = HybridTranslationPolicy.plan(
            mode = TranslationMode.ONLINE,
            localReady = false,
            localEligible = false,
            source = "ja",
            target = "ko",
            texTraAvailable = false,
            edgeCircuitOpen = false,
            edgeEligible = true
        )
        assertEquals(listOf(HybridTranslationPolicy.Engine.EDGE, HybridTranslationPolicy.Engine.GOOGLE), plan.onlineOrder)
    }

    @Test
    fun edgeCircuitOpen_orAutoSource_skipsEdgeStraightToGoogle() {
        val open = HybridTranslationPolicy.edgeGoogleOrder(edgeEligible = true, edgeCircuitOpen = true)
        assertEquals(listOf(HybridTranslationPolicy.Engine.GOOGLE), open)
        val auto = HybridTranslationPolicy.edgeGoogleOrder(edgeEligible = false, edgeCircuitOpen = false)
        assertEquals(listOf(HybridTranslationPolicy.Engine.GOOGLE), auto)
        val healthy = HybridTranslationPolicy.edgeGoogleOrder(edgeEligible = true, edgeCircuitOpen = false)
        assertEquals(listOf(HybridTranslationPolicy.Engine.EDGE, HybridTranslationPolicy.Engine.GOOGLE), healthy)
    }

    @Test
    fun localMode_neverRunsSecondPass_butKeepsOnlineFallback() {
        val ready = HybridTranslationPolicy.plan(
            mode = TranslationMode.LOCAL,
            localReady = true,
            localEligible = true,
            source = "en",
            target = "ko",
            texTraAvailable = true,
            edgeCircuitOpen = false,
            edgeEligible = true
        )
        assertTrue(ready.localFirst)
        assertFalse(ready.secondPass)
        assertEquals(listOf(HybridTranslationPolicy.Engine.EDGE, HybridTranslationPolicy.Engine.GOOGLE), ready.onlineOrder)

        val missing = HybridTranslationPolicy.plan(
            mode = TranslationMode.LOCAL,
            localReady = false,
            localEligible = true,
            source = "en",
            target = "ko",
            texTraAvailable = false,
            edgeCircuitOpen = false,
            edgeEligible = true
        )
        assertFalse(missing.localFirst)
        assertFalse(missing.secondPass)
        assertEquals(listOf(HybridTranslationPolicy.Engine.EDGE, HybridTranslationPolicy.Engine.GOOGLE), missing.onlineOrder)
    }

    @Test
    fun meaningfulDifference_ignoresWhitespaceCaseAndTrailingPunctuation() {
        assertFalse(HybridTranslationPolicy.isMeaningfullyDifferent("안녕하세요", "안녕하세요."))
        assertFalse(HybridTranslationPolicy.isMeaningfullyDifferent("Hello  world", "hello world"))
        assertFalse(HybridTranslationPolicy.isMeaningfullyDifferent("", "뭔가"))
        assertFalse(HybridTranslationPolicy.isMeaningfullyDifferent("뭔가", "   "))
        assertTrue(HybridTranslationPolicy.isMeaningfullyDifferent("안녕하세요", "안녕하십니까"))
        assertTrue(HybridTranslationPolicy.isMeaningfullyDifferent("로컬 번역", "더 정확한 온라인 번역"))
    }

    @Test
    fun shouldReplaceFirstPass_requiresDeliveredCurrentAndDifferent() {
        assertTrue(HybridTranslationPolicy.shouldReplaceFirstPass("로컬", "정제", true, true))
        assertFalse("1차가 표시되지 않았으면 교체 아님", HybridTranslationPolicy.shouldReplaceFirstPass("로컬", "정제", false, true))
        assertFalse("시크/다음 발화로 폐기됐으면 교체 아님", HybridTranslationPolicy.shouldReplaceFirstPass("로컬", "정제", true, false))
        assertFalse("2차가 비었으면 교체 아님", HybridTranslationPolicy.shouldReplaceFirstPass("로컬", " ", true, true))
        assertFalse("같은 결과면 교체 아님", HybridTranslationPolicy.shouldReplaceFirstPass("로컬", "로컬", true, true))
    }

    @Test
    fun formatDiag_matchesRequiredLogShape() {
        assertEquals(
            "로컬1차 150ms | 2차(Edge) 420ms | 교체=예",
            HybridTranslationPolicy.formatDiag(150L, "Edge", 420L, "예")
        )
        assertEquals(
            "로컬1차 없음 | 2차(Google) 300ms | 교체=아니오",
            HybridTranslationPolicy.formatDiag(-1L, "Google", 300L, "아니오")
        )
        assertTrue(HybridTranslationPolicy.formatDiag(-1L, "", -1L, "대기").contains("로컬1차 없음"))
    }
}
