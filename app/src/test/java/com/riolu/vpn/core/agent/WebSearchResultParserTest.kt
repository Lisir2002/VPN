package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchResultParserTest {

    @Test
    fun 解析编号搜索结果与元信息() {
        val raw = """
            必应搜索「王者荣耀」共 2 条结果，已去重并重排：

            [1] 王者荣耀官方网站-腾讯游戏
               https://pvp.qq.com/
               来源 bing · 域名 pvp.qq.com · 时间 周三, 16 12月 2026 15:34:00 GMT
               腾讯天美工作室推出的英雄竞技手游

            [2] 王者荣耀资料站
               https://pvp.qq.com/cp/a20170829bbgxsm/index.html
               来源 bing · 域名 pvp.qq.com · 时间 周三, 16 12月 2026 21:04:00 GMT
               丰富的游戏模式等你参与
               正文摘录: 跨服匹配秒开局
        """.trimIndent()
        val cards = WebSearchResultParser.parse(raw)
        assertNotNull(cards)
        cards!!
        assertTrue(cards.summary.contains("必应搜索"))
        assertEquals(2, cards.items.size)
        val first = cards.items[0]
        assertEquals(1, first.index)
        assertEquals("王者荣耀官方网站-腾讯游戏", first.title)
        assertEquals("https://pvp.qq.com/", first.url)
        assertEquals("pvp.qq.com", first.domain)
        assertEquals("必应", first.source)
        assertEquals("2026-12-16", first.published)
        assertEquals("腾讯天美工作室推出的英雄竞技手游", first.snippet)
        val second = cards.items[1]
        assertEquals("跨服匹配秒开局", second.excerpt)
    }

    @Test
    fun 非结果文本回退为空() {
        assertNull(WebSearchResultParser.parse("在必应搜索没有找到相关内容"))
        assertNull(WebSearchResultParser.parse(""))
    }

    @Test
    fun 忽略缺少合法链接的条目() {
        val cards = WebSearchResultParser.parse(
            """
            [1] 无效条目
               javascript:alert(1)
               来源 bing
               描述
            [2] 有效条目
               https://example.com/a
               描述
            """.trimIndent(),
        )
        assertNotNull(cards)
        assertEquals(1, cards!!.items.size)
        assertEquals(2, cards.items.single().index)
    }
}
