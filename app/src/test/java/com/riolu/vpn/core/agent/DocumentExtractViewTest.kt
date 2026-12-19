package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentExtractViewTest {

    private fun numberedLines(count: Int): String =
        (1..count).joinToString("\n") { "第" + it + "行内容" }

    @Test
    fun firstPageReportsOneBasedRangeAndContinuation() {
        val text = numberedLines(337)
        val page = DocumentExtractView.page(text, totalLines = 337, offset = 1, limit = 200)
        assertEquals(1, page.startLine)
        assertEquals(200, page.endLine)
        assertEquals(337, page.totalLines)
        assertEquals(201, page.nextOffset)
        assertFalse(page.stoppedByChars)
        val rendered = DocumentExtractView.render(
            page = page,
            sourceLabel = "/root/蓝图副本.docx",
            format = "docx",
            sizeBytes = 35_993,
            detail = "解压 word/document.xml",
            copyGuestPath = "/root/.riolu/chats/c1/蓝图副本.txt",
            truncated = false,
            limit = 200,
            structureNote = "段落 337 个，提取正文 337 行",
        )
        assertTrue(rendered.startsWith("[正文]\n第1行内容"))
        assertTrue(rendered.contains("行段：1–200 / 337 · truncated: false（行号从 1 起）"))
        assertTrue(rendered.contains("源：/root/蓝图副本.docx（docx, 35.1 KB, 解压 word/document.xml）"))
        assertTrue(rendered.contains("结构：段落 337 个，提取正文 337 行"))
        assertTrue(rendered.contains("正文副本：/root/.riolu/chats/c1/蓝图副本.txt"))
        assertTrue(rendered.contains("续读：还有 137 行未返回，继续读取请传 offset=201&limit=200"))
        assertTrue(rendered.contains("read_file(path=/root/.riolu/chats/c1/蓝图副本.txt, offset=201, limit=200)"))
    }

    @Test
    fun middlePageKeepsRequestedOffset() {
        val text = numberedLines(337)
        val page = DocumentExtractView.page(text, totalLines = 337, offset = 300, limit = 200)
        assertEquals(300, page.startLine)
        assertEquals(337, page.endLine)
        assertNull(page.nextOffset)
        val rendered = DocumentExtractView.render(
            page = page,
            sourceLabel = "/root/a.docx",
            format = "docx",
            sizeBytes = 100,
            detail = "解压 word/document.xml",
            copyGuestPath = null,
            truncated = false,
            limit = 200,
        )
        assertTrue(rendered.contains("行段：300–337 / 337 · truncated: false（行号从 1 起）"))
        assertFalse(rendered.contains("续读：还有"))
    }

    @Test
    fun charLimitStopsPageAndReportsNextOffset() {
        val text = (1..10).joinToString("\n") { "01234567890123456789" }
        val page = DocumentExtractView.page(text, totalLines = 10, offset = 1, limit = 10, charLimit = 50)
        assertTrue(page.stoppedByChars)
        assertEquals(2, page.endLine)
        assertEquals(3, page.nextOffset)
        assertTrue(page.body.length <= 50)
        val rendered = DocumentExtractView.render(
            page = page,
            sourceLabel = "/root/a.txt",
            format = "text",
            sizeBytes = 10,
            detail = "",
            copyGuestPath = null,
            truncated = false,
            limit = 10,
            charLimit = 50,
        )
        assertTrue(rendered.contains("说明：本次在单次字符上限（约 50 字符）处停止，已返回第 1–2 行。"))
    }

    @Test
    fun singleLineLongerThanCharLimitIsPartiallyShown() {
        val page = DocumentExtractView.page("x".repeat(100), totalLines = 1, offset = 1, limit = 10, charLimit = 10)
        assertTrue(page.partialLine)
        assertEquals(1, page.endLine)
        assertEquals(10, page.body.length)
        val rendered = DocumentExtractView.render(
            page = page,
            sourceLabel = "/root/a.txt",
            format = "text",
            sizeBytes = 100,
            detail = "",
            copyGuestPath = "/root/.riolu/chats/c1/a.txt",
            truncated = false,
            limit = 10,
            charLimit = 10,
        )
        assertTrue(rendered.contains("第 1 行超过单次字符上限（10 字符），已截断显示"))
    }

    @Test
    fun truncatedCopyReportsOriginalTotalAndNoFurtherPaging() {
        val page = DocumentExtractView.page(numberedLines(5), totalLines = 120, offset = 1, limit = 200)
        assertEquals(5, page.endLine)
        assertEquals(120, page.totalLines)
        assertNull(page.nextOffset)
        val rendered = DocumentExtractView.render(
            page = page,
            sourceLabel = "/root/big.docx",
            format = "docx",
            sizeBytes = 1024,
            detail = "解压 word/document.xml",
            copyGuestPath = "/root/.riolu/chats/c1/big.txt",
            truncated = true,
            limit = 200,
        )
        assertTrue(rendered.contains("行段：1–5 / 120 · truncated: true（行号从 1 起；副本仅保留前 5 / 原文共 120 行）"))
        assertTrue(rendered.contains("续读：副本已在提取上限处截断"))
    }

    @Test
    fun offsetBeyondCopyReturnsEmptyPage() {
        val page = DocumentExtractView.page(numberedLines(3), totalLines = 3, offset = 4, limit = 10)
        assertEquals(0, page.endLine)
        assertEquals(3, page.copyLines)
        assertEquals("", page.body)
        assertNull(page.nextOffset)
    }

    @Test
    fun emptyTextRendersExplicitEmptyNote() {
        val page = DocumentExtractView.page("", totalLines = 0, offset = 1, limit = 10)
        val rendered = DocumentExtractView.render(
            page = page,
            sourceLabel = "/root/empty.pptx",
            format = "pptx",
            sizeBytes = 100,
            detail = "解压 ppt/presentation.xml 与 ppt/slides/slideN.xml",
            copyGuestPath = null,
            truncated = false,
            limit = 10,
            emptyNote = "错误码：ERR_NO_TEXT_PART",
            structureNote = "检测到 1 页幻灯片，其中 0 页有文本",
        )
        assertTrue(rendered.contains("行段：0 / 0 · truncated: false（行号从 1 起）"))
        assertTrue(rendered.contains("错误码：ERR_NO_TEXT_PART"))
        assertTrue(rendered.contains("结构：检测到 1 页幻灯片"))
    }

    @Test
    fun renderIncludesAnalysisProfileWhenPresent() {
        val page = DocumentExtractView.page("a\nb", totalLines = 2, offset = 1, limit = 10)
        val rendered = DocumentExtractView.render(
            page = page,
            sourceLabel = "/root/book.xlsx",
            format = "xlsx",
            sizeBytes = 100,
            detail = "解压 xl/workbook.xml 与 xl/worksheets/sheetN.xml",
            copyGuestPath = null,
            truncated = false,
            limit = 10,
            structureNote = "检测到 1 个工作表，其中 1 个有文本；值类型：全部字面量",
            profileNote = "【工作表：明细】数据 1 行 · 列 2\n表头：[日期、操作类型]",
        )
        assertTrue(rendered.contains("结构：检测到 1 个工作表"))
        assertTrue(rendered.contains("分析摘要：\n【工作表：明细】数据 1 行 · 列 2"))
    }
}
