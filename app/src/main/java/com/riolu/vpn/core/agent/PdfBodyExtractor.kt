package com.riolu.vpn.core.agent

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

/**
 * PDF 正文提取薄封装。
 *
 * 仅持有离线解析库的调用与异常归类；文本清洗、截断与结构汇总由 [DocumentBodyExtractor]
 * 的纯 JDK 函数完成。解析库绑定 Android 图形环境，本对象不在本地 JVM 单测中实例化，
 * 其编译链接由 CI 校验，真实 PDF 读取由后续真机验证覆盖。
 */
object PdfBodyExtractor {

    private const val PAGE_SCAN_LIMIT = 300

    fun extract(file: File): DocumentExtractResult {
        val loaded = runCatching { PDDocument.load(file) }
        val document = loaded.getOrElse { error ->
            val encrypted = looksEncrypted(error)
            val code = if (encrypted) DocumentBodyExtractor.ERR_ENCRYPTED else DocumentBodyExtractor.ERR_CORRUPT
            return DocumentExtractResult(
                format = "pdf",
                text = null,
                structureCount = 0,
                status = AttachmentStatus.FAILED,
                error = "错误码：" + code + "\n" + if (encrypted) {
                    "检测到：PDF 已加密或受密码保护，无法在无密码情况下打开。\n" +
                        "建议：先解除密码保护或另存为未加密的 PDF 后重试。"
                } else {
                    "检测到：PDF 文件无法打开。\n原因：" + reason(error) + "\n" +
                        "建议：确认文件未损坏或被截断，重新导出后再试。"
                },
                truncated = false,
                totalLines = 0,
                errorCode = code,
                detail = "PDF 文本层",
                structureNote = "",
            )
        }
        document.use { doc ->
            val pages = runCatching { doc.numberOfPages }.getOrDefault(0)
            val text = runCatching { PDFTextStripper().getText(doc) }.getOrElse { error ->
                return DocumentExtractResult(
                    format = "pdf",
                    text = null,
                    structureCount = pages,
                    status = AttachmentStatus.FAILED,
                    error = "错误码：" + DocumentBodyExtractor.ERR_CORRUPT + "\n" +
                        "检测到：PDF 共 " + pages + " 页，但正文读取失败。\n原因：" + reason(error) + "\n" +
                        "建议：确认文件未损坏或含异常字体/编码，重新导出后再试。",
                    truncated = false,
                    totalLines = 0,
                    errorCode = DocumentBodyExtractor.ERR_CORRUPT,
                    detail = "PDF 文本层",
                    structureNote = "",
                )
            }
            val emptyPages = detectEmptyPages(doc, pages)
            val note = pageNote(pages, emptyPages)
            val cleaned = DocumentBodyExtractor.collapseText(text)
            if (cleaned.isBlank()) {
                return DocumentExtractResult(
                    format = "pdf",
                    text = null,
                    structureCount = pages,
                    status = AttachmentStatus.PARTIAL,
                    error = "错误码：" + DocumentBodyExtractor.ERR_NO_TEXT_PART + "\n" +
                        "检测到：共 " + pages + " 页" +
                        (if (emptyPages.isNotEmpty() && emptyPages.size == pages) "均未提取到文本层" else "未提取到文本层") +
                        "（可能为扫描件、图片型 PDF 或空白文档）。\n" +
                        "建议：改用图像/OCR 通道查看页面，或另存为带文本层的 PDF。",
                    truncated = false,
                    totalLines = 0,
                    errorCode = DocumentBodyExtractor.ERR_NO_TEXT_PART,
                    detail = "PDF 文本层",
                    structureNote = note,
                )
            }
            val totalLines = cleaned.split('\n').size
            val truncated = cleaned.length > DocumentBodyExtractor.FULL_TEXT_LIMIT
            val copy = if (truncated) cleaned.take(DocumentBodyExtractor.FULL_TEXT_LIMIT) else cleaned
            return DocumentExtractResult(
                format = "pdf",
                text = copy,
                structureCount = pages,
                status = if (truncated) AttachmentStatus.PARTIAL else AttachmentStatus.UNDERSTANDABLE,
                error = if (truncated) "正文超出提取上限（" + DocumentBodyExtractor.FULL_TEXT_LIMIT + " 字符），已截断。" else "",
                truncated = truncated,
                totalLines = totalLines,
                errorCode = "",
                detail = "PDF 文本层",
                structureNote = note,
            )
        }
    }

    /** 逐页检查文本层，识别空白页/扫描页；页数过多时跳过逐页扫描，避免耗时 */
    private fun detectEmptyPages(doc: PDDocument, pages: Int): List<Int> {
        if (pages <= 0 || pages > PAGE_SCAN_LIMIT) return emptyList()
        val empty = mutableListOf<Int>()
        val stripper = PDFTextStripper()
        for (page in 1..pages) {
            val pageText = runCatching {
                stripper.startPage = page
                stripper.endPage = page
                stripper.getText(doc)
            }.getOrNull() ?: return emptyList()
            if (pageText.isBlank()) empty += page
        }
        return empty
    }

    private fun pageNote(pages: Int, emptyPages: List<Int>): String {
        if (pages <= 0) return ""
        if (pages > PAGE_SCAN_LIMIT) return "检测到 " + pages + " 页（页数较多，未逐页扫描空文本页）"
        val withText = pages - emptyPages.size
        val base = "检测到 " + pages + " 页，其中 " + withText + " 页有文本层"
        return if (emptyPages.isEmpty()) {
            base
        } else {
            base + "；第 " + emptyPages.joinToString("、") + " 页无文本（可能为扫描页/图片页）"
        }
    }

    private fun looksEncrypted(error: Throwable): Boolean {
        val name = error.javaClass.simpleName
        val message = error.message.orEmpty()
        return name.contains("Password", ignoreCase = true) ||
            message.contains("password", ignoreCase = true) ||
            message.contains("encrypted", ignoreCase = true)
    }

    private fun reason(error: Throwable): String {
        val message = error.message ?: error.javaClass.simpleName
        return if (message.length > 80) message.substring(0, 80) else message
    }
}
