package com.riolu.vpn.core.agent

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 文档正文提取的结构化结果。
 *
 * [text] 为可读副本；[structureCount] 为段落 / 工作表 / 幻灯片 / 页数等可廉价取得的结构计数；
 * [status] 区分可理解、部分可理解与失败；[error] 记录受限或失败原因，不把未解析内容伪装成已提取；
 * [totalLines] 为提取全文行数（截断前），[errorCode] 为稳定的机器可读错误码，[detail] 说明读到的部件。
 */
data class DocumentExtractResult(
    val format: String,
    val text: String?,
    val structureCount: Int,
    val status: String,
    val error: String,
    val truncated: Boolean,
    val totalLines: Int = 0,
    val errorCode: String = "",
    val detail: String = "",
    val structureNote: String = "",
    val formulaCells: Int = 0,
    val formulaCached: Int = 0,
    val formulaUncached: Int = 0,
    val profileNote: String = "",
)

/**
 * 纯 JDK 实现的文档正文提取，不依赖 Android 框架，可在本地 JVM 单测中直接调用。
 *
 * OOXML（docx/xlsx/pptx）与 OpenDocument（odt/ods/odp）直接解压读取内部 XML；PDF 经独立薄封装调用离线解析库。
 * XML 解析关闭外部实体与 DTD，解压条目数、单条与总体积、输出文本长度均设上限，
 * 防 XML 外部实体注入与压缩包炸弹；解析失败落失败或部分可理解并给出稳定错误码与原因。
 */
object DocumentBodyExtractor {

    const val TEXT_COPY_LIMIT = 20_000
    const val FULL_TEXT_LIMIT = 1_000_000
    const val MAX_ENTRIES = 512
    private const val MAX_ENTRY_UNCOMPRESSED = 2L * 1024 * 1024
    private const val MAX_TOTAL_UNCOMPRESSED = 8L * 1024 * 1024
    private const val MAX_PROFILE_SHEETS = 3
    private const val MAX_PROFILE_COLUMNS = 10
    private const val MAX_DISTINCT_TRACKED = 1000
    private const val MAX_XLSX_COLUMN = 256

    const val ERR_ENCRYPTED = "ERR_ENCRYPTED"
    const val ERR_TYPE_MISMATCH = "ERR_TYPE_MISMATCH"
    const val ERR_UNSUPPORTED = "ERR_UNSUPPORTED"
    const val ERR_CORRUPT = "ERR_CORRUPT"
    const val ERR_NOT_FOUND = "ERR_NOT_FOUND"
    const val ERR_NO_TEXT_PART = "ERR_NO_TEXT_PART"
    const val ERR_INVALID_PATH = "ERR_INVALID_PATH"

    private val ZIPPED_DOCS = setOf("docx", "xlsx", "pptx", "odt", "ods", "odp")
    private val ODF_FORMATS = setOf("odt", "ods", "odp")
    private val OOXML_FORMATS = setOf("docx", "xlsx", "pptx")
    private val LEGACY_OFFICE = setOf("doc", "xls", "ppt", "rtf")

