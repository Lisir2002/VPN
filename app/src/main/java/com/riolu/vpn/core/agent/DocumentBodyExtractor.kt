package com.riolu.vpn.core.agent

import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 文档正文提取的结构化结果。
 *
 * [text] 为可读副本；[structureCount] 为段落 / 工作表 / 幻灯片 / 页数等可廉价取得的结构计数；
 * [status] 区分可理解、部分可理解与失败；[error] 记录受限或失败原因，不把未解析内容伪装成已提取。
 */
data class DocumentExtractResult(
    val format: String,
    val text: String?,
    val structureCount: Int,
    val status: String,
    val error: String,
    val truncated: Boolean,
)

/**
 * 纯 JDK 实现的文档正文提取，不依赖 Android 框架，可在本地 JVM 单测中直接调用。
 *
 * OOXML（docx/xlsx/pptx）直接解压读取内部 XML；PDF 经独立薄封装调用离线解析库。
 * XML 解析关闭外部实体与 DTD，解压条目数、单条与总体积、输出文本长度均设上限，
 * 防 XML 外部实体注入与压缩包炸弹；解析失败落失败或部分可理解并给出原因。
 */
object DocumentBodyExtractor {

    const val TEXT_COPY_LIMIT = 20_000
    const val MAX_ENTRIES = 512
    private const val MAX_ENTRY_UNCOMPRESSED = 2L * 1024 * 1024
    private const val MAX_TOTAL_UNCOMPRESSED = 8L * 1024 * 1024

    private val LEGACY_OFFICE = setOf("doc", "xls", "ppt", "rtf", "odt", "ods", "odp")

    /** 按扩展名判定文档子类型；无法归入已知格式时返回 unknown */
    fun documentFormat(originalName: String): String = when (extensionOf(originalName)) {
        "pdf" -> "pdf"
        "docx" -> "docx"
        "xlsx" -> "xlsx"
        "pptx" -> "pptx"
        in LEGACY_OFFICE -> "legacy"
        else -> "unknown"
    }

    /** 提取入口；PDF 转交独立薄封装，OOXML 走本地解压解析，旧版二进制格式只给明确不支持提示 */
    fun extract(file: File, originalName: String): DocumentExtractResult {
        return when (val format = documentFormat(originalName)) {
            "pdf" -> PdfBodyExtractor.extract(file)
            "docx", "xlsx", "pptx" -> extractOoxml(file, format)
            "legacy" -> DocumentExtractResult(
                format = format,
                text = null,
                structureCount = 0,
                status = AttachmentStatus.FAILED,
                error = "旧版二进制 Office 与 RTF/OpenDocument 格式当前不支持正文提取，请另存为 PDF 或 OOXML（docx/xlsx/pptx）。",
                truncated = false,
            )
            else -> DocumentExtractResult(
                format = format,
                text = null,
                structureCount = 0,
                status = AttachmentStatus.PARTIAL,
                error = "该文档格式尚未接入正文提取，仅保留原件与元信息。",
                truncated = false,
            )
        }
    }

    private fun extractOoxml(file: File, format: String): DocumentExtractResult {
        val zip = runCatching { ZipFile(file) }.getOrElse {
            return DocumentExtractResult(
                format, null, 0, AttachmentStatus.FAILED,
                "文件不是有效的 OOXML 压缩包：" + (it.message ?: "无法打开"), false,
            )
        }
        zip.use { archive ->
            val entries = archive.entries().toList()
            if (entries.size > MAX_ENTRIES) {
                return DocumentExtractResult(
                    format, null, 0, AttachmentStatus.FAILED,
                    "压缩包条目数超过安全上限 $MAX_ENTRIES，已拒绝解析。", false,
                )
            }
            var totalUncompressed = 0L
            for (entry in entries) {
                if (isTraversalName(entry.name)) {
                    return DocumentExtractResult(
                        format, null, 0, AttachmentStatus.FAILED,
                        "压缩包包含越界路径条目，已拒绝解析。", false,
                    )
                }
                if (entry.size > MAX_ENTRY_UNCOMPRESSED) {
                    return DocumentExtractResult(
                        format, null, 0, AttachmentStatus.FAILED,
                        "压缩包单条目解压体积超过安全上限，已拒绝解析。", false,
                    )
                }
                totalUncompressed += entry.size.coerceAtLeast(0L)
                if (totalUncompressed > MAX_TOTAL_UNCOMPRESSED) {
                    return DocumentExtractResult(
                        format, null, 0, AttachmentStatus.FAILED,
                        "压缩包总体积超过安全上限，已拒绝解析。", false,
                    )
                }
            }

            val parsed = runCatching {
                when (format) {
                    "docx" -> parseDocx(archive)
                    "xlsx" -> parseXlsx(archive)
                    else -> parsePptx(archive)
                }
            }.getOrElse {
                return DocumentExtractResult(
                    format, null, 0, AttachmentStatus.FAILED,
                    "正文解析失败：" + (it.message ?: "XML 结构异常或文档已损坏/加密"), false,
                )
            }

            val (text, count) = parsed
            if (text.isNullOrBlank()) {
                return DocumentExtractResult(
                    format, null, count, AttachmentStatus.PARTIAL,
                    "未在文档中读到可提取的正文文本（可能为扫描件、图片型文档或已加密）。", false,
                )
            }
            val (copy, truncated) = truncate(collapseText(text), TEXT_COPY_LIMIT)
            return DocumentExtractResult(
                format = format,
                text = copy,
                structureCount = count,
                status = if (truncated) AttachmentStatus.PARTIAL else AttachmentStatus.UNDERSTANDABLE,
                error = if (truncated) "正文超出副本上限，已截断。" else "",
                truncated = truncated,
            )
        }
    }

