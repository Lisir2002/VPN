package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebFetchToolsTest {

    @Test
    fun 解析SearXNG搜索结果() {
        val json = """
            {"results":[
              {"title":"Kotlin 文档","url":"https://kotlinlang.org/docs","content":"Kotlin 语言文档","engine":"google","publishedDate":"2026-01-02"},
              {"title":"<b>转义</b> 标题","url":"https://example.com/a","content":"内容 &amp; 摘要","engine":"bing"}
            ]}
        """.trimIndent()
        val hits = WebSearchParser.parseSearxngJson(json, 5)
        assertEquals(2, hits.size)
        assertEquals("Kotlin 文档", hits[0].title)
        assertEquals("searxng/google", hits[0].source)
        assertEquals("2026-01-02", hits[0].published)
        assertEquals("转义 标题", hits[1].title)
        assertEquals("内容 & 摘要", hits[1].snippet)
        assertEquals("searxng/bing", hits[1].source)
    }

    @Test
    fun 解析Tavily搜索结果() {
        val json = """
            {"results":[
              {"title":"Compose 指南","url":"https://developer.android.com/jetpack/compose","content":"Jetpack Compose 文档","published_date":"2025-12-01"}
            ]}
        """.trimIndent()
        val hits = WebSearchParser.parseTavilyJson(json, 5)
        assertEquals(1, hits.size)
        assertEquals("Compose 指南", hits[0].title)
        assertEquals("tavily", hits[0].source)
        assertEquals("2025-12-01", hits[0].published)
        assertTrue(hits[0].snippet.contains("Jetpack Compose"))
        assertTrue(WebSearchParser.parseTavilyJson("not json", 5).isEmpty())
    }

    @Test
    fun 解析博查搜索结果并优先使用摘要() {
        val json = """
            {"code":200,"data":{"webPages":{"value":[
              {"name":"容器部署","url":"https://example.com/deploy","summary":"详细摘要内容","snippet":"短摘要","siteName":"示例站","datePublished":"2026-02-03"}
            ]}}}
        """.trimIndent()
        val hits = WebSearchParser.parseBochaJson(json, 5)
        assertEquals(1, hits.size)
        assertEquals("容器部署", hits[0].title)
        assertEquals("bocha", hits[0].source)
        assertEquals("[示例站] 详细摘要内容", hits[0].snippet)
        assertEquals("2026-02-03", hits[0].published)
        assertTrue(WebSearchParser.parseBochaJson("{\"code\":401}", 5).isEmpty())
    }

    @Test
    fun 正文提取清理脚本导航并保留标题段落() {
        val html = """
            <html><head><title>测试页</title><style>body{color:red}</style></head>
            <body>
              <nav>导航菜单 不应该出现</nav>
              <h1>容器内搜索工具</h1>
              <p>第一段正文，介绍 web_fetch 如何提取网页内容。</p>
              <script>var hidden = "脚本内容";</script>
              <ul><li>要点一</li><li>要点二</li></ul>
              <footer>页脚版权</footer>
            </body></html>
        """.trimIndent()
        val text = WebPageExtractor.readableText(html)
        assertTrue(text.contains("# 容器内搜索工具"))
        assertTrue(text.contains("第一段正文"))
        assertTrue(text.contains("- 要点一"))
        assertFalse(text.contains("脚本内容"))
        assertFalse(text.contains("导航菜单"))
        assertFalse(text.contains("页脚版权"))
        assertFalse(text.contains("color:red"))
    }

    @Test
    fun 正文摘录按查询挑选相关段落() {
        val html = """
            <html><body>
              <p>今天天气晴朗适合出门散步。</p>
              <p>上下文压缩工具通常在上下文接近上限时触发，并把旧对话总结成摘要。</p>
              <p>另一段无关的娱乐新闻内容。</p>
            </body></html>
        """.trimIndent()
        val excerpt = WebPageExtractor.extract(html, "上下文压缩工具什么时候触发", maxPassages = 1, maxChars = 120)
        assertNotNull(excerpt)
        assertTrue(excerpt.contains("上下文压缩工具"))
        assertTrue(excerpt.length <= 120)
    }

    @Test
    fun 搜索服务配置归一化与优先级() {
        val empty = SearchProviderConfig().normalized()
        assertEquals("auto", empty.primary)
        assertEquals(null, empty.preferredConfiguredProvider())
        val bochaOnly = SearchProviderConfig(primary = "unknown", bochaKey = " k ").normalized()
        assertEquals("auto", bochaOnly.primary)
        assertEquals("bocha", bochaOnly.preferredConfiguredProvider())
        assertEquals("博查", SearchProviderConfig.labelOf("bocha"))
        val both = SearchProviderConfig(searxngUrl = " https://s.example.com/ ", tavilyKey = "t").normalized()
        assertEquals("https://s.example.com", both.searxngUrl)
        assertEquals("searxng", both.preferredConfiguredProvider())
        assertTrue(both.isConfigured("searxng"))
        assertFalse(SearchProviderConfig().isConfigured("tavily"))
        assertTrue(SearchProviderConfig().isConfigured("bing"))
    }
}
