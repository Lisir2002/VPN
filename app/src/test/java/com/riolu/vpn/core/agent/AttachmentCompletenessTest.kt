package com.riolu.vpn.core.agent

import com.riolu.vpn.core.agent.text.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentCompletenessTest {

    @Test
    fun `未截断文本给出一起始行段与false标记`() {
        val text = AttachmentCompleteness.text(137, 137, false)
        assertEquals(
            "行段：1–137 / 137（行号从 1 起） · truncated: false（未截断：副本即全文，已包含全部 137 行）",
            text,
        )
    }

    @Test
    fun `截断文本保留原文总行数并标记true`() {
        val text = AttachmentCompleteness.text(800, 1234, true)
        assertTrue(text.startsWith("行段：1–800 / 1234（行号从 1 起） · truncated: true"))
        assertTrue(text.contains("原文共 1234 行"))
    }

    @Test
    fun `旧记录缺少总行数时截断文案不编造原文行数`() {
        val text = AttachmentCompleteness.text(800, 0, true)
        assertTrue(text.startsWith("行段：1–800 / 800（行号从 1 起） · truncated: true"))
        assertTrue(text.contains("原文总行数未记录"))
    }

    @Test
    fun `文档副本完整性区分截断与未截断并给出总行数`() {
        val ok = AttachmentCompleteness.document(42, 42, false)
        assertTrue(ok.startsWith("行段：1–42 / 42（行号从 1 起） · truncated: false"))
        assertTrue(ok.contains("副本即全部可提取正文"))
        val cut = AttachmentCompleteness.document(42, 120, true)
        assertTrue(cut.startsWith("行段：1–42 / 120（行号从 1 起） · truncated: true"))
        assertTrue(cut.contains("原文共 120 行"))
    }

    @Test
    fun `零行不输出一至零的异常区间`() {
        val zero = AttachmentCompleteness.document(0, 0, false)
        assertTrue(zero.startsWith("行段：0 / 0"))
    }

    @Test
    fun `压缩包完整性以条目为度量单位并注明不是文本行数`() {
        val truncated = AttachmentCompleteness.archive(25, 40, 12, 10, 3, 0)
        assertTrue(truncated.startsWith("条目：1–25 / 40（此处为条目数，不是文本行数） · truncated: true"))
        assertTrue(truncated.contains("文本 12 · 二进制 10 · 目录 3"))
        val complete = AttachmentCompleteness.archive(4, 4, 2, 1, 1, 0)
        assertTrue(complete.startsWith("条目：1–4 / 4（此处为条目数，不是文本行数） · truncated: false"))
        assertTrue(AttachmentCompleteness.archive(0, 0, 0, 0, 0, 0).startsWith("条目：0 / 0"))
    }

    @Test
    fun `归一化记录原文总行数用于截断标记`() {
        val bytes = (1..900).joinToString("\n") { "line $it" }.toByteArray(Charsets.UTF_8)
        val normalized = TextNormalizer.normalize(bytes, "long.txt")
        assertTrue(normalized.truncated)
        assertEquals(TextNormalizer.MAX_LINES, normalized.lineCount)
        assertEquals(900, normalized.totalLines)
        val short = TextNormalizer.normalize("a\nb\nc".toByteArray(Charsets.UTF_8), "short.txt")
        assertTrue(!short.truncated)
        assertEquals(3, short.lineCount)
        assertEquals(3, short.totalLines)
    }
}
