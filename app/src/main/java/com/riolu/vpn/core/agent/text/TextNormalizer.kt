package com.riolu.vpn.core.agent.text

import com.riolu.vpn.core.agent.AttachmentExtractor
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlin.math.min

/**
 * 文本与代码归一化：编码探测、二进制识别、语言标注、行号与表格结构、分段截断。
 *
 * 该模块只依赖 JDK，便于本地单测覆盖编码与二进制分支；不在此处做图片或文档解析。
 * 二进制内容不强行解码成乱码正文，直接标记为不可读文本并给出原因。
 */
object TextNormalizer {

    /** 归一化正文的默认行数上限，超出截断并在结果里标注 */
    const val MAX_LINES = 800

    /** 控制字符占比超过该比例视为二进制；除 NUL 外，制表/换行/回车不计入 */
    private const val BINARY_CONTROL_RATIO = 0.30

    /** 表格判定：分隔符在首行出现次数达到该阈值才视为表格 */
    private const val MIN_TABLE_DELIMITERS = 1

    /** 一条被解码并归一化的文本产物 */
    data class NormalizedText(
        val charset: String,
        val language: String,
        val lineCount: Int,
        /** 截断前原文总行数；未截断时等于 lineCount */
        val totalLines: Int = lineCount,
        val text: String,
        val truncated: Boolean,
        val table: TableStructure?,
        val notes: List<String>,
    )

    /** CSV/TSV 结构摘要；非表格为 null */
    data class TableStructure(
        val delimiter: Char,
        val header: List<String>,
        val columnCount: Int,
        val rowCount: Int,
        val oddRows: Int,
    )

    /** 二进制识别结果；[readable] 为 false 时不应把内容当文本解码 */
    data class BinaryResult(val readable: Boolean, val nulCount: Int, val controlRatio: Double, val reason: String)

    /** 识别原件是否为二进制；依据 NUL 数量与不可打印控制字符占比 */
    fun detectBinary(bytes: ByteArray): BinaryResult {
        if (bytes.isEmpty()) return BinaryResult(false, 0, 0.0, "空文件")
        var nul = 0
        var control = 0
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            if (value == 0) nul++
            if (value in 1..8 || value in 14..31) control++
        }
        val ratio = control.toDouble() / bytes.size
        if (nul > 0 || ratio > BINARY_CONTROL_RATIO) {
            val reason = if (nul > 0) "包含 NUL 字节，属于二进制内容" else "控制字符占比过高，属于二进制内容"
            return BinaryResult(false, nul, ratio, reason)
        }
        return BinaryResult(true, nul, ratio, "可作为文本读取")
    }

    /** 探测编码：先认 BOM，再按严格 UTF-8 校验；校验失败回退 GBK */
    fun detectCharset(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return "UTF-8"
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return "UTF-16LE"
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return "UTF-16BE"
        return if (isStrictUtf8(bytes)) "UTF-8" else "GBK"
    }

    /** 归一化入口；二进制或空文件返回带原因的不可读结果，不产出乱码正文 */
    fun normalize(bytes: ByteArray, originalName: String, maxLines: Int = MAX_LINES): NormalizedText {
        val binary = detectBinary(bytes)
        if (!binary.readable) {
            return NormalizedText(
                charset = "unknown",
                language = AttachmentExtractor.languageOf(originalName),
                lineCount = 0,
                totalLines = 0,
                text = "",
                truncated = false,
                table = null,
                notes = listOf(binary.reason),
            )
        }
        val charset = detectCharset(bytes)
        val decoded = decode(bytes, charset)
        val cleaned = decoded.replace("\u0000", "")
        val lines = cleaned.lineSequence().toList()
        val truncated = lines.size > maxLines
        val kept = lines.take(maxLines)
        val table = detectTable(kept, originalName)
        val notes = buildList {
            if (truncated) add("内容超过 $maxLines 行，已截断；可按行段读取剩余部分。")
            if (charset != "UTF-8") add("文件编码按 $charset 解码。")
        }
        return NormalizedText(
            charset = charset,
            language = AttachmentExtractor.languageOf(originalName),
            lineCount = kept.size,
            totalLines = lines.size,
            text = kept.joinToString("\n"),
            truncated = truncated,
            table = table,
            notes = notes,
        )
    }

    /** 按行段读取正文；超出范围的行被裁剪，空段返回空串 */
    fun readSegment(text: String, startLine: Int, endLine: Int): String {
        val lines = text.lineSequence().toList()
        if (lines.isEmpty()) return ""
        val from = startLine.coerceAtLeast(0)
        val to = endLine.coerceAtMost(lines.size).coerceAtLeast(from)
        return lines.subList(from, to).joinToString("\n")
    }

    /** 探测 CSV/TSV：按扩展名优先，否则统计行内最常见分隔符；列数不一致的行计为异常行 */
    private fun detectTable(lines: List<String>, originalName: String): TableStructure? {
        if (lines.isEmpty()) return null
        val extension = originalName.substringAfterLast('.', "").lowercase()
        val delimiter = when {
            extension == "tsv" -> '\t'
            extension == "csv" -> ','
            else -> commonDelimiter(lines) ?: return null
        }
        val rows = lines.map { it.split(delimiter) }
        val header = rows.firstOrNull() ?: return null
        val columnCount = header.size
        if (columnCount <= MIN_TABLE_DELIMITERS) return null
        val oddRows = rows.drop(1).count { it.size != columnCount }
        return TableStructure(
            delimiter = delimiter,
            header = header.map { it.trim() },
            columnCount = columnCount,
            rowCount = rows.size,
            oddRows = oddRows,
        )
    }

    private fun commonDelimiter(lines: List<String>): Char? {
        val candidates = listOf(',', '\t', ';', '|')
        return candidates.maxByOrNull { delimiter ->
            lines.take(20).count { line -> line.contains(delimiter) }
        }?.takeIf { delimiter ->
            lines.take(20).count { line -> line.contains(delimiter) } >= MIN_TABLE_DELIMITERS
        }
    }

    private fun isStrictUtf8(bytes: ByteArray): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return runCatching { decoder.decode(ByteBuffer.wrap(bytes)); true }.getOrDefault(false)
    }

    private fun decode(bytes: ByteArray, charset: String): String = runCatching {
        String(bytes, Charset.forName(charset))
    }.getOrElse {
        String(bytes, Charsets.UTF_8)
    }

    /** 估算截断后剩余行数，供提示词与工具结果展示 */
    fun remainingLines(totalLines: Int, maxLines: Int = MAX_LINES): Int =
        (totalLines - maxLines).coerceAtLeast(0)

    /** 选取行段时的安全上界，避免一次请求读取过大 */
    fun clampRange(start: Int, end: Int, lineCount: Int): Pair<Int, Int> {
        val from = start.coerceIn(0, lineCount)
        val to = end.coerceIn(from, lineCount)
        return from to to
    }
}
