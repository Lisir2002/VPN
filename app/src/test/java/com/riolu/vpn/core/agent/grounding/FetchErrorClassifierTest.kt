package com.riolu.vpn.core.agent.grounding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FetchErrorClassifierTest {

    @Test
    fun 超时归类为超时错误() {
        assertEquals(FetchError.TIMEOUT, FetchErrorClassifier.classify(null, "connect timed out"))
    }

    @Test
    fun 登录付费与401归类为登录墙() {
        assertEquals(FetchError.LOGIN_PAYWALL, FetchErrorClassifier.classify(401, "unauthorized"))
        assertEquals(FetchError.LOGIN_PAYWALL, FetchErrorClassifier.classify(null, "需要登录后查看"))
    }

    @Test
    fun 风控拦截403归类为被拦截() {
        assertEquals(FetchError.BLOCKED, FetchErrorClassifier.classify(403, "forbidden 风控访问被拒绝"))
    }

    @Test
    fun 其他HTTP状态归类为HTTP错误() {
        assertEquals(FetchError.HTTP_ERROR, FetchErrorClassifier.classify(500, "HTTP 500"))
    }

    @Test
    fun 二进制非文本归类为非文本() {
        assertEquals(FetchError.NON_TEXT, FetchErrorClassifier.classify(null, "binary 压缩包内容"))
    }

    @Test
    fun 未归类错误返回未知() {
        assertEquals(FetchError.UNKNOWN, FetchErrorClassifier.classify(null, "something odd"))
    }

    @Test
    fun 脚本占比高且正文过短判定为动态渲染() {
        val scripts = "<script></script>".repeat(4)
        assertTrue(FetchErrorClassifier.looksLikeJsRender(scripts, "很短"))
        assertFalse(FetchErrorClassifier.looksLikeJsRender(scripts, "正文已经足够长，超过两百个字符内容" + "细节".repeat(60)))
    }

    @Test
    fun 扩展名与内容类型判定文件类型() {
        assertEquals(FileKind.PDF, FileKindDetector.kindOf("https://example.com/a.pdf", null))
        assertEquals(FileKind.CSV, FileKindDetector.kindOf("https://example.com/data.csv", null))
        assertEquals(FileKind.ARCHIVE, FileKindDetector.kindOf("https://example.com/pack.zip", null))
        assertEquals(FileKind.IMAGE, FileKindDetector.kindOf("https://example.com/i.png", null))
        assertEquals(FileKind.HTML, FileKindDetector.kindOf("https://example.com/page", "text/html"))
        assertEquals(FileKind.CODE, FileKindDetector.kindOf("https://example.com/main.kt", null))
        assertEquals(FileKind.OTHER, FileKindDetector.kindOf("https://example.com/unknown.xyz", null))
    }
}
