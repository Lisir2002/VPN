package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class WebSearchOptimizerTest {

    @Test
    fun 规范化URL去掉追踪参数并排序查询参数() {
        val canonical = WebSearchOptimizer.canonicalUrl(
            "https://Example.com/path/?utm_source=abc&b=2&a=1&gclid=x#section",
        )
        assertEquals("https://example.com/path?a=1&b=2", canonical)
        assertEquals("https://example.com/", WebSearchOptimizer.canonicalUrl("https://example.com"))
        assertEquals("example.com", WebSearchOptimizer.domainOf("https://www.example.com/a"))
    }

    @Test
    fun 复杂查询保留原查询并拆分互补子查询() {
        val queries = WebSearchOptimizer.buildQueries("上下文压缩工具有哪些阈值？如何手动触发压缩？")
        assertEquals(3, queries.size)
        assertEquals("上下文压缩工具有哪些阈值？如何手动触发压缩？", queries[0])
        assertTrue(queries.any { it.contains("阈值") })
        assertTrue(queries.any { it.contains("手动触发") })
        assertEquals(1, WebSearchOptimizer.buildQueries("Alpine PostgreSQL 安装").size)
    }

    @Test
    fun 多路结果按URL去重融合并优先相关性高的结果() {
        val list1 = listOf(
            WebSearchHit("无关结果", "https://other.com/a", "完全无关内容", source = "bing"),
            WebSearchHit("上下文压缩工具", "https://docs.example.com/compress?utm_source=x", "介绍阈值和摘要", source = "bing"),
        )
        val list2 = listOf(
            WebSearchHit("上下文压缩工具文档", "https://docs.example.com/compress/", "支持手动触发压缩工具", source = "bing"),
            WebSearchHit("另一个站点", "https://another.com/x", "上下文压缩和工具说明", source = "bing"),
        )
        val ranked = WebSearchOptimizer.rank("上下文压缩工具", listOf(list1, list2), 2, maxPerDomain = 1)
        assertEquals(2, ranked.size)
        assertEquals("https://docs.example.com/compress", WebSearchOptimizer.canonicalUrl(ranked[0].url))
        assertTrue(ranked[0].snippet.contains("阈值"))
        assertTrue(ranked[0].snippet.contains("手动触发"))
        assertTrue(ranked[1].url.contains("another.com"))
    }

    @Test
    fun 域名限制与搜索引擎自动选择() {
        assertEquals("github.com", WebSearchOptimizer.normalizeSite("https://GitHub.com/org/repo"))
        assertEquals("docs.python.org", WebSearchOptimizer.normalizeSite("docs.python.org"))
        assertNull(WebSearchOptimizer.normalizeSite("not a site"))
        assertEquals("查询 site:github.com", WebSearchOptimizer.applySite("查询", "github.com"))
        assertEquals("github", WebSearchOptimizer.detectEngine("auto", "找 GitHub 开源项目"))
        assertEquals("douyin", WebSearchOptimizer.detectEngine("auto", "抖音 美食视频"))
        assertEquals("bing", WebSearchOptimizer.detectEngine("auto", "今天的天气"))
        assertEquals("bing", WebSearchOptimizer.detectEngine("bing", "抖音 美食视频"))
    }

    @Test
    fun 必应跳转链接还原与RSS附加字段解析() {
        val target = "https://example.com/article?id=1"
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(target.toByteArray())
        val redirect = "https://www.bing.com/ck/a?u=a1$encoded&other=1"
        assertEquals(target, WebSearchParser.unwrapBingRedirect(redirect))
        val xml = """
            <rss><channel><item>
              <title>标题</title><link>$redirect</link>
              <description>摘要</description><pubDate>Mon, 01 Jan 2026 00:00:00 GMT</pubDate>
            </item></channel></rss>
        """.trimIndent()
        val hits = WebSearchParser.parseBingRss(xml, 5)
        assertEquals(target, hits[0].url)
        assertEquals("Mon, 01 Jan 2026 00:00:00 GMT", hits[0].published)
        assertEquals("bing", hits[0].source)
    }

    @Test
    fun 网页正文提取去除脚本导航并挑选相关段落() {
        val html = """
            <html><head><script>alert('bad')</script><style>.ad{color:red}</style></head>
            <body>
              <nav>首页 登录 注册</nav>
              <p>今天天气不错，适合出门散步。</p>
              <p>上下文压缩工具会保留最近对话，并生成结构化摘要。</p>
              <p>PostgreSQL 向量数据库用于长期记忆检索。</p>
            </body></html>
        """.trimIndent()
        val excerpt = WebPageExtractor.extract(html, "上下文压缩 工具 阈值", maxPassages = 1, maxChars = 200)
        assertTrue(excerpt.contains("上下文压缩工具"))
        assertFalse(excerpt.contains("alert"))
        assertFalse(excerpt.contains("首页"))
        assertFalse(excerpt.contains("今天天气不错"))
    }
}
