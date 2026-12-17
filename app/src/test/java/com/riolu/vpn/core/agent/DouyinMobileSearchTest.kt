package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinMobileSearchTest {

    @Test
    fun 生成抖音移动端搜索页地址包含必要参数() {
        val url = WebSearchOptimizer.buildDouyinMobileSearchUrl("新拟态 个人主页", now = 1797480000000L)
        assertTrue(url.startsWith("https://so.douyin.com/s?"))
        assertTrue(url.contains("keyword=%E6%96%B0%E6%8B%9F%E6%80%81+%E4%B8%AA%E4%BA%BA%E4%B8%BB%E9%A1%B5"))
        assertTrue(url.contains("in_tfs=SEO"))
        assertTrue(url.contains("innerWidth=412"))
        assertTrue(url.contains("innerHeight=915"))
        assertTrue(url.contains("reloadNavStart=1797480000000"))
        assertTrue(url.contains("is_no_width_reload=1"))
    }

    @Test
    fun 解析抖音移动端搜索页的视频和网页卡片() {
        val html = """
            <html><body>
            <script nonce="x">try {
                let data = {"business_data":[
                  {"data_id":"1","type":1,"data":{"type":1,"aweme_info":{"aweme_id":"111","desc":"含 {大括号} 的新拟态 <em>个人主页</em> 教程","aweme_type":0,"author":{"nickname":"设计菌"},"statistics":{"digg_count":12000,"comment_count":34}}}},
                  {"data_id":"2","type":999,"data":{"aweme_list":[
                    {"aweme_id":"222","desc":"二号图文作品","aweme_type":68,"author":{"nickname":"二号作者"},"statistics":{"digg_count":5}}
                  ]}},
                  {"data_id":"3","type":999,"data":{"raw_data":{"display":{"display":{
                    "title":{"text":"<em>新拟态</em>官网示例"},
                    "summary":{"text":"这是摘要，里面也有 } 和一个引号 \" 以及更多说明"},
                    "info":{"url":"https://example.com/newmimicry"}
                  }}}}},
                  {"data_id":"4","type":999,"data":{"card_id":"douyin.doctype_related_search.related_word"}}
                ],"status_code":0,"render_info":[]};
            } catch(e) {}</script>
            <script>let data = {"business_data":[]}</script>
            </body></html>
        """.trimIndent()
        val hits = WebSearchParser.parseDouyinMobileHtml(html, 10)
        assertEquals(3, hits.size)
        val video = hits[0]
        assertEquals("https://www.douyin.com/video/111", video.url)
        assertEquals("douyin", video.source)
        assertTrue(video.title.contains("新拟态"))
        assertTrue(video.snippet.contains("作者：设计菌"))
        assertTrue(video.snippet.contains("赞 1.2万"))
        assertTrue(video.snippet.contains("评 34"))
        assertTrue(video.snippet.contains("含 {大括号}"))

        val note = hits[1]
        assertEquals("https://www.douyin.com/note/222", note.url)
        assertEquals("二号图文作品", note.title)

        val web = hits[2]
        assertEquals("https://example.com/newmimicry", web.url)
        assertEquals("新拟态官网示例", web.title)
        assertEquals("抖音网页", web.source)
        assertTrue(web.snippet.contains("这是摘要"))
    }

    @Test
    fun 空结果与转义脚本不会误解析() {
        val empty = """<html><script>let data = {"business_data":[],"status_code":0};</script></html>"""
        assertTrue(WebSearchParser.parseDouyinMobileHtml(empty, 10).isEmpty())
        val escaped = """<html><script>let s = "let data = {\\\"business_data\\\":[{\\\"data\\\":{\\\"aweme_info\\\":{\\\"aweme_id\\\":\\\"9\\\",\\\"desc\\\":\\\"假\\\"}}}]}";</script></html>"""
        assertTrue(WebSearchParser.parseDouyinMobileHtml(escaped, 10).isEmpty())
    }
}