    private val OLE2_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(),
    )

    private enum class Magic { ZIP, OLE2, PDF, OTHER, EMPTY }

    private data class ParsedDocument(
        val lines: List<String>,
        val structureCount: Int,
        val detail: String,
        val structureNote: String = "",
        val formulaCells: Int = 0,
        val formulaCached: Int = 0,
        val formulaUncached: Int = 0,
        val profileNote: String = "",
    )

    private data class NamedPart(val name: String, val path: String)

    /** 按扩展名判定文档子类型；无法归入已知格式时返回 unknown */
    fun documentFormat(originalName: String): String = when (extensionOf(originalName)) {
        "pdf" -> "pdf"
        "docx" -> "docx"
        "xlsx" -> "xlsx"
        "pptx" -> "pptx"
        "odt" -> "odt"
        "ods" -> "ods"
        "odp" -> "odp"
        in LEGACY_OFFICE -> "legacy"
        else -> "unknown"
    }

    /** 是否为已接入正文提取的文档格式（含旧版提示类格式） */
    fun isKnownDocument(originalName: String): Boolean {
        val format = documentFormat(originalName)
        return format == "pdf" || format in ZIPPED_DOCS || format == "legacy"
    }

    /** 归一化 format 参数提示；auto 表示按扩展名判定，无法识别返回 null */
    fun normalizeFormatHint(raw: String): String? {
        return when (val value = raw.trim().lowercase()) {
            "", "auto" -> "auto"
            "docx", "xlsx", "pptx", "pdf", "odt", "ods", "odp" -> value
            "doc", "xls", "ppt", "rtf" -> "legacy"
            else -> null
        }
    }

    /**
     * 提取入口。
     *
     * [formatHint] 为 auto 时按扩展名判定；显式指定时先校验文件头与声明格式是否一致。
     * 文件头是 OLE2 且包含加密容器条目时优先报加密；OLE2 伪装成 docx 等报类型误判。
     */
    fun extract(file: File, originalName: String, formatHint: String = "auto"): DocumentExtractResult {
        val hint = normalizeFormatHint(formatHint)
            ?: return failure(
                "unknown", ERR_UNSUPPORTED,
                "检测到：format 参数为不支持的取值「" + formatHint + "」。\n" +
                    "建议：改用 auto、docx、xlsx、pptx、odt、ods、odp、pdf 或 doc（旧版提示类）。",
            )
        val extFormat = documentFormat(originalName)
        val format = if (hint == "auto") extFormat else hint
        if (!file.isFile) {
            return failure(format, ERR_NOT_FOUND, "文件不存在或不可读：" + originalName)
        }
        val magic = sniffMagic(file)
        if (magic == Magic.OLE2) {
            if (hasOle2Encryption(file)) {
                return failure(
                    format, ERR_ENCRYPTED,
                    "检测到：OLE2 复合文档容器内包含 EncryptionInfo 与 EncryptedPackage（Office 加密包）。\n" +
                        "建议：请先解除密码保护或另存为不加密的 PDF/OOXML 后重试。",
                )
            }
            if (format in ZIPPED_DOCS || format == "pdf") {
                return failure(
                    "legacy", ERR_TYPE_MISMATCH,
                    "检测到：文件头是 OLE2 复合文档（D0 CF 11 E0），但扩展名/format 声明为 " + format + "。\n" +
                        "建议：可能是旧版 Office 改扩展名或受保护容器，请确认类型，或用 format=doc 查看旧版提示，或另存为 PDF/OOXML。",
                )
            }
        }
        if (magic == Magic.ZIP) {
            if (format == "pdf") {
                return failure(
                    format, ERR_TYPE_MISMATCH,
                    "检测到：文件头是 ZIP/OOXML 容器（PK），但扩展名/format 声明为 PDF。\n" +
                        "建议：更正扩展名或改用 format=docx/xlsx/pptx；若确为 PDF 请重新导出文件。",
                )
            }
            if (format == "legacy") {
                return failure(
                    "legacy", ERR_TYPE_MISMATCH,
                    "检测到：文件头是 ZIP（OOXML/OpenDocument 容器，PK），但声明为旧版 Office/RTF。\n" +
                        "建议：按实际内容改用 format=docx/xlsx/pptx，或确认扩展名是否写错。",
                )
            }
        }
        if (magic == Magic.PDF && format != "pdf") {
            return failure(
                format, ERR_TYPE_MISMATCH,
                "检测到：文件头是 PDF（%PDF），但扩展名/format 声明为 " + format + "。\n" +
                    "建议：更正扩展名，或改用 format=pdf 重试。",
            )
        }
        if (format == "pdf" && magic != Magic.PDF && magic != Magic.ZIP && magic != Magic.OLE2 && magic != Magic.EMPTY) {
            return failure(
                format, ERR_TYPE_MISMATCH,
                "检测到：文件头不是 PDF（%PDF），但扩展名/format 声明为 PDF。\n建议：确认文件类型或改用正确的 format 参数。",
            )
        }
        return when (format) {
            "pdf" -> PdfBodyExtractor.extract(file)
            in OOXML_FORMATS, in ODF_FORMATS -> extractZipBased(file, format)
            "legacy" -> failure(
                "legacy", ERR_UNSUPPORTED,
                "检测到：旧版二进制 Office（.doc/.xls/.ppt）或 RTF 格式，当前宿主不支持正文提取（没有内置解析器），本次不解析。\n" +
                    "建议：在 Office 中另存为 PDF 或 OOXML（docx/xlsx/pptx）后用 document_extract 重试；" +
                    "若文件其实是压缩包或 PDF，可显式传 format 参数核对文件头。",
            )
            else -> failure(
                "unknown", ERR_UNSUPPORTED,
                "检测到：扩展名 " + extensionOf(originalName) + " 不在已接入的文档格式内。\n" +
                    "建议：支持 docx、xlsx、pptx、odt、ods、odp、pdf；旧版 .doc 等请先另存为 PDF 或 OOXML。",
            )
        }
    }

    private fun extractZipBased(file: File, format: String): DocumentExtractResult {
        val zip = runCatching { ZipFile(file) }.getOrElse {
            return failure(
                format, ERR_CORRUPT,
                "检测到：文件头疑似 ZIP（PK），但无法作为 ZIP 打开。\n原因：" + (it.message ?: "无法打开") + "\n建议：确认文件未损坏或被截断，重新导出后再试。",
            )
        }
        zip.use { archive ->
            val entries = archive.entries().toList()
            if (entries.size > MAX_ENTRIES) {
                return failure(
                    format, ERR_CORRUPT,
                    "检测到：压缩包条目数 " + entries.size + "，超过安全上限 " + MAX_ENTRIES + "。\n" +
                        "建议：该文件可能为压缩包炸弹或被误判为文档，请确认来源后拆分或另行处理。",
                )
            }
            var totalUncompressed = 0L
            for (entry in entries) {
                if (isTraversalName(entry.name)) {
                    return failure(
                        format, ERR_CORRUPT,
                        "检测到：压缩包包含越界路径条目 " + entry.name + "，已按安全策略拒绝解析。\n" +
                            "建议：确认文件来源；正常 Office/OpenDocument 文档不会包含 ../ 或绝对路径条目。",
                    )
                }
                if (entry.size > MAX_ENTRY_UNCOMPRESSED) {
                    return failure(
                        format, ERR_CORRUPT,
                        "检测到：条目 " + entry.name + " 解压体积 " + entry.size + " 字节，超过单条目安全上限。\n" +
                            "建议：确认文件是否被异常放大或损坏，必要时拆分文档后再提取。",
                    )
                }
                totalUncompressed += entry.size.coerceAtLeast(0L)
                if (totalUncompressed > MAX_TOTAL_UNCOMPRESSED) {
                    return failure(
                        format, ERR_CORRUPT,
                        "检测到：压缩包累计解压体积超过安全上限 " + MAX_TOTAL_UNCOMPRESSED + " 字节。\n" +
                            "建议：确认文件来源，拆分或另存为更小的文档后再提取。",
                    )
                }
            }

            val names = entries.map { it.name }.toSet()
            val parsed = runCatching {
                when (format) {
                    "docx" -> parseDocx(archive)
                    "xlsx" -> parseXlsx(archive, names)
                    "pptx" -> parsePptx(archive, names)
                    "odt", "ods", "odp" -> parseOdf(archive, format)
                    else -> error("未知的压缩文档格式：" + format)
                }
            }.getOrElse {
                return failure(
                    format, ERR_CORRUPT,
                    "检测到：压缩包可打开（" + entries.size + " 个条目），但正文解析失败。\n" +
                        "原因：" + (it.message ?: "XML 结构异常或文档已损坏") + "\n" +
                        "建议：确认文件未损坏；若为其他格式请用 format 参数核对或用对应工具打开。",
                )
            }

            val full = collapseText(parsed.lines.joinToString("\n"))
            if (full.isBlank()) {
                val parts = entries.map { it.name }.take(16).joinToString("、")
                val shown = if (parts.isBlank()) "无" else parts
                return DocumentExtractResult(
                    format = format,
                    text = null,
                    structureCount = parsed.structureCount,
                    status = AttachmentStatus.PARTIAL,
                    error = "错误码：" + ERR_NO_TEXT_PART + "\n" +
                        "检测到部件：" + shown + "（共 " + entries.size + " 个条目）；未发现可提取文本。\n" +
                        "建议：确认是否为空文档、纯图片/图表文档，或文本位于未支持的部件中；" +
                        "可用 attachment_inspect 查看部件清单或改用图像/OCR 通道。",
                    truncated = false,
                    totalLines = 0,
                    errorCode = ERR_NO_TEXT_PART,
                    detail = parsed.detail,
                    structureNote = parsed.structureNote,
                    formulaCells = parsed.formulaCells,
                    formulaCached = parsed.formulaCached,
                    formulaUncached = parsed.formulaUncached,
                    profileNote = parsed.profileNote,
                )
            }
            val totalLines = full.split('\n').size
            val truncated = full.length > FULL_TEXT_LIMIT
            val copy = if (truncated) full.take(FULL_TEXT_LIMIT) else full
            return DocumentExtractResult(
                format = format,
                text = copy,
                structureCount = parsed.structureCount,
                status = if (truncated) AttachmentStatus.PARTIAL else AttachmentStatus.UNDERSTANDABLE,
                error = if (truncated) "正文超出提取上限（" + FULL_TEXT_LIMIT + " 字符），已截断。" else "",
                truncated = truncated,
                totalLines = totalLines,
                errorCode = "",
                detail = parsed.detail,
                structureNote = parsed.structureNote,
                formulaCells = parsed.formulaCells,
                formulaCached = parsed.formulaCached,
                formulaUncached = parsed.formulaUncached,
                profileNote = parsed.profileNote,
            )
        }
    }

    // ---------- docx ----------

    private fun parseDocx(archive: ZipFile): ParsedDocument {
        val entry = archive.getEntry("word/document.xml")
            ?: error("缺少 word/document.xml")
        val doc = parseXml(archive.getInputStream(entry))
        val paragraphs = collectElements(doc.documentElement, setOf("p"))
        val lines = mutableListOf<String>()
        var count = 0
        for (paragraph in paragraphs) {
            val builder = StringBuilder()
            appendDocxInline(paragraph, builder)
            val text = builder.toString()
            if (text.isNotBlank()) {
                count++
                text.split('\n').forEach { part -> if (part.isNotBlank()) lines += part }
            }
        }
        val note = "段落 " + count + " 个，提取正文 " + lines.size + " 行"
        return ParsedDocument(lines, count, "解压 word/document.xml", note)
    }

    /** docx 段落内联文本：w:t 取字，w:tab 制表，w:br / w:cr 换行 */
    private fun appendDocxInline(node: Node, builder: StringBuilder) {
        var child = node.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val element = child as Element
                when (element.localName) {
                    "p" -> Unit // 嵌套段落由外层独立遍历，避免重复
                    "t" -> builder.append(element.textContent.orEmpty())
                    "tab" -> builder.append('\t')
                    "br", "cr" -> builder.append('\n')
                    "noBreakHyphen" -> builder.append('-')
                    "softHyphen" -> Unit
                    else -> appendDocxInline(element, builder)
                }
            }
            child = child.nextSibling
        }
    }

    // ---------- xlsx ----------

    private fun parseXlsx(archive: ZipFile, names: Set<String>): ParsedDocument {
        val shared = readSharedStrings(archive)
        val sheets = xlsxSheetList(archive, names)
        val lines = mutableListOf<String>()
        var sheetsWithText = 0
        val emptySheets = mutableListOf<String>()
        val sheetStarts = mutableListOf<String>()
        val profileBlocks = mutableListOf<String>()
        var formulaCells = 0
        var formulaCached = 0
        var formulaUncached = 0
        sheets.forEachIndexed { index, sheet ->
            val entry = archive.getEntry(sheet.path)
            if (entry == null) {
                emptySheets += (index + 1).toString() + "（" + sheet.name + "，部件缺失）"
                return@forEachIndexed
            }
            val doc = parseXml(archive.getInputStream(entry))
            val rows = doc.getElementsByTagNameNS("*", "row")
            val sheetLines = mutableListOf<String>()
            val sheetRows = mutableListOf<List<String>>()
            for (r in 0 until rows.length) {
                val row = rows.item(r)
                val cells = mutableListOf<String>()
                val cellNodes = row.childNodes
                var c = 0
                while (c < cellNodes.length) {
                    val node = cellNodes.item(c)
                    if (node.nodeType == Node.ELEMENT_NODE && (node as Element).localName == "c") {
                        val data = xlsxCellData(node, shared)
                        if (data.isFormula) {
                            formulaCells++
                            if (data.hasCached) formulaCached++ else formulaUncached++
                        }
                        val column = xlsxColumnIndex(node.getAttribute("r")) ?: cells.size
                        while (cells.size < column) cells += ""
                        if (column < cells.size) {
                            cells[column] = data.text
                        } else {
                            cells += data.text
                        }
                    }
                    c++
                }
                val rowText = cells.joinToString("\t")
                if (rowText.isNotBlank()) {
                    sheetLines += rowText
                    sheetRows += cells
                }
            }
            val startLine = lines.size + 1
            sheetStarts += sheet.name + "=第" + startLine + "行"
            lines += "【工作表：" + sheet.name + "】"
            lines += sheetLines
            if (sheetRows.isNotEmpty() && profileBlocks.size < MAX_PROFILE_SHEETS) {
                buildSheetProfile(sheet.name, sheetRows)?.let { profileBlocks += it }
            }
            if (sheetLines.isEmpty()) {
                emptySheets += (index + 1).toString() + "（" + sheet.name + "）"
            } else {
                sheetsWithText++
            }
        }
        val noteBuilder = StringBuilder()
        if (sheets.isNotEmpty()) {
            noteBuilder.append("检测到 ").append(sheets.size).append(" 个工作表，其中 ")
                .append(sheetsWithText).append(" 个有文本")
            if (emptySheets.isNotEmpty()) noteBuilder.append("；无文本：").append(emptySheets.joinToString("、"))
            if (sheets.size > 1) {
                val shown = sheetStarts.take(8).joinToString("、")
                val suffix = if (sheetStarts.size > 8) "…等共 " + sheetStarts.size + " 个" else ""
                noteBuilder.append("；工作表起始行：").append(shown).append(suffix)
            }
            noteBuilder.append("；值类型：")
                .append(formulaValueSummary(formulaCells, formulaCached, formulaUncached))
        }
        val profileNote = if (profileBlocks.isEmpty()) {
            ""
        } else {
            val skipped = (sheets.size - profileBlocks.size).coerceAtLeast(0)
            profileBlocks.joinToString("\n") + if (skipped > 0) {
                "\n（其余 " + skipped + " 个工作表未展开摘要，可用工作表起始行跳转）"
            } else {
                ""
            }
        }
        return ParsedDocument(
            lines = lines,
            structureCount = sheets.size,
            detail = "解压 xl/workbook.xml 与 xl/worksheets/sheetN.xml",
            structureNote = noteBuilder.toString(),
            formulaCells = formulaCells,
            formulaCached = formulaCached,
            formulaUncached = formulaUncached,
            profileNote = profileNote,
        )
    }

    private fun xlsxSheetList(archive: ZipFile, names: Set<String>): List<NamedPart> {
        val ordered = mutableListOf<NamedPart>()
        val workbook = archive.getEntry("xl/workbook.xml")
        if (workbook != null) {
            val rels = readRelationships(archive, "xl/_rels/workbook.xml.rels")
            val doc = parseXml(archive.getInputStream(workbook))
            val sheetNodes = doc.getElementsByTagNameNS("*", "sheet")
            for (i in 0 until sheetNodes.length) {
                val element = sheetNodes.item(i) as? Element ?: continue
                val name = element.getAttribute("name").ifBlank { "工作表" + (i + 1) }
                val target = relationshipId(element)?.let { rels[it] }
                val path = target?.let { resolvePart("xl", it) } ?: continue
                if (path in names) ordered += NamedPart(name, path)
            }
        }
        if (ordered.isEmpty()) {
            names.filter { it.matches(Regex("xl/worksheets/sheet\\d+\\.xml")) }
                .sortedBy { sheetNumber(it) }
                .forEach { path ->
                    val base = path.substringAfterLast('/').substringBeforeLast('.')
                    ordered += NamedPart(base, path)
                }
        }
        return ordered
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

    private data class XlsxCellData(val text: String, val isFormula: Boolean, val hasCached: Boolean)

    private fun xlsxCellData(cell: Element, shared: Map<Int, String>): XlsxCellData {
        val type = cell.attributes?.getNamedItem("t")?.nodeValue ?: ""
        val formula = directChildElement(cell, "f")
        val valueElement = directChildElement(cell, "v")
        if (formula != null) {
            val formulaText = sanitizeCellText(formula.textContent.orEmpty().trim())
            val cachedRaw = valueElement?.textContent.orEmpty()
            val hasCached = valueElement != null && cachedRaw.isNotEmpty()
            val text = if (hasCached) {
                sanitizeCellText(resolveXlsxValue(type, cachedRaw, shared))
            } else if (formulaText.isNotEmpty()) {
                "=" + formulaText
            } else {
                "=[公式无缓存]"
            }
            return XlsxCellData(text, true, hasCached)
        }
        val raw = when {
            type == "inlineStr" -> descendantText(cell, "is")
            valueElement != null -> resolveXlsxValue(type, valueElement.textContent.orEmpty(), shared)
            else -> descendantText(cell, "v")
        }
        return XlsxCellData(sanitizeCellText(raw), false, false)
    }

    private fun resolveXlsxValue(type: String, raw: String, shared: Map<Int, String>): String {
        return if (type == "s" && raw.isNotBlank()) {
            shared[raw.trim().toIntOrNull()] ?: ""
        } else {
            raw
        }
    }

    /** 单元格内换行与制表符不能进入按行/按列展示的正文，避免一格被拆成多行或多列 */
    private fun sanitizeCellText(raw: String): String {
        return raw.replace("\r\n", "⏎").replace('\n', '⏎').replace('\r', '⏎').replace('\t', ' ')
    }

    private fun directChildElement(node: Node, localName: String): Element? {
        var child = node.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val element = child as Element
                if (element.localName == localName) return element
            }
            child = child.nextSibling
        }
        return null
    }

    /** 解析 A1 样式列引用为 0 起始列号；缺失或超限返回 null 由调用方按顺序追加 */
    private fun xlsxColumnIndex(ref: String): Int? {
        if (ref.isEmpty()) return null
        var index = 0
        var letters = 0
        for (ch in ref) {
            if (ch in 'A'..'Z' || ch in 'a'..'z') {
                index = index * 26 + (ch.uppercaseChar() - 'A' + 1)
                letters++
                if (letters > 3) return null
            } else {
                break
            }
        }
        if (letters == 0) return null
        val zeroBased = index - 1
        return if (zeroBased in 0 until MAX_XLSX_COLUMN) zeroBased else null
    }

    /** 轻量表格摘要：表头、列类型、空值、去重（上限 1000）、可识别日期范围与首尾样本 */
    private fun buildSheetProfile(name: String, rows: List<List<String>>): String? {
        val headerIndex = rows.indexOfFirst { row -> row.any { it.isNotBlank() } }
        if (headerIndex < 0) return null
        val headerRow = rows[headerIndex]
        val dataRows = rows.drop(headerIndex + 1).filter { row -> row.any { it.isNotBlank() } }
        val totalColumns = maxOf(headerRow.size, dataRows.maxOfOrNull { it.size } ?: 0)
        if (totalColumns <= 0) return null
        val columns = minOf(totalColumns, MAX_PROFILE_COLUMNS)
        val builder = StringBuilder()
        builder.append("【工作表：").append(name).append("】数据 ").append(dataRows.size)
            .append(" 行 · 列 ").append(totalColumns)
        if (totalColumns > columns) {
            builder.append("（仅展开前 ").append(columns).append(" 列，其余 ")
                .append(totalColumns - columns).append(" 列未展开）")
        }
        val headerNames = (0 until columns).map { index ->
            headerRow.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }?.take(30) ?: ("列" + (index + 1))
        }
        builder.append("\n表头：[").append(headerNames.joinToString("、")).append("]")
        for (col in 0 until columns) {
            val values = dataRows.map { row -> row.getOrNull(col).orEmpty().trim() }
            val nonNull = values.filter { it.isNotEmpty() }
            val nullCount = dataRows.size - nonNull.size
            val uniq = HashSet<String>()
            var distinctCapped = false
            for (value in nonNull) {
                if (uniq.size < MAX_DISTINCT_TRACKED) {
                    uniq.add(value)
                } else if (!uniq.contains(value)) {
                    distinctCapped = true
                }
            }
            val headerName = headerNames[col]
            val dateHint = isDateHeader(headerName)
            val types = linkedSetOf<String>()
            var isoMin: String? = null
            var isoMax: String? = null
            var serialMin: Long? = null
            var serialMax: Long? = null
            for (value in nonNull) {
                val iso = isoDatePart(value)
                if (iso != null) {
                    types += "日期"
                    if (isoMin == null || iso < isoMin) isoMin = iso
                    if (isoMax == null || iso > isoMax) isoMax = iso
                    continue
                }
                val number = value.toDoubleOrNull()
                if (number != null) {
                    types += "数字"
                    if (dateHint) {
                        val serial = value.toLongOrNull() ?: number.toLong()
                        if (serial in 20000L..70000L) {
                            if (serialMin == null || serial < serialMin) serialMin = serial
                            if (serialMax == null || serial > serialMax) serialMax = serial
                        }
                    }
                } else {
                    types += "文本"
                }
            }
            if (dateHint && serialMin != null && serialMax != null) {
                val minIso = excelSerialToDate(serialMin)
                val maxIso = excelSerialToDate(serialMax)
                if (minIso != null && maxIso != null) {
                    if (isoMin == null || minIso < isoMin) isoMin = minIso
                    if (isoMax == null || maxIso > isoMax) isoMax = maxIso
                }
            }
            val typeName = when {
                nonNull.isEmpty() -> "空"
                types.size == 1 -> types.first()
                else -> "混合（" + types.joinToString("/") + "）"
            }
            builder.append("\n- ").append(headerName).append("：类型=").append(typeName)
                .append("，空值=").append(nullCount)
                .append("，去重=").append(if (distinctCapped) "≥" + MAX_DISTINCT_TRACKED else uniq.size.toString())
            if (isoMin != null && isoMax != null) {
                builder.append("，日期范围=").append(isoMin).append(" ~ ").append(isoMax)
            }
        }
        if (dataRows.isEmpty()) {
            builder.append("\n样本：仅有表头，无数据行")
        } else {
            val firstIndices = (0 until minOf(3, dataRows.size)).toList()
            val tailStart = maxOf(firstIndices.size, dataRows.size - 3)
            val tailIndices = (tailStart until dataRows.size).toList()
            builder.append("\n首").append(firstIndices.size).append("行样本：")
                .append(firstIndices.joinToString(" ／ ") { sheetSampleRow(dataRows[it], columns) })
            if (tailIndices.isNotEmpty()) {
                builder.append("\n末").append(tailIndices.size).append("行样本：")
                    .append(tailIndices.joinToString(" ／ ") { sheetSampleRow(dataRows[it], columns) })
            }
        }
        return builder.toString()
    }

    private fun sheetSampleRow(row: List<String>, columns: Int): String {
        val text = (0 until columns).map { row.getOrNull(it).orEmpty().trim() }.joinToString(" | ")
        return text.take(180).ifBlank { "（空行）" }
    }

    private fun isDateHeader(name: String): Boolean {
        val lower = name.lowercase()
        return listOf("日期", "时间", "应还", "到期", "截止", "date", "time").any { lower.contains(it) }
    }

    private fun isoDatePart(value: String): String? {
        return Regex("^\\d{4}-\\d{2}-\\d{2}").find(value.trim())?.value
    }

    /** Excel 1900 日期序列号转 yyyy-MM-dd（1970-01-01 序列号为 25569） */
    private fun excelSerialToDate(serial: Long): String? {
        if (serial <= 0L) return null
        var z = serial - 25569L
        z += 719468L
        val era = (if (z >= 0) z else z - 146096L) / 146097L
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L
        val y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val d = doy - (153L * mp + 2L) / 5L + 1L
        val m = mp + if (mp < 10L) 3L else -9L
        val year = y + if (m <= 2L) 1L else 0L
        if (year < 1900L || year > 2200L) return null
        return String.format(java.util.Locale.ROOT, "%04d-%02d-%02d", year, m, d)
    }

    // ---------- pptx ----------

    private fun parsePptx(archive: ZipFile, names: Set<String>): ParsedDocument {
        val slides = pptxSlideList(archive, names)
        val lines = mutableListOf<String>()
        var slidesWithText = 0
        val emptyPages = mutableListOf<Int>()
        slides.forEachIndexed { index, slide ->
            val entry = archive.getEntry(slide.path)
            if (entry == null) {
                emptyPages += index + 1
                return@forEachIndexed
            }
            val doc = parseXml(archive.getInputStream(entry))
            val paragraphs = collectElements(doc.documentElement, setOf("p"))
            val before = lines.size
            for (paragraph in paragraphs) {
                val builder = StringBuilder()
                appendPptxInline(paragraph, builder)
                val text = builder.toString()
                if (text.isNotBlank()) {
                    text.split('\n').forEach { part -> if (part.isNotBlank()) lines += part }
                }
            }
            if (lines.size == before) {
                // 兼容没有 a:p 段落包装的简化幻灯片：直接收集所有 a:t 文本
                val fallbackText = descendantText(doc.documentElement, "t").trim()
                if (fallbackText.isNotEmpty()) {
                    fallbackText.split('\n').forEach { part -> if (part.isNotBlank()) lines += part.trim() }
                }
            }
            if (lines.size > before) slidesWithText++ else emptyPages += index + 1
        }
        val note = if (slides.isEmpty()) {
            ""
        } else {
            "检测到 " + slides.size + " 页幻灯片，其中 " + slidesWithText + " 页有文本" +
                (if (emptyPages.isNotEmpty()) "；第 " + emptyPages.joinToString("、") + " 页无文本（空版面）" else "")
        }
        return ParsedDocument(lines, slides.size, "解压 ppt/presentation.xml 与 ppt/slides/slideN.xml", note)
    }

    /** 幻灯片顺序以 presentation.xml 的 sldIdLst 为准，文件名只在缺少关系时兜底 */
    private fun pptxSlideList(archive: ZipFile, names: Set<String>): List<NamedPart> {
        val ordered = mutableListOf<NamedPart>()
        val presentation = archive.getEntry("ppt/presentation.xml")
        if (presentation != null) {
            val rels = readRelationships(archive, "ppt/_rels/presentation.xml.rels")
            val doc = parseXml(archive.getInputStream(presentation))
            val sldIds = doc.getElementsByTagNameNS("*", "sldId")
            for (i in 0 until sldIds.length) {
                val element = sldIds.item(i) as? Element ?: continue
                val target = relationshipId(element)?.let { rels[it] } ?: continue
                val path = resolvePart("ppt", target) ?: continue
                if (path in names) ordered += NamedPart("幻灯片" + (i + 1), path)
            }
        }
        if (ordered.isEmpty()) {
            names.filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                .sortedBy { slideNumber(it) }
                .forEach { path ->
                    val base = path.substringAfterLast('/').substringBeforeLast('.')
                    ordered += NamedPart(base, path)
                }
        }
        return ordered
    }

    /** 幻灯片段落内联文本：a:t 取字，a:br 换行 */
    private fun appendPptxInline(node: Node, builder: StringBuilder) {
        var child = node.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) {
                val element = child as Element
                when (element.localName) {
                    "p" -> Unit
                    "t" -> builder.append(element.textContent.orEmpty())
                    "br" -> builder.append('\n')
                    "tab" -> builder.append('\t')
                    else -> appendPptxInline(element, builder)
                }
            }
            child = child.nextSibling
        }
    }

    // ---------- OpenDocument ----------

    private fun parseOdf(archive: ZipFile, format: String): ParsedDocument {
        val entry = archive.getEntry("content.xml") ?: error("缺少 content.xml")
        val doc = parseXml(archive.getInputStream(entry))
        val root = doc.documentElement
        val lines = mutableListOf<String>()
        var count = 0
        var odfNote = ""
        when (format) {
            "odt" -> {
                val paragraphs = collectElements(root, setOf("p", "h"))
                count = paragraphs.size
                for (paragraph in paragraphs) {
                    val builder = StringBuilder()
                    appendOdfInline(paragraph, builder)
                    val text = builder.toString()
                    if (text.isNotBlank()) text.split('\n').forEach { part -> if (part.isNotBlank()) lines += part }
                }
                odfNote = if (count == 0) "" else "检测到 " + count + " 个段落，提取正文 " + lines.size + " 行"
            }
            "odp" -> {
                val pages = collectElements(root, setOf("page"))
                count = pages.size
                val emptyPages = mutableListOf<Int>()
                pages.forEachIndexed { index, page ->
                    val paragraphs = collectElements(page, setOf("p", "h"))
                    val pageLines = mutableListOf<String>()
                    for (paragraph in paragraphs) {
                        val builder = StringBuilder()
                        appendOdfInline(paragraph, builder)
                        val text = builder.toString()
                        if (text.isNotBlank()) text.split('\n').forEach { part -> if (part.isNotBlank()) pageLines += part }
                    }
                    if (pageLines.isNotEmpty()) {
                        lines += "【幻灯片 " + (index + 1) + "】"
                        lines += pageLines
                    } else {
                        emptyPages += index + 1
                    }
                }
                odfNote = if (pages.isEmpty()) "" else {
                    "检测到 " + pages.size + " 页幻灯片，其中 " + (pages.size - emptyPages.size) + " 页有文本" +
                        (if (emptyPages.isNotEmpty()) "；第 " + emptyPages.joinToString("、") + " 页无文本（空版面）" else "")
                }
            }
            "ods" -> {
                val tables = collectElements(root, setOf("table"))
                count = tables.size
                val emptySheets = mutableListOf<String>()
                tables.forEachIndexed { tableIndex, table ->
                    val name = attrLocal(table, "name").ifBlank { "工作表" + (tableIndex + 1) }
                    lines += "【工作表：" + name + "】"
                    val before = lines.size
                    val rows = collectElements(table, setOf("table-row"))
                    for (row in rows) {
                        val cells = mutableListOf<String>()
                        var child = row.firstChild
                        while (child != null) {
                            if (child.nodeType == Node.ELEMENT_NODE) {
                                val cell = child as Element
                                if (cell.localName == "table-cell") {
                                    val builder = StringBuilder()
                                    appendOdfInline(cell, builder)
                                    cells += builder.toString().replace('\n', ' ').trim()
                                    val repeat = attrLocal(cell, "number-columns-repeated").toIntOrNull() ?: 1
                                    if (repeat in 2..32 && cells.last().isEmpty()) {
                                        repeat(repeat - 1) { cells += "" }
                                    }
                                }
                            }
                            child = child.nextSibling
                        }
                        val rowText = cells.joinToString("\t")
                        if (rowText.isNotBlank()) lines += rowText
                    }
                    if (lines.size == before) emptySheets += (tableIndex + 1).toString() + "（" + name + "）"
                }
                odfNote = if (tables.isEmpty()) "" else {
                    "检测到 " + tables.size + " 个工作表，其中 " + (tables.size - emptySheets.size) + " 个有文本" +
                        (if (emptySheets.isNotEmpty()) "；无文本：" + emptySheets.joinToString("、") else "")
                }
            }
        }
        return ParsedDocument(lines, count, "解压 content.xml", odfNote)
    }

    private fun appendOdfInline(node: Node, builder: StringBuilder) {
        var child = node.firstChild
        while (child != null) {
            when (child.nodeType) {
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> builder.append(child.nodeValue.orEmpty())
                Node.ELEMENT_NODE -> {
                    val element = child as Element
                    when (element.localName) {
                        "s" -> {
                            val count = attrLocal(element, "c").toIntOrNull() ?: 1
                            builder.append(" ".repeat(count.coerceIn(1, 50)))
                        }
                        "tab" -> builder.append('\t')
                        "line-break" -> builder.append('\n')
                        "p", "h" -> Unit
                        else -> appendOdfInline(element, builder)
                    }
                }
            }
            child = child.nextSibling
        }
    }

    // ---------- 通用 XML / ZIP 辅助 ----------

    /** 按文档顺序收集指定本地名的元素；遇到目标元素后不再深入其子节点 */
    private fun collectElements(root: Node, localNames: Set<String>): List<Element> {
        val out = mutableListOf<Element>()
        fun visit(node: Node) {
            var child = node.firstChild
            while (child != null) {
                if (child.nodeType == Node.ELEMENT_NODE) {
                    val element = child as Element
                    if (element.localName in localNames) {
                        out += element
                    } else {
                        visit(element)
                    }
                }
                child = child.nextSibling
            }
        }
        visit(root)
        return out
    }

    /** 读取元素下指定本地名元素的文本（用于 si / v / is 等可能嵌套多层的内联结构） */
    private fun descendantText(node: Node, localName: String): String {
        val collected = mutableListOf<String>()
        fun walk(current: Node) {
            var child = current.firstChild
            while (child != null) {
                if (child.nodeType == Node.ELEMENT_NODE) {
                    val element = child as Element
                    if (element.localName == localName) {
                        collected += element.textContent.orEmpty()
                    } else {
                        walk(element)
                    }
                }
                child = child.nextSibling
            }
        }
        walk(node)
        return collected.joinToString("")
    }

    private fun readRelationships(archive: ZipFile, path: String): Map<String, String> {
        val entry = archive.getEntry(path) ?: return emptyMap()
        val doc = parseXml(archive.getInputStream(entry))
        val nodes = doc.getElementsByTagNameNS("*", "Relationship")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            val id = element.getAttribute("Id").trim()
            val target = element.getAttribute("Target").trim()
            if (id.isNotEmpty() && target.isNotEmpty() && !target.contains("://")) {
                out[id] = target
            }
        }
        return out
    }

    private fun relationshipId(element: Element): String? {
        val attributes = element.attributes ?: return null
        var fallback: String? = null
        for (i in 0 until attributes.length) {
            val attr = attributes.item(i) as org.w3c.dom.Attr
            val value = attr.nodeValue?.trim().orEmpty()
            if (value.isEmpty()) continue
            // 优先取带命名空间的 r:id（如 sldId 同时有普通 id 属性，不能误取成数字编号）
            if (attr.name == "r:id" || (attr.localName == "id" && !attr.namespaceURI.isNullOrEmpty())) {
                return value
            }
            if (attr.localName == "id" && attr.namespaceURI.isNullOrEmpty() && fallback == null) {
                fallback = value
            }
        }
        return fallback
    }

    private fun attrLocal(element: Element, localName: String): String {
        val attributes = element.attributes ?: return ""
        for (i in 0 until attributes.length) {
            val attr = attributes.item(i) as org.w3c.dom.Attr
            if (attr.localName == localName || attr.name == localName) {
                return attr.nodeValue.orEmpty()
            }
        }
        return ""
    }

    /** 把关系目标解析为相对压缩包根的部件路径 */
    private fun resolvePart(baseDir: String, target: String): String? {
        val cleaned = target.trim()
        if (cleaned.isEmpty()) return null
        val combined = if (cleaned.startsWith("/")) cleaned.removePrefix("/") else baseDir + "/" + cleaned
        val parts = ArrayDeque<String>()
        for (segment in combined.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast() else return null
                else -> parts.addLast(segment)
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString("/")
    }

    private fun parseXml(input: java.io.InputStream): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val builder = factory.newDocumentBuilder()
        return input.use { builder.parse(it) }
    }

    private fun sniffMagic(file: File): Magic {
        val header = ByteArray(8)
        val read = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(-1)
        if (read <= 0) return if (read == 0) Magic.EMPTY else Magic.OTHER
        fun starts(prefix: ByteArray): Boolean {
            if (read < prefix.size) return false
            for (i in prefix.indices) if (header[i] != prefix[i]) return false
            return true
        }
        if (starts(byteArrayOf('P'.code.toByte(), 'K'.code.toByte()))) return Magic.ZIP
        if (starts(byteArrayOf('%'.code.toByte(), 'P'.code.toByte(), 'D'.code.toByte(), 'F'.code.toByte()))) {
            return Magic.PDF
        }
        if (starts(OLE2_MAGIC)) return Magic.OLE2
        return Magic.OTHER
    }

    /** OLE2 复合文档中是否包含 Office 加密容器条目（目录项名为 UTF-16LE） */
    private fun hasOle2Encryption(file: File): Boolean {
        val bytes = runCatching {
            val size = file.length()
            if (size <= 0L) return false
            val cap = minOf(size, 8L * 1024 * 1024).toInt()
            val all = ByteArray(cap)
            var offset = 0
            file.inputStream().use { input ->
                while (offset < cap) {
                    val read = input.read(all, offset, cap - offset)
                    if (read <= 0) break
                    offset += read
                }
            }
            if (offset == cap) all else all.copyOf(offset)
        }.getOrNull() ?: return false
        return containsUtf16Le(bytes, "EncryptionInfo") && containsUtf16Le(bytes, "EncryptedPackage")
    }

    private fun containsUtf16Le(haystack: ByteArray, needle: String): Boolean {
        val target = needle.toByteArray(Charsets.UTF_16LE)
        if (target.isEmpty() || haystack.size < target.size) return false
        outer@ for (i in 0..haystack.size - target.size) {
            for (j in target.indices) {
                if (haystack[i + j] != target[j]) continue@outer
            }
            return true
        }
        return false
    }

    /** 统一的公式/值类型说明，供 xlsx 结构行与 attachment_inspect 复用 */
    fun formulaValueSummary(total: Int, cached: Int, uncached: Int): String = when {
        total <= 0 -> "全部字面量"
        uncached > 0 -> "含 " + total + " 个公式（" + cached + " 个已取缓存计算值，" +
            uncached + " 个无缓存结果已标记为 =公式 或 =[公式无缓存]）"
        else -> "含 " + total + " 个公式（" + cached + " 个已取缓存计算值）"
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

    private fun failure(format: String, code: String, message: String, structureCount: Int = 0): DocumentExtractResult {
        return DocumentExtractResult(
            format = format,
            text = null,
            structureCount = structureCount,
            status = AttachmentStatus.FAILED,
            error = "错误码：" + code + "\n" + message,
            truncated = false,
            totalLines = 0,
            errorCode = code,
            detail = "",
        )
    }

    private fun isTraversalName(name: String): Boolean {
        val normalized = name.replace('\\', '/')
        if (normalized.startsWith("/")) return true
        return normalized.split("/").any { it == ".." }
    }

    private fun sheetNumber(name: String): Int =
        Regex("sheet(\\d+)\\.xml").find(name)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: Int.MAX_VALUE

    private fun slideNumber(name: String): Int =
        Regex("slide(\\d+)\\.xml").find(name)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: Int.MAX_VALUE

    private fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
    }
}
