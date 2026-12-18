package com.riolu.vpn.core.agent.grounding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EvidenceAssessorTest {

    private val now = System.currentTimeMillis()

    @Test
    fun 没有证据时判定不足且无需回答支撑() {
        val bundle = EvidenceAssessor.assess(emptyList(), now)
        assertFalse(bundle.sufficient)
        assertTrue(bundle.notes.any { it.contains("未核实") })
    }

    @Test
    fun 单一官方来源标记单源但仍算充分() {
        val claims = listOf(
            EvidenceClaim("Python 版本", "https://docs.python.org/3/", snippet = "当前稳定版本为 3.13", tier = AuthorityTier.OFFICIAL_DOC),
        )
        val bundle = EvidenceAssessor.assess(claims, now)
        assertEquals(EvidenceStatus.SINGLE_SOURCE, bundle.claims.first().status)
        assertTrue(bundle.sufficient)
        assertFalse(bundle.conflict)
    }

    @Test
    fun 多来源版本数字不一致标记冲突并并列() {
        val claims = listOf(
            EvidenceClaim("Python 版本", "https://docs.example.com/a", snippet = "版本是 2.1", tier = AuthorityTier.GENERAL),
            EvidenceClaim("Python 版本", "https://docs.example.com/b", snippet = "版本是 3.0", tier = AuthorityTier.GENERAL),
        )
        val bundle = EvidenceAssessor.assess(claims, now)
        assertTrue(bundle.conflict)
        assertTrue(bundle.claims.all { it.status == EvidenceStatus.CONFLICT })
    }

    @Test
    fun 聚合转载来源标记二手且证据不足() {
        val claims = listOf(
            EvidenceClaim("价格", "https://blog.csdn.net/a", snippet = "售价 99 元", tier = AuthorityTier.AGGREGATOR),
        )
        val bundle = EvidenceAssessor.assess(claims, now)
        assertEquals(EvidenceStatus.SECONDARY, bundle.claims.first().status)
        assertFalse(bundle.sufficient)
    }

    @Test
    fun 过期来源标记陈旧() {
        val claims = listOf(
            EvidenceClaim("旧版本", "https://example.com/old", published = "2000-01-01", snippet = "早期说明", tier = AuthorityTier.GENERAL),
        )
        val bundle = EvidenceAssessor.assess(claims, now)
        assertEquals(EvidenceStatus.STALE, bundle.claims.first().status)
        assertTrue(bundle.notes.any { it.contains("时效") })
    }

    @Test
    fun 多官方来源一致标记支撑() {
        val claims = listOf(
            EvidenceClaim("发布时间", "https://docs.example.com/a", snippet = "2026 年发布", tier = AuthorityTier.OFFICIAL_DOC),
            EvidenceClaim("发布时间", "https://www.example.org/b", snippet = "2026 年发布", tier = AuthorityTier.INSTITUTION),
        )
        val bundle = EvidenceAssessor.assess(claims, now)
        assertTrue(bundle.claims.all { it.status == EvidenceStatus.SUPPORT })
        assertTrue(bundle.sufficient)
        assertFalse(bundle.conflict)
    }
}
