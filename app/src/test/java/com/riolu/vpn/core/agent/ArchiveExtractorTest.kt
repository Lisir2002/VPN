package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveExtractorTest {

    private fun tempDir(): File =
        File(System.getProperty("java.io.tmpdir"), "archive-test-" + System.nanoTime()).apply { mkdirs() }

    private fun zipFile(name: String, entries: List<Pair<String, ByteArray>>): File {
        val file = File(tempDir(), name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, bytes) in entries) {
                zip.putNextEntry(ZipEntry(path))
                if (!path.endsWith("/")) zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun pngBytes(width: Int, height: Int): ByteArray {
        val bytes = ByteArray(33)
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).copyInto(bytes, 0)
        bytes[11] = 13
        "IHDR".toByteArray(Charsets.US_ASCII).copyInto(bytes, 12)
        bytes[16] = (width ushr 24).toByte()
        bytes[17] = (width ushr 16).toByte()
        bytes[18] = (width ushr 8).toByte()
        bytes[19] = width.toByte()
        bytes[20] = (height ushr 24).toByte()
        bytes[21] = (height ushr 16).toByte()
        bytes[22] = (height ushr 8).toByte()
        bytes[23] = height.toByte()
        bytes[24] = 8
        bytes[25] = 6
        return bytes
    }

    @Test
    fun `清单区分目录文本二进制并统计行数与编码`() {
        val file = zipFile(
            "site.zip",
            listOf(
                "src/" to ByteArray(0),
                "src/app.py" to "print('hi')\n# 中文注释".toByteArray(Charsets.UTF_8),
                "README.md" to "第一行\n第二行".toByteArray(charset("GBK")),
                "static/logo.png" to pngBytes(2, 3),
            ),
        )
        val manifest = ArchiveExtractor.inspect(file)
        assertEquals("", manifest.errorCode)
        assertEquals(4, manifest.totalCount)
        assertEquals(1, manifest.dirCount)
        assertEquals(2, manifest.textCount)
        assertEquals(1, manifest.binaryCount)
        assertEquals(0, manifest.otherCount)
        val py = manifest.entries.first { it.path == "src/app.py" }
        assertEquals("text", py.kind)
        assertEquals(2, py.lines)
        assertTrue(py.note.contains("UTF-8"))
        val md = manifest.entries.first { it.path == "README.md" }
        assertEquals("text", md.kind)
        assertEquals(2, md.lines)
        assertTrue(md.note.contains("GBK"))
        val png = manifest.entries.first { it.path == "static/logo.png" }
        assertEquals("binary", png.kind)
        assertTrue(png.note.contains("PNG"))
    }

    @Test
    fun `清单分页 footer 以条目为度量单位并标注缺口`() {
        val file = zipFile(
            "many.zip",
            listOf(
                "a.txt" to "a1\na2".toByteArray(Charsets.UTF_8),
                "b.txt" to "b1".toByteArray(Charsets.UTF_8),
                "c.txt" to "c1\nc2\nc3".toByteArray(Charsets.UTF_8),
            ),
        )
        val manifest = ArchiveExtractor.inspect(file)
        val page = ArchiveExtractor.renderManifestPage(manifest, "many.zip", file.length(), offset = 1, limit = 2)
        assertTrue(page.contains("压缩包清单：many.zip（共 3 个条目：目录 0 · 文本 3 · 二进制 0"))
        assertTrue(page.contains("条目：1–2 / 3 · truncated: true（此处为条目数，不是文本行数）"))
        assertTrue(page.contains("续读：还有 1 个条目未列出，继续读取请传 offset=3&limit=2"))
        assertFalse(page.contains("- [文本] c.txt"))
        val second = ArchiveExtractor.renderManifestPage(manifest, "many.zip", file.length(), offset = 3, limit = 2)
        assertTrue(second.contains("- [文本] c.txt"))
        assertTrue(second.contains("条目：3–3 / 3 · truncated: false（此处为条目数，不是文本行数）"))
        val overflow = ArchiveExtractor.renderManifestPage(manifest, "many.zip", file.length(), offset = 9, limit = 2)
        assertTrue(overflow.contains("offset=9 超出清单条目数"))
    }

    @Test
    fun `单文件取件返回正文编码行数与二进制元信息`() {
        val file = zipFile(
            "site.zip",
            listOf(
                "src/main.py" to "def run():\n    return 42".toByteArray(Charsets.UTF_8),
                "notes.txt" to "第一行\n第二行".toByteArray(charset("GBK")),
                "static/logo.png" to pngBytes(2, 3),
            ),
        )
        val py = ArchiveExtractor.readEntry(file, "src/main.py")
        assertEquals("text", py.kind)
        assertEquals(2, py.totalLines)
        assertEquals("UTF-8", py.charset)
        assertEquals("def run():\n    return 42", py.text)
        assertEquals("", py.errorCode)
        val gbk = ArchiveExtractor.readEntry(file, "notes.txt")
        assertEquals("GBK", gbk.charset)
        assertEquals("第一行\n第二行", gbk.text)
        val png = ArchiveExtractor.readEntry(file, "static/logo.png")
        assertEquals("binary", png.kind)
        assertEquals("PNG 图像", png.magicLabel)
        assertTrue(png.dimensions.contains("2x3"))
        val info = ArchiveExtractor.renderBinaryInfo(png)
        assertTrue(info.contains("[二进制条目]"))
        assertTrue(info.contains("尺寸：2x3（PNG）"))
        assertTrue(info.contains("魔数：89 50 4E 47"))
        assertFalse(info.contains("IHDR"))
    }

    @Test
    fun `非法路径缺失条目与目录给出稳定错误码`() {
        val file = zipFile(
            "site.zip",
            listOf(
                "src/" to ByteArray(0),
                "a.txt" to "ok".toByteArray(Charsets.UTF_8),
            ),
        )
        val traversal = ArchiveExtractor.readEntry(file, "../secret.txt")
        assertEquals(DocumentBodyExtractor.ERR_INVALID_PATH, traversal.errorCode)
        assertTrue(traversal.error.contains("错误码：ERR_INVALID_PATH"))
        val missing = ArchiveExtractor.readEntry(file, "nope.txt")
        assertEquals(DocumentBodyExtractor.ERR_NOT_FOUND, missing.errorCode)
        assertTrue(missing.error.contains("查看压缩包清单"))
        val dir = ArchiveExtractor.readEntry(file, "src")
        assertEquals(DocumentBodyExtractor.ERR_INVALID_PATH, dir.errorCode)
        assertTrue(dir.error.contains("目录"))
        val absolute = ArchiveExtractor.readEntry(file, "/etc/passwd")
        assertEquals(DocumentBodyExtractor.ERR_INVALID_PATH, absolute.errorCode)
    }

    @Test
    fun `越界条目的压缩包被安全策略拒绝且不产出清单`() {
        val file = zipFile(
            "evil.zip",
            listOf(
                "../evil.txt" to "bad".toByteArray(Charsets.UTF_8),
                "ok.txt" to "fine".toByteArray(Charsets.UTF_8),
            ),
        )
        val manifest = ArchiveExtractor.inspect(file)
        assertEquals(DocumentBodyExtractor.ERR_CORRUPT, manifest.errorCode)
        assertTrue(manifest.error.contains("越界路径"))
        assertTrue(manifest.entries.isEmpty())
    }

    @Test
    fun `改名 Office 包在清单中识别并提示走文档解析`() {
        val document = "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:body><w:p><w:r><w:t>你好世界</w:t></w:r></w:p></w:body></w:document>"
        val file = zipFile(
            "renamed.zip",
            listOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(Charsets.UTF_8),
                "word/document.xml" to document.toByteArray(Charsets.UTF_8),
            ),
        )
        val manifest = ArchiveExtractor.inspect(file)
        assertEquals("docx", manifest.officeFormat)
        val rendered = ArchiveExtractor.renderManifestPage(manifest, "renamed.zip", file.length())
        assertTrue(rendered.contains("Office 包（office.docx）"))
        assertTrue(rendered.contains("document_extract"))
        val result = DocumentBodyExtractor.extract(file, "renamed.zip", "docx")
        assertEquals("docx", result.format)
        assertTrue(result.text!!.contains("你好世界"))
    }

    @Test
    fun `空压缩包渲染空清单而不是异常区间`() {
        val file = zipFile("empty.zip", emptyList())
        val manifest = ArchiveExtractor.inspect(file)
        assertEquals(0, manifest.totalCount)
        val rendered = ArchiveExtractor.renderManifestPage(manifest, "empty.zip", file.length())
        assertTrue(rendered.contains("（压缩包内没有条目）"))
        assertTrue(rendered.contains("条目：0 / 0 · truncated: false（此处为条目数，不是文本行数）"))
    }
}
