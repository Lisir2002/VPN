package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentBodyExtractorTest {

    private fun tempFile(name: String): File =
        File(System.getProperty("java.io.tmpdir"), "doc-test-${System.nanoTime()}-$name")

    private fun writeZip(entries: Map<String, String>): File {
        val file = tempFile("bundle.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, body) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun `docx 提取段落文本与段落计数`() {
        val document = """
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>第一段：项目背景</w:t></w:r></w:p>
                <w:p><w:r><w:t>第二段：结论</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val file = writeZip(mapOf("word/document.xml" to document))
        val result = DocumentBodyExtractor.extract(file, "report.docx")

        assertEquals("docx", result.format)
        assertEquals(AttachmentStatus.UNDERSTANDABLE, result.status)
        assertEquals(2, result.structureCount)
        assertNotNull(result.text)
        assertTrue(result.text!!.contains("第一段：项目背景"))
        assertTrue(result.text!!.contains("第二段：结论"))
    }

    @Test
    fun `xlsx 读取共享字符串与单元格文本并统计工作表`() {
        val shared = """
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <si><t>苹果</t></si>
              <si><t>香蕉</t></si>
            </sst>
        """.trimIndent()
        val sheet = """
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <row>
                <c t="s"><v>0</v></c>
                <c t="s"><v>1</v></c>
              </row>
              <row><c><v>42</v></c></row>
            </worksheet>
        """.trimIndent()
        val file = writeZip(
            mapOf("xl/sharedStrings.xml" to shared, "xl/worksheets/sheet1.xml" to sheet),
        )
        val result = DocumentBodyExtractor.extract(file, "data.xlsx")

        assertEquals("xlsx", result.format)
        assertEquals(1, result.structureCount)
        assertNotNull(result.text)
        assertTrue(result.text!!.contains("苹果\t香蕉"))
        assertTrue(result.text!!.contains("42"))
    }

    @Test
    fun `pptx 逐幻灯片提取文本并统计幻灯片数`() {
        val slide1 = "<p:sld xmlns:p=\"x\" xmlns:a=\"y\"><p:sp><a:t>封面标题</a:t></p:sp></p:sld>"
        val slide2 = "<p:sld xmlns:p=\"x\" xmlns:a=\"y\"><p:sp><a:t>第二页要点</a:t></p:sp></p:sld>"
        val file = writeZip(
            mapOf("ppt/slides/slide1.xml" to slide1, "ppt/slides/slide2.xml" to slide2),
        )
        val result = DocumentBodyExtractor.extract(file, "deck.pptx")

        assertEquals("pptx", result.format)
        assertEquals(2, result.structureCount)
        assertTrue(result.text!!.contains("封面标题"))
        assertTrue(result.text!!.contains("第二页要点"))
    }

    @Test
    fun `损坏压缩包落失败并给出原因`() {
        val file = tempFile("broken.zip")
        file.writeBytes("not a zip file at all".toByteArray(Charsets.UTF_8))
        val result = DocumentBodyExtractor.extract(file, "broken.docx")
        assertEquals(AttachmentStatus.FAILED, result.status)
        assertNull(result.text)
        assertTrue(result.error.isNotBlank())
    }

    @Test
    fun `越界路径条目被拒绝解析`() {
        val file = writeZip(mapOf("../escape.txt" to "evil"))
        val result = DocumentBodyExtractor.extract(file, "evil.docx")
        assertEquals(AttachmentStatus.FAILED, result.status)
        assertTrue(result.error.contains("越界"))
    }

    @Test
    fun `条目数超过安全上限被拒绝解析`() {
        val entries = (0..DocumentBodyExtractor.MAX_ENTRIES).associate { i ->
            "xl/worksheets/sheet$i.xml" to "<worksheet/>"
        }
        val file = writeZip(entries)
        val result = DocumentBodyExtractor.extract(file, "many.xlsx")
        assertEquals(AttachmentStatus.FAILED, result.status)
        assertTrue(result.error.contains("条目数"))
    }

    @Test
    fun `DTD 外部实体被禁用不参与解析`() {
        val document = """
            <!DOCTYPE document [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <w:document xmlns:w="x"><w:body><w:p><w:t>&xxe;</w:t></w:p></w:body></w:document>
        """.trimIndent()
        val file = writeZip(mapOf("word/document.xml" to document))
        val result = DocumentBodyExtractor.extract(file, "xxe.docx")
        assertEquals(AttachmentStatus.FAILED, result.status)
        assertFalse(result.text?.contains("root:") == true)
    }

    @Test
    fun `旧版二进制 Office 标记为不支持而不伪装提取`() {
        val file = tempFile("legacy.doc")
        file.writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte()))
        val result = DocumentBodyExtractor.extract(file, "legacy.doc")
        assertEquals("legacy", result.format)
        assertEquals(AttachmentStatus.FAILED, result.status)
        assertNull(result.text)
        assertTrue(result.error.contains("不支持"))
    }

    @Test
    fun `文本清洗去掉空字符并压缩行内空白`() {
        val cleaned = DocumentBodyExtractor.collapseText("  第一行\u0000   多个   空格  \n\n  第二行  ")
        assertEquals("第一行 多个 空格\n第二行", cleaned)
    }

    @Test
    fun `超长文本截断并标记截断状态`() {
        val long = "a".repeat(DocumentBodyExtractor.TEXT_COPY_LIMIT + 50)
        val (copy, truncated) = DocumentBodyExtractor.truncate(long, DocumentBodyExtractor.TEXT_COPY_LIMIT)
        assertTrue(truncated)
        assertEquals(DocumentBodyExtractor.TEXT_COPY_LIMIT, copy.length)
    }

    @Test
    fun `未超出上限不截断`() {
        val (copy, truncated) = DocumentBodyExtractor.truncate("短文本", 20_000)
        assertFalse(truncated)
        assertEquals("短文本", copy)
    }
}
