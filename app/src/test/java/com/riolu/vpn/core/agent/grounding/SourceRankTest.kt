package com.riolu.vpn.core.agent.grounding

import com.riolu.vpn.core.agent.WebSearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceRankTest {

    @Test
    fun 域名信号判定权威级别() {
        assertEquals(AuthorityTier.REPOSITORY, SourceRank.tierOf("https://github.com/python/cpython"))
        assertEquals(AuthorityTier.OFFICIAL_DOC, SourceRank.tierOf("https://docs.python.org/3/tutorial/"))
        assertEquals(AuthorityTier.INSTITUTION, SourceRank.tierOf("https://www.gov.cn/zhengce/"))
        assertEquals(AuthorityTier.AGGREGATOR, SourceRank.tierOf("https://blog.csdn.net/abc/details/1"))
        assertEquals(AuthorityTier.GENERAL, SourceRank.tierOf("https://example.com/article"))
    }

    @Test
    fun 官方文档排在聚合转载之前() {
        val hits = listOf(
            hit("CSDN 转载", "https://blog.csdn.net/abc/details/1", "片段"),
            hit("Python 官方文档", "https://docs.python.org/3/tutorial/", "官方说明片段"),
        )
        val ranked = SourceRank.rank("Python 教程", hits, 2)
        assertEquals(AuthorityTier.OFFICIAL_DOC, ranked.first().tier)
        assertTrue(ranked.first().score >= ranked.last().score)
    }

    @Test
    fun 规范化URL去重镜像页面() {
        val hits = listOf(
            hit("文档", "https://docs.python.org/3/tutorial/?utm_source=x", "片段"),
            hit("文档镜像", "https://docs.python.org/3/tutorial/", "另一段"),
        )
        val ranked = SourceRank.rank("Python", hits, 10)
        assertEquals(1, ranked.size)
    }

    private fun hit(title: String, url: String, snippet: String) =
        WebSearchHit(title = title, url = url, snippet = snippet, source = "test")
}
