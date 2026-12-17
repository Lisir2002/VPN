package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebFetchToolsTest {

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
    fun 搜索服务配置只保留免密钥来源并归一化旧值() {
        val empty = SearchProviderConfig().normalized()
        assertEquals("auto", empty.primary)
        assertEquals("自动 · 必应", empty.primaryLabel())
        assertEquals("auto", SearchProviderConfig("unknown").normalized().primary)
        assertEquals("auto", SearchProviderConfig("searxng").normalized().primary)
        assertEquals("auto", SearchProviderConfig("tavily").normalized().primary)
        assertEquals("auto", SearchProviderConfig("bocha").normalized().primary)
        assertEquals("bing", SearchProviderConfig("bing").normalized().primary)
        assertEquals("必应", SearchProviderConfig.labelOf("bing"))
        assertEquals("GitHub", SearchProviderConfig.labelOf("github"))
        assertEquals(listOf("auto", "bing"), SearchProviderConfig.PRIMARY_OPTIONS)
    }
}
