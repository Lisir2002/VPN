package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocumentBodyExtractorV2Test {

    private fun tempFile(name: String): File =
        File(System.getProperty("java.io.tmpdir"), "doc-v2-test-" + System.nanoTime() + "-" + name)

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

    private fun writeBytes(name: String, bytes: ByteArray): File {
        val file = tempFile(name)
        file.writeBytes(bytes)
        return file
    }

    @Test
    fun pptxOrderFollowsPresentationSldIdLstInsteadOfFileName() {
        val presentation = """
            <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:sldIdLst>
                <p:sldId id="256" r:id="rId2"/>
                <p:sldId id="257" r:id="rId1"/>
              </p:sldIdLst>
            </p:presentation>
        """.trimIndent()
        val rels = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="slide" Target="slides/slide1.xml"/>
              <Relationship Id="rId2" Type="slide" Target="slides/slide3.xml"/>
            </Relationships>
        """.trimIndent()
        val slide1 = "<p:sld xmlns:p=\"x\" xmlns:a=\"y\"><p:sp><p:txBody><a:p><a:r><a:t>文件编号第一页（实际排第二）</a:t></a:r></a:p></p:txBody></p:sp></p:sld>"
        val slide3 = "<p:sld xmlns:p=\"x\" xmlns:a=\"y\"><p:sp><p:txBody><a:p><a:r><a:t>文件编号第三页（实际排第一）</a:t></a:r></a:p></p:txBody></p:sp></p:sld>"
        val file = writeZip(
            mapOf(
                "ppt/presentation.xml" to presentation,
                "ppt/_rels/presentation.xml.rels" to rels,
                "ppt/slides/slide1.xml" to slide1,
                "ppt/slides/slide3.xml" to slide3,
            ),
        )
        val result = DocumentBodyExtractor.extract(file, "deck.pptx")
        assertEquals(AttachmentStatus.UNDERSTANDABLE, result.status)
        assertEquals(2, result.structureCount)
        val text = result.text!!
        assertTrue(text.indexOf("文件编号第三页") < text.indexOf("文件编号第一页"))
        assertTrue(result.structureNote.contains("检测到 2 页幻灯片"))
    }

    @Test
    fun xlsxKeepsWorkbookSheetOrderAndNames() {
        val workbook = """
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                <sheet name="封面" sheetId="1" r:id="rId1"/>
                <sheet name="明细" sheetId="2" r:id="rId2"/>
              </sheets>
            </workbook>
        """.trimIndent()
        val rels = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="worksheet" Target="worksheets/sheet2.xml"/>
              <Relationship Id="rId2" Type="worksheet" Target="worksheets/sheet1.xml"/>
            </Relationships>
        """.trimIndent()
        val sheet1 = "<worksheet xmlns=\"x\"><sheetData><row><c t=\"inlineStr\"><is><t>明细内容</t></is></c></row></sheetData></worksheet>"
        val sheet2 = "<worksheet xmlns=\"x\"><sheetData><row><c t=\"inlineStr\"><is><t>封面标题</t></is></c></row></sheetData></worksheet>"
        val file = writeZip(
            mapOf(
                "xl/workbook.xml" to workbook,
                "xl/_rels/workbook.xml.rels" to rels,
                "xl/worksheets/sheet1.xml" to sheet1,
                "xl/worksheets/sheet2.xml" to sheet2,
            ),
        )
        val result = DocumentBodyExtractor.extract(file, "book.xlsx")
        assertEquals(AttachmentStatus.UNDERSTANDABLE, result.status)
        assertEquals(2, result.structureCount)
        val text = result.text!!
        assertTrue(text.contains("【工作表：封面】"))
        assertTrue(text.contains("【工作表：明细】"))
        assertTrue(text.indexOf("封面标题") < text.indexOf("明细内容"))
        assertTrue(result.structureNote.contains("检测到 2 个工作表，其中 2 个有文本"))
    }

    @Test
    fun docxKeepsTabAndLineBreak() {
        val document = """
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:r><w:t>前</w:t><w:tab/><w:t>后</w:t><w:br/><w:t>下一行</w:t></w:r></w:p>
              </w:body>
            </w:document>
        """.trimIndent()
        val file = writeZip(mapOf("word/document.xml" to document))
        val result = DocumentBodyExtractor.extract(file, "tab.docx")
        assertEquals(AttachmentStatus.UNDERSTANDABLE, result.status)
        assertEquals("前\t后\n下一行", result.text)
        assertEquals(1, result.structureCount)
        assertEquals(2, result.totalLines)
    }

    @Test
    fun encryptedOle2DocxReportsEncrypted() {
        val bytes = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
        ) + "EncryptionInfo".toByteArray(Charsets.UTF_16LE) +
            "EncryptedPackage".toByteArray(Charsets.UTF_16LE)
        val file = writeBytes("secret.docx", bytes)
        val result = DocumentBodyExtractor.extract(file, "secret.docx")
        assertEquals(AttachmentStatus.FAILED, result.status)
        assertEquals(DocumentBodyExtractor.ERR_ENCRYPTED, result.errorCode)
        assertTrue(result.error.startsWith("错误码：ERR_ENCRYPTED"))
        assertTrue(result.error.contains("检测到："))
        assertTrue(result.error.contains("建议："))
        assertEquals(null, result.text)
    }

    @Test
    fun ole2RenamedToDocxReportsTypeMismatch() {
        val bytes = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
            0, 0, 0, 0, 0, 0, 0, 0,
        )
        val file = writeBytes("legacy-as-docx.docx", bytes)
        val result = DocumentBodyExtractor.extract(file, "legacy-as-docx.docx")
        assertEquals(AttachmentStatus.FAILED, result.status)
        assertEquals(DocumentBodyExtractor.ERR_TYPE_MISMATCH, result.errorCode)
        assertTrue(result.error.contains("检测到："))
        assertTrue(result.error.contains("建议："))
    }

    @Test
    fun pdfMagicNamedDocxReportsTypeMismatch() {
        val file = writeBytes("fake.docx", "%PDF-1.7\n1 0 obj\n".toByteArray(Charsets.UTF_8))
        val result = DocumentBodyExtractor.extract(file, "fake.docx")
        assertEquals(AttachmentStatus.FAILED, result.status)
        assertEquals(DocumentBodyExtractor.ERR_TYPE_MISMATCH, result.errorCode)
        assertTrue(result.error.contains("文件头是 PDF"))
    }

    @Test
    fun pptxStructureNoteListsEmptySlides() {
        val presentation = """
            <p:presentation xmlns:p="p" xmlns:r="r">
              <p:sldIdLst>
                <p:sldId id="1" r:id="rId1"/>
                <p:sldId id="2" r:id="rId2"/>
              </p:sldIdLst>
            </p:presentation>
        """.trimIndent()
        val rels = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="slide" Target="slides/slide1.xml"/>
              <Relationship Id="rId2" Type="slide" Target="slides/slide2.xml"/>
            </Relationships>
        """.trimIndent()
        val slide1 = "<p:sld xmlns:p=\"x\" xmlns:a=\"y\"><p:sp><a:p><a:t>有内容</a:t></a:p></p:sp></p:sld>"
        val slide2 = "<p:sld xmlns:p=\"x\" xmlns:a=\"y\"><p:sp/></p:sld>"
        val file = writeZip(
            mapOf(
                "ppt/presentation.xml" to presentation,
                "ppt/_rels/presentation.xml.rels" to rels,
                "ppt/slides/slide1.xml" to slide1,
                "ppt/slides/slide2.xml" to slide2,
            ),
        )
        val result = DocumentBodyExtractor.extract(file, "empty-page.pptx")
        assertEquals(AttachmentStatus.UNDERSTANDABLE, result.status)
        assertTrue(result.structureNote.contains("检测到 2 页幻灯片，其中 1 页有文本"))
        assertTrue(result.structureNote.contains("第 2 页无文本"))
    }

    @Test
    fun emptyTextPartReturnsNoTextCodeWithPartsList() {
        val document = "<w:document xmlns:w=\"x\"><w:body/></w:document>"
        val file = writeZip(mapOf("word/document.xml" to document))
        val result = DocumentBodyExtractor.extract(file, "empty.docx")
        assertEquals(AttachmentStatus.PARTIAL, result.status)
        assertEquals(null, result.text)
        assertEquals(DocumentBodyExtractor.ERR_NO_TEXT_PART, result.errorCode)
        assertTrue(result.error.startsWith("错误码：ERR_NO_TEXT_PART"))
        assertTrue(result.error.contains("word/document.xml"))
        assertTrue(result.error.contains("建议："))
    }

    @Test
    fun odtExtractsParagraphsWhitespaceAndLineBreak() {
        val contentXml = """
            <office:document-content xmlns:office="o" xmlns:text="t">
              <office:body><office:text>
                <text:h>标题</text:h>
                <text:p>第一<text:s text:c="2"/>段<text:tab/>尾<text:line-break/>换行</text:p>
              </office:text></office:body>
            </office:document-content>
        """.trimIndent()
        val file = writeZip(mapOf("content.xml" to contentXml))
        val result = DocumentBodyExtractor.extract(file, "note.odt")
        assertEquals("odt", result.format)
        assertEquals(AttachmentStatus.UNDERSTANDABLE, result.status)
        assertEquals(2, result.structureCount)
        assertTrue(result.text!!.contains("标题"))
        assertTrue(result.text!!.contains("第一 段\t尾"))
        assertTrue(result.text!!.contains("换行"))
    }

    @Test
    fun formatHintExtractsExtensionlessZipDocument() {
        val document = "<w:document xmlns:w=\"x\"><w:body><w:p><w:t>无扩展名正文</w:t></w:p></w:body></w:document>"
        val file = writeZip(mapOf("word/document.xml" to document))
        val result = DocumentBodyExtractor.extract(file, "blob.bin", "docx")
        assertEquals("docx", result.format)
        assertEquals(AttachmentStatus.UNDERSTANDABLE, result.status)
        assertEquals("无扩展名正文", result.text)
        assertFalse(result.truncated)
    }

    @Test
    fun documentResultKeepsOriginalTotalLines() {
        val document = """
            <w:document xmlns:w="x"><w:body>
              <w:p><w:t>一</w:t></w:p>
              <w:p><w:t>二</w:t></w:p>
              <w:p><w:t>三</w:t></w:p>
            </w:body></w:document>
        """.trimIndent()
        val file = writeZip(mapOf("word/document.xml" to document))
        val result = DocumentBodyExtractor.extract(file, "three.docx")
        assertEquals(3, result.totalLines)
        assertEquals("一\n二\n三", result.text)
    }

    @Test
    fun xlsxDistinguishesFormulaCachedAndUncachedCells() {
        val sheet = """
            <worksheet xmlns="x"><sheetData>
              <row r="1">
                <c r="A1"><v>1</v></c>
                <c r="B1"><f>A1+1</f><v>2</v></c>
                <c r="C1"><f>TODAY()</f></c>
                <c r="D1"><f t="shared" si="0"/></c>
              </row>
            </sheetData></worksheet>
        """.trimIndent()
        val file = writeZip(mapOf("xl/worksheets/sheet1.xml" to sheet))
        val result = DocumentBodyExtractor.extract(file, "formula.xlsx")
        assertEquals(AttachmentStatus.UNDERSTANDABLE, result.status)
        assertTrue(result.text!!.contains("1\t2\t=TODAY()\t=[公式无缓存]"))
        assertEquals(3, result.formulaCells)
        assertEquals(1, result.formulaCached)
        assertEquals(2, result.formulaUncached)
        assertTrue(
            result.structureNote.contains(
                "值类型：含 3 个公式（1 个已取缓存计算值，2 个无缓存结果已标记为 =公式 或 =[公式无缓存]）",
            ),
        )
    }

    @Test
    fun xlsxLiteralCellsReportAllLiteral() {
        val sheet = "<worksheet xmlns=\"x\"><sheetData><row><c><v>7</v></c></row></sheetData></worksheet>"
        val file = writeZip(mapOf("xl/worksheets/sheet1.xml" to sheet))
        val result = DocumentBodyExtractor.extract(file, "literal.xlsx")
        assertEquals(0, result.formulaCells)
        assertTrue(result.structureNote.contains("值类型：全部字面量"))
    }

    @Test
    fun xlsxSanitizesNewlineAndTabInsideCells() {
        val shared = "<sst xmlns=\"x\"><si><t>第一行\n第二行</t></si><si><t>带\t制表</t></si></sst>"
        val sheet = """
            <worksheet xmlns="x"><sheetData>
              <row r="1">
                <c r="A1" t="s"><v>0</v></c>
                <c r="B1" t="s"><v>1</v></c>
              </row>
            </sheetData></worksheet>
        """.trimIndent()
        val file = writeZip(mapOf("xl/sharedStrings.xml" to shared, "xl/worksheets/sheet1.xml" to sheet))
        val result = DocumentBodyExtractor.extract(file, "cells.xlsx")
        assertTrue(result.text!!.contains("第一行⏎第二行\t带 制表"))
        assertEquals(2, result.totalLines)
    }

    @Test
    fun xlsxMultiSheetReportsStartLines() {
        val workbook = """
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                <sheet name="封面" sheetId="1" r:id="rId1"/>
                <sheet name="明细" sheetId="2" r:id="rId2"/>
              </sheets>
            </workbook>
        """.trimIndent()
        val rels = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId2" Type="worksheet" Target="worksheets/sheet2.xml"/>
            </Relationships>
        """.trimIndent()
        val sheet1 = "<worksheet xmlns=\"x\"><sheetData><row><c t=\"inlineStr\"><is><t>甲</t></is></c></row></sheetData></worksheet>"
        val sheet2 = "<worksheet xmlns=\"x\"><sheetData><row><c t=\"inlineStr\"><is><t>乙</t></is></c></row></sheetData></worksheet>"
        val file = writeZip(
            mapOf(
                "xl/workbook.xml" to workbook,
                "xl/_rels/workbook.xml.rels" to rels,
                "xl/worksheets/sheet1.xml" to sheet1,
                "xl/worksheets/sheet2.xml" to sheet2,
            ),
        )
        val result = DocumentBodyExtractor.extract(file, "multi.xlsx")
        assertEquals("【工作表：封面】\n甲\n【工作表：明细】\n乙", result.text)
        assertTrue(result.structureNote.contains("工作表起始行：封面=第1行、明细=第3行"))
    }

    @Test
    fun xlsxProfileSummarizesHeaderTypesDistinctNullsDateAndSamples() {
        val sheet = """
            <worksheet xmlns="x"><sheetData>
              <row r="1">
                <c r="A1" t="inlineStr"><is><t>日期</t></is></c>
                <c r="B1" t="inlineStr"><is><t>操作类型</t></is></c>
                <c r="C1" t="inlineStr"><is><t>借阅人</t></is></c>
                <c r="D1" t="inlineStr"><is><t>应还日期</t></is></c>
              </row>
              <row r="2">
                <c r="A2" t="inlineStr"><is><t>2026-04-10</t></is></c>
                <c r="B2" t="inlineStr"><is><t>借</t></is></c>
                <c r="C2" t="inlineStr"><is><t>张三</t></is></c>
                <c r="D2"><v>45292</v></c>
              </row>
              <row r="3">
                <c r="A3" t="inlineStr"><is><t>2026-04-11</t></is></c>
                <c r="B3" t="inlineStr"><is><t>借</t></is></c>
                <c r="C3" t="inlineStr"><is><t>张三</t></is></c>
                <c r="D3"><v>45293</v></c>
              </row>
              <row r="4">
                <c r="A4" t="inlineStr"><is><t>2026-04-12</t></is></c>
                <c r="B4" t="inlineStr"><is><t>还</t></is></c>
                <c r="C4" t="inlineStr"><is><t>李四</t></is></c>
                <c r="D4"><v>45292</v></c>
              </row>
              <row r="5">
                <c r="A5" t="inlineStr"><is><t>2026-11-02</t></is></c>
                <c r="B5" t="inlineStr"><is><t>借</t></is></c>
                <c r="C5"/>
                <c r="D5"><v>45293</v></c>
              </row>
            </sheetData></worksheet>
        """.trimIndent()
        val file = writeZip(mapOf("xl/worksheets/sheet1.xml" to sheet))
        val result = DocumentBodyExtractor.extract(file, "profile.xlsx")
        assertEquals(AttachmentStatus.UNDERSTANDABLE, result.status)
        val profile = result.profileNote
        assertTrue(profile.contains("【工作表：sheet1】数据 4 行 · 列 4"))
        assertTrue(profile.contains("表头：[日期、操作类型、借阅人、应还日期]"))
        assertTrue(profile.contains("- 日期：类型=日期，空值=0，去重=4，日期范围=2026-04-10 ~ 2026-11-02"))
        assertTrue(profile.contains("- 操作类型：类型=文本，空值=0，去重=2"))
        assertTrue(profile.contains("- 借阅人：类型=文本，空值=1，去重=2"))
        assertTrue(profile.contains("- 应还日期：类型=数字，空值=0，去重=2，日期范围=2024-01-01 ~ 2024-01-02"))
        assertTrue(profile.contains("首3行样本："))
        assertTrue(profile.contains("末1行样本："))
    }
}
