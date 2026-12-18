package com.riolu.vpn.core.agent.grounding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalBudgetTest {

    @Test
    fun 初始预算未耗尽() {
        val budget = RetrievalBudget()
        assertFalse(budget.exhausted)
        assertEquals(null, budget.stopReason)
    }

    @Test
    fun 达到轮次上限停止并给出原因() {
        val budget = RetrievalBudget().record(rounds = 3, elapsedMs = 1_000, results = 3, contextChars = 1_000)
        assertTrue(budget.exhausted)
        assertNotNull(budget.stopReason)
        assertTrue(budget.stopReason!!.contains("轮次"))
    }

    @Test
    fun 达到耗时上限停止() {
        val budget = RetrievalBudget().record(rounds = 1, elapsedMs = 60_001, results = 2, contextChars = 800)
        assertTrue(budget.exhausted)
        assertTrue(budget.stopReason!!.contains("耗时"))
    }

    @Test
    fun 达到结果条数上限停止() {
        val budget = RetrievalBudget().record(rounds = 1, elapsedMs = 1_000, results = 10, contextChars = 800)
        assertTrue(budget.exhausted)
        assertTrue(budget.stopReason!!.contains("条数"))
    }

    @Test
    fun 达到上下文长度上限停止() {
        val budget = RetrievalBudget().record(rounds = 1, elapsedMs = 1_000, results = 2, contextChars = 12_001)
        assertTrue(budget.exhausted)
        assertTrue(budget.stopReason!!.contains("上下文"))
    }

    @Test
    fun 未超限时不停止() {
        val budget = RetrievalBudget().record(rounds = 1, elapsedMs = 5_000, results = 4, contextChars = 3_000)
        assertFalse(budget.exhausted)
    }
}
