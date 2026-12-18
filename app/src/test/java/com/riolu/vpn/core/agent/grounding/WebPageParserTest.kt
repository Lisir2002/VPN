package com.riolu.vpn.core.agent.grounding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebPageParserTest {

    private val html = """
        <html>
        <head>
          <title>示例页面</title>
          <link rel="canonical" href="https://example.com/page">
          <meta name="author" content="张三">
          <meta property="article:published_time" content="2026-01-02">
          <meta property="og:site_name" content="示例站">
          <script type="application/ld+json">{"@context":"https://schema.org"}</script>
        </head>
        <body>
          <h1>主标题</h1>
          <h2>小节</h2>
          <p>正文段落内容。</p>
          <ul><li>要点一</li><li>要点二</li></ul>
          <table><tr><th>列A</th><th>列B</th></tr><tr><td>1</td><td>2</td></tr></table>
          <pre><code>val x = 1</code></pre>
          <blockquote>引用一句话</blockquote>
          <a href="/docs/rel">相对链接</a>
        </body></html>
    """.trimIndent()

    @Test
    fun 提取标题作者时间站点与规范地址() {
        val page = WebPageParser.parse(html, "https://example.com/page")
        assertEquals("示例页面", page.title)
        assertEquals("张三", page.author)
        assertEquals("2026-01-02", page.published)
        assertEquals("示例站", page.site)
        assertEquals("https://example.com/page", page.canonicalUrl)
    }

    @Test
    fun 提取标题层级列表表格代码块引用与JSONLD() {
        val page = WebPageParser.parse(html, "https://example.com/page")
        assertEquals(2, page.headings.size)
        assertEquals("主标题", page.headings.first().text)
        assertEquals(listOf("要点一", "要点二"), page.lists.first())
        assertEquals(listOf("列A", "列B"), page.tables.first().rows.first())
        assertTrue(page.codeBlocks.any { it.contains("val x = 1") })
        assertTrue(page.quotes.any { it.contains("引用一句话") })
        assertEquals(1, page.jsonLd.size)
    }

    @Test
    fun 相对链接按基准地址绝对化() {
        val page = WebPageParser.parse(html, "https://example.com/page")
        assertEquals("https://example.com/docs/rel", page.links.first().href)
    }

    @Test
    fun 空白页面返回空结构() {
        val page = WebPageParser.parse("", "https://example.com")
        assertTrue(page.text.isBlank())
        assertTrue(page.headings.isEmpty())
        assertEquals("https://example.com", page.finalUrl)
    }
}