    private fun parseDocx(archive: ZipFile): Pair<String, Int> {
        val entry = archive.getEntry("word/document.xml")
            ?: error("缺少 word/document.xml")
        val doc = parseXml(archive.getInputStream(entry))
        val paragraphs = doc.getElementsByTagNameNS("*", "p")
        val lines = mutableListOf<String>()
        for (i in 0 until paragraphs.length) {
            val node = paragraphs.item(i)
            val text = descendantText(node, "t")
            if (text.isNotBlank()) lines += text
        }
        return lines.joinToString("\n") to lines.size
    }

    private fun parseXlsx(archive: ZipFile): Pair<String, Int> {
        val shared = readSharedStrings(archive)
        val sheetEntries = archive.entries().toList()
            .filter { it.name.matches(Regex("xl/worksheets/sheet\\d+\\.xml")) }
            .sortedBy { sheetNumber(it.name) }
        val lines = mutableListOf<String>()
        for (sheet in sheetEntries) {
            val doc = parseXml(archive.getInputStream(sheet))
            val rows = doc.getElementsByTagNameNS("*", "row")
            for (r in 0 until rows.length) {
                val cells = mutableListOf<String>()
                val row = rows.item(r)
                val cellNodes = row.childNodes
                var c = 0
                while (c < cellNodes.length) {
                    val cell = cellNodes.item(c)
                    if (cell.localName == "c") cells += xlsxCellText(cell, shared)
                    c++
                }
                val rowText = cells.joinToString("\t")
                if (rowText.isNotBlank()) lines += rowText
            }
        }
        return lines.joinToString("\n") to sheetEntries.size
    }

    private fun readSharedStrings(archive: ZipFile): Map<Int, String> {
        val entry = archive.getEntry("xl/sharedStrings.xml") ?: return emptyMap()
        val doc = parseXml(archive.getInputStream(entry))
        val items = doc.getElementsByTagNameNS("*", "si")
        val map = mutableMapOf<Int, String>()
        for (i in 0 until items.length) {
            map[i] = descendantText(items.item(i), "t")
        }
        return map
    }

    private fun xlsxCellText(cell: org.w3c.dom.Node, shared: Map<Int, String>): String {
        val type = cell.attributes?.getNamedItem("t")?.nodeValue ?: ""
        val value = directChildText(cell, "v")
        if (type == "s" && value.isNotBlank()) {
            return shared[value.trim().toIntOrNull()] ?: ""
        }
        if (type == "inlineStr") return directChildText(cell, "is")
        return value
    }

    private fun parsePptx(archive: ZipFile): Pair<String, Int> {
        val slides = archive.entries().toList()
            .filter { it.name.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
            .sortedBy { slideNumber(it.name) }
        val lines = mutableListOf<String>()
        for (slide in slides) {
            val doc = parseXml(archive.getInputStream(slide))
            val text = descendantText(doc.documentElement, "t")
            if (text.isNotBlank()) lines += text
        }
        return lines.joinToString("\n") to slides.size
    }

    /** 读取节点下指定本地名元素的文本，OOXML 命名空间不固定，按本地名匹配更稳妥 */
    private fun descendantText(node: org.w3c.dom.Node, localName: String): String {
        val collected = mutableListOf<String>()
        walk(node, localName, collected)
        return collected.joinToString("")
    }

    private fun walk(node: org.w3c.dom.Node, localName: String, out: MutableList<String>) {
        var child = node.firstChild
        while (child != null) {
            if (child.nodeType == org.w3c.dom.Node.ELEMENT_NODE && child.localName == localName) {
                out += child.textContent.orEmpty()
            }
            walk(child, localName, out)
            child = child.nextSibling
        }
    }

    /** 只读直接子元素中指定本地名节点的文本（用于 v、is 等单层结构） */
    private fun directChildText(node: org.w3c.dom.Node, localName: String): String {
        var child = node.firstChild
        while (child != null) {
            if (child.nodeType == org.w3c.dom.Node.ELEMENT_NODE && child.localName == localName) {
                return child.textContent.orEmpty()
            }
            child = child.nextSibling
        }
        return ""
    }

    private fun parseXml(input: java.io.InputStream): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val builder = factory.newDocumentBuilder()
        return input.use { builder.parse(it) }
    }

    /** 清洗副本文本：去掉空字符，逐行修剪并压缩行内空格；制表符作为单元格分隔予以保留 */
    fun collapseText(raw: String): String {
        return raw.replace("\u0000", "")
            .lineSequence()
            .map { it.trim().replace(Regex("[ ]+"), " ") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    /** 按上限截断文本，返回副本与是否被截断 */
    fun truncate(text: String, limit: Int): Pair<String, Boolean> {
        if (text.length <= limit) return text to false
        return text.take(limit) to true
    }

    private fun isTraversalName(name: String): Boolean {
        val normalized = name.replace('\\', '/')
        if (normalized.startsWith("/")) return true
        return normalized.split("/").any { it == ".." }
    }

    private fun sheetNumber(name: String): Int = Regex("sheet(\\d+)\\.xml").find(name)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: Int.MAX_VALUE

    private fun slideNumber(name: String): Int = sheetNumber(name)

    private fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
    }
}
