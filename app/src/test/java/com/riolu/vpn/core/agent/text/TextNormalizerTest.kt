package com.riolu.vpn.core.agent.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class TextNormalizerTest {

    @Test
    fun `合法 UTF-8 文本按 UTF-8 解码并保留内容`() {
        val bytes = "你好，世界".toByteArray(Charsets.UTF_8)
        val result = TextNormalizer.normalize(bytes, "note.txt")
        assertEquals("UTF-8", result.charset)
        assertTrue(result.text.contains("你好"))
        assertFalse(result.truncated)
    }

    @Test
    fun `带 UTF-8 BOM 的文本识别为 UTF-8`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val bytes = bom + "abc".toByteArray(Charsets.UTF_8)
        assertEquals("UTF-8", TextNormalizer.detectCharset(bytes))
    }

    @Test
    fun `非 UTF-8 中文回退 GBK 解码`() {
        val gbk = "你好".toByteArray(Charset.forName("GBK"))
        val result = TextNormalizer.normalize(gbk, "readme.txt")
        assertEquals("GBK", result.charset)
        assertTrue(result.text.contains("你好"))
    }

    @Test
    fun `含 NUL 字节识别为二进制且不产出乱码正文`() {
        val bytes = byteArrayOf(0x41, 0x00, 0x42, 0x43)
        val result = TextNormalizer.normalize(bytes, "data.bin")
        assertTrue(result.text.isEmpty())
        assertTrue(result.notes.any { it.contains("二进制") })
    }

    @Test
    fun `控制字符占比过高识别为二进制`() {
        val bytes = ByteArray(40) { if (it % 2 == 0) 0x01 else 0x02 }
        val result = TextNormalizer.detectBinary(bytes)
        assertFalse(result.readable)
    }

    @Test
    fun `空文件按不可读文本处理`() {
        val result = TextNormalizer.normalize(ByteArray(0), "empty.txt")
        assertTrue(result.text.isEmpty())
        assertNotNull(result.notes)
    }

    @Test
    fun `CSV 识别列数与异常行`() {
        val bytes = "name,age,city\nAlice,30,杭州\nBob,28".toByteArray(Charsets.UTF_8)
        val result = TextNormalizer.normalize(bytes, "people.csv")
        val table = result.table
        assertNotNull(table)
        assertEquals(3, table!!.columnCount)
        assertEquals(3, table.rowCount)
        assertEquals(1, table.oddRows)
        assertEquals("name", table.header.first())
    }

    @Test
    fun `TSV 按扩展名识别分隔符`() {
        val bytes = "a\tb\tc\n1\t2\t3".toByteArray(Charsets.UTF_8)
        val result = TextNormalizer.normalize(bytes, "rows.tsv")
        assertNotNull(result.table)
        assertEquals(3, result.table!!.columnCount)
    }

    @Test
    fun `按行段读取并裁剪越界范围`() {
        val text = (0 until 10).joinToString("\n") { "line-$it" }
        val segment = TextNormalizer.readSegment(text, 2, 5)
        assertEquals("line-2\nline-3\nline-4", segment)
    }

    @Test
    fun `行段范围被限制在实际行数内`() {
        val text = (0 until 4).joinToString("\n") { "line-$it" }
        val (from, to) = TextNormalizer.clampRange(-3, 99, 4)
        assertEquals(0, from)
        assertEquals(4, to)
        assertEquals("line-0\nline-1\nline-2\nline-3", TextNormalizer.readSegment(text, from, to))
    }

    @Test
    fun `超长内容截断并标注剩余行数`() {
        val bytes = (0 until 100).joinToString("\n") { "row-$it" }.toByteArray(Charsets.UTF_8)
        val result = TextNormalizer.normalize(bytes, "big.txt", maxLines = 20)
        assertTrue(result.truncated)
        assertEquals(20, result.lineCount)
        assertEquals(80, TextNormalizer.remainingLines(100, 20))
    }

    @Test
    fun `代码文件按扩展名标注语言`() {
        val bytes = "fun main() {}".toByteArray(Charsets.UTF_8)
        val result = TextNormalizer.normalize(bytes, "Main.kt")
        assertEquals("kotlin", result.language)
    }
}
