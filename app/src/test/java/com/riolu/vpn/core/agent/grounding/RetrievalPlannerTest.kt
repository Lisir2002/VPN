package com.riolu.vpn.core.agent.grounding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalPlannerTest {

    @Test
    fun 时效问题命中时间硬触发并规划联网核实() {
        val plan = RetrievalPlanner.plan("今天最新的版本号是多少")
        assertTrue(plan.hardTriggers.contains("time"))
        assertTrue(plan.kind == QueryKind.FRESH_FACT || plan.kind == QueryKind.VERSION_PRICE_POLICY)
        assertTrue(plan.need == RetrievalNeed.VERIFY || plan.need == RetrievalNeed.ONLINE)
    }

    @Test
    fun 版本价格政策问题命中版本触发() {
        val plan = RetrievalPlanner.plan("Python 3.11 还支持这个写法吗")
        assertTrue(plan.hardTriggers.contains("version_price_policy"))
        assertEquals(QueryKind.VERSION_PRICE_POLICY, plan.kind)
    }

    @Test
    fun 价格问题归入版本价格政策类() {
        val plan = RetrievalPlanner.plan("这个套餐多少钱一年")
        assertEquals(QueryKind.VERSION_PRICE_POLICY, plan.kind)
    }

    @Test
    fun 本地证据充足且指向附件时优先本地不联网() {
        val local = LocalEvidence(hasAttachments = true)
        val plan = RetrievalPlanner.plan("帮我看看这个附件里的报告结论", local)
        assertEquals(RetrievalNeed.LOCAL, plan.need)
        assertEquals(QueryKind.LOCAL_EVIDENCE, plan.kind)
    }

    @Test
    fun 创作推理问题不触发联网() {
        val plan = RetrievalPlanner.plan("写一首关于秋天的诗")
        assertEquals(RetrievalNeed.NONE, plan.need)
        assertEquals(QueryKind.REASONING_CREATION, plan.kind)
        assertTrue(plan.hardTriggers.isEmpty())
    }

    @Test
    fun 外部实体问题规划联网检索() {
        val plan = RetrievalPlanner.plan("Rust 语言是什么")
        assertEquals(QueryKind.EXTERNAL_ENTITY, plan.kind)
        assertTrue(plan.need == RetrievalNeed.ONLINE || plan.need == RetrievalNeed.VERIFY)
    }

    @Test
    fun 空问题无需检索() {
        val plan = RetrievalPlanner.plan("   ")
        assertEquals(RetrievalNeed.NONE, plan.need)
        assertTrue(plan.subQueries.isEmpty())
    }
}
