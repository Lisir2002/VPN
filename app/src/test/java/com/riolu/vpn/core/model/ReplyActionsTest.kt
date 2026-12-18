package com.riolu.vpn.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyActionsTest {

    @Test
    fun 流式中停止空正文与无正式段都不显示操作栏() {
        assertFalse(ReplyActionsPolicy.shouldShow("答案", streaming = true, stopped = false, hasFinal = true))
        assertFalse(ReplyActionsPolicy.shouldShow("答案", streaming = false, stopped = true, hasFinal = true))
        assertFalse(ReplyActionsPolicy.shouldShow("", streaming = false, stopped = false, hasFinal = true))
        assertFalse(ReplyActionsPolicy.shouldShow("答案", streaming = false, stopped = false, hasFinal = false))
    }

    @Test
    fun 完成态正式回复显示操作栏() {
        assertTrue(ReplyActionsPolicy.shouldShow("最终答案", streaming = false, stopped = false, hasFinal = true))
    }

    @Test
    fun 纯文本提取保留代码块原始内容() {
        val markdown = """
            下面是示例：

            ```kotlin
            fun main() { println("hi") }
            ```

            结束。
        """.trimIndent()
        val plain = ReplyPlainText.extract(markdown)
        assertTrue(plain.contains("fun main() { println(\"hi\") }"))
        assertFalse(plain.contains("```"))
    }

    @Test
    fun 纯文本提取去除粗体斜体行内代码与链接标记() {
        val plain = ReplyPlainText.extract("这是 **粗体**、*斜体*、`code` 与 [官网](https://example.com)")
        assertEquals("这是 粗体、斜体、code 与 官网", plain)
    }

    @Test
    fun 纯文本提取保留列表与表格可读结构() {
        val markdown = """
            列表：
            - 第一项
            - 第二项

            | 名称 | 版本 |
            | --- | --- |
            | VPN | rc77 |
        """.trimIndent()
        val plain = ReplyPlainText.extract(markdown)
        assertTrue(plain.contains("• 第一项"))
        assertTrue(plain.contains("• 第二项"))
        assertTrue(plain.contains("名称 | 版本"))
        assertTrue(plain.contains("VPN | rc77"))
    }

    @Test
    fun 空输入返回空串() {
        assertEquals("", ReplyPlainText.extract(""))
        assertEquals("", ReplyPlainText.extract("   "))
    }
}
