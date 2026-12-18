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

    fun extract(file: File): DocumentExtractResult {
        val loaded = runCatching { PDDocument.load(file) }
        val document = loaded.getOrElse {
            return DocumentExtractResult(
                format = "pdf",
                text = null,
                structureCount = 0,
                status = AttachmentStatus.FAILED,
                error = "PDF 打开失败：" + reason(it) + "（加密或受保护的 PDF 需要密码，当前不提供密码提取）。",
                truncated = false,
            )
        }
        document.use { doc ->
            val pages = runCatching { doc.numberOfPages }.getOrDefault(0)
            val text = runCatching { PDFTextStripper().getText(doc) }.getOrElse {
                return DocumentExtractResult(
                    format = "pdf",
                    text = null,
                    structureCount = pages,
                    status = AttachmentStatus.FAILED,
                    error = "PDF 正文读取失败：" + reason(it),
                    truncated = false,
                )
            }
            val cleaned = DocumentBodyExtractor.collapseText(text)
            if (cleaned.isBlank()) {
                return DocumentExtractResult(
                    format = "pdf",
                    text = null,
                    structureCount = pages,
                    status = AttachmentStatus.PARTIAL,
                    error = "未在 PDF 中读到文本层（可能为扫描件或图片型 PDF）。",
                    truncated = false,
                )
            }
            val (copy, truncated) = DocumentBodyExtractor.truncate(cleaned, DocumentBodyExtractor.TEXT_COPY_LIMIT)
            return DocumentExtractResult(
                format = "pdf",
                text = copy,
                structureCount = pages,
                status = if (truncated) AttachmentStatus.PARTIAL else AttachmentStatus.UNDERSTANDABLE,
                error = if (truncated) "正文超出副本上限，已截断。" else "",
                truncated = truncated,
            )
        }
    }

    private fun reason(error: Throwable): String {
        val message = error.message ?: error.javaClass.simpleName
        return if (message.length > 80) message.substring(0, 80) else message
    }
}
