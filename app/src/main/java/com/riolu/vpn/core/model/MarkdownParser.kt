package com.riolu.vpn.core.model

/**
 * 聊天正文用到的轻量 Markdown 结构。
 *
 * 覆盖对话里常见的块：标题、段落、代码块、引用、列表、表格、分隔线与公式块；
 * 解析不依赖 Android 与 Compose，方便单测，也能在流式输出时对半截文本安全解析。
 */
sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class ListBlock(val ordered: Boolean, val items: List<String>) : MarkdownBlock
    data class Table(
        val headers: List<String>,
        val alignments: List<MarkdownAlign>,
        val rows: List<List<String>>,
    ) : MarkdownBlock
    data class Formula(val latex: String) : MarkdownBlock
    data object Divider : MarkdownBlock
}

enum class MarkdownAlign { Start, Center, End }

/** 行内片段：带粗体 / 斜体 / 删除线 / 行内代码标记的文字，或一段行内公式 */
sealed interface MarkdownInline {
    data class Text(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val strike: Boolean = false,
    ) : MarkdownInline

    data class Formula(val latex: String, val display: Boolean = false) : MarkdownInline
}

/**
 * Markdown 解析器。
 *
 * 块级解析按行扫描，未闭合的代码围栏、公式块会一直收到文末，
 * 这样流式输出到一半也能边收边显示；行内解析支持 **粗体**、*斜体*、***粗斜体***、
 * ~~删除线~~、`行内代码`、$...$ / $$...$$ / \(...\) 公式、常见 HTML 实体与反斜杠转义。
 */
object MarkdownParser {

    private val headingRegex = Regex("""^(#{1,6})\s+(.*)$""")
    private val bulletRegex = Regex("""^[-*+]\s+(.*)$""")
    private val orderedRegex = Regex("""^\d+[.)]\s+(.*)$""")
    private val tableSeparatorCell = Regex("""^:?-{3,}:?$""")
    private val entityRegex = Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+);""")
    private val brRegex = Regex("""(?i)<br\s*/?>""")

    fun parse(source: String): List<MarkdownBlock> {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = mutableListOf<MarkdownBlock>()
        var i = 0

        fun startsBlock(trimmed: String): Boolean =
            trimmed.startsWith("```") ||
                trimmed.startsWith("$$") ||
                trimmed.startsWith("\\[") ||
                headingRegex.matches(trimmed) ||
                trimmed.startsWith(">") ||
                bulletRegex.matches(trimmed) ||
                orderedRegex.matches(trimmed) ||
                trimmed == "---" ||
                trimmed == "***" ||
                trimmed == "___"

        fun tableAt(index: Int): Boolean {
            val header = lines.getOrNull(index)?.trim() ?: return false
            val separator = lines.getOrNull(index + 1)?.trim() ?: return false
            if (!header.contains('|') || !separator.contains('|')) return false
            val headerCells = splitTableRow(header)
            val separatorCells = splitTableRow(separator)
            if (headerCells.isEmpty() || separatorCells.size != headerCells.size) return false
            return separatorCells.all { tableSeparatorCell.matches(it.trim()) }
        }

        while (i < lines.size) {
            val raw = lines[i]
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                i++
                continue
            }
            when {
                trimmed.startsWith("```") -> {
                    val language = trimmed.removePrefix("```").trim()
                    i++
                    val code = StringBuilder()
                    while (i < lines.size && !lines[i].trim().startsWith("```")) {
                        if (code.isNotEmpty()) code.append('\n')
                        code.append(lines[i])
                        i++
                    }
                    if (i < lines.size) i++
                    blocks += MarkdownBlock.CodeBlock(language = language, code = code.toString())
                }

                trimmed.startsWith("$$") -> {
                    val rest = trimmed.removePrefix("$$")
                    val latex = StringBuilder()
                    if (rest.length >= 2 && rest.endsWith("$$")) {
                        latex.append(rest.dropLast(2).trim())
                        i++
                    } else {
                        if (rest.isNotBlank()) latex.append(rest.trim())
                        i++
                        while (i < lines.size) {
                            val closing = lines[i].trim()
                            if (closing.length >= 2 && closing.endsWith("$$")) {
                                val head = closing.dropLast(2).trim()
                                if (head.isNotEmpty()) {
                                    if (latex.isNotEmpty()) latex.append('\n')
                                    latex.append(head)
                                }
                                i++
                                break
                            }
                            if (latex.isNotEmpty()) latex.append('\n')
                            latex.append(lines[i])
                            i++
                        }
                    }
                    blocks += MarkdownBlock.Formula(latex.toString().trim())
                }

                trimmed.startsWith("\\[") -> {
                    val rest = trimmed.removePrefix("\\[")
                    val latex = StringBuilder()
                    val close = rest.indexOf("\\]")
                    if (close >= 0) {
                        latex.append(rest.substring(0, close).trim())
                        i++
                    } else {
                        if (rest.isNotBlank()) latex.append(rest.trim())
                        i++
                        while (i < lines.size) {
                            val line = lines[i].trim()
                            val end = line.indexOf("\\]")
                            if (end >= 0) {
                                val head = line.substring(0, end).trim()
                                if (head.isNotEmpty()) {
                                    if (latex.isNotEmpty()) latex.append('\n')
                                    latex.append(head)
                                }
                                i++
                                break
                            }
                            if (latex.isNotEmpty()) latex.append('\n')
                            latex.append(lines[i])
                            i++
                        }
                    }
                    blocks += MarkdownBlock.Formula(latex.toString().trim())
                }

                trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                    blocks += MarkdownBlock.Divider
                    i++
                }

                tableAt(i) -> {
                    val headers = splitTableRow(lines[i].trim())
                    val separator = splitTableRow(lines[i + 1].trim())
                    val alignments = separator.map { cell ->
                        val value = cell.trim()
                        when {
                            value.startsWith(":") && value.endsWith(":") -> MarkdownAlign.Center
                            value.endsWith(":") -> MarkdownAlign.End
                            else -> MarkdownAlign.Start
                        }
                    }
                    i += 2
                    val rows = mutableListOf<List<String>>()
                    while (i < lines.size) {
                        val rowTrimmed = lines[i].trim()
                        if (rowTrimmed.isEmpty() || !rowTrimmed.contains('|')) break
                        if (rowTrimmed.startsWith("```") || rowTrimmed.startsWith("$$") ||
                            rowTrimmed.startsWith("\\[") || rowTrimmed.startsWith(">") ||
                            headingRegex.matches(rowTrimmed)
                        ) break
                        val cells = splitTableRow(rowTrimmed)
                        val normalized = List(headers.size) { index -> cells.getOrElse(index) { "" } }
                        rows += normalized
                        i++
                    }
                    blocks += MarkdownBlock.Table(
                        headers = headers,
                        alignments = alignments,
                        rows = rows,
                    )
                }

                headingRegex.matches(trimmed) -> {
                    val match = headingRegex.matchEntire(trimmed)!!
                    val level = match.groupValues[1].length
                    val text = match.groupValues[2].trim().trimEnd('#').trim()
                    blocks += MarkdownBlock.Heading(level = level, text = text)
                    i++
                }

                trimmed.startsWith(">") -> {
                    val quote = StringBuilder()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        if (quote.isNotEmpty()) quote.append('\n')
                        quote.append(lines[i].trim().removePrefix(">").trimStart())
                        i++
                    }
                    blocks += MarkdownBlock.Quote(quote.toString())
                }

                bulletRegex.matches(trimmed) || orderedRegex.matches(trimmed) -> {
                    val ordered = orderedRegex.matches(trimmed)
                    val regex = if (ordered) orderedRegex else bulletRegex
                    val items = mutableListOf<String>()
                    while (i < lines.size) {
                        val item = lines[i].trim()
                        val match = regex.matchEntire(item) ?: break
                        items += match.groupValues[1].trim()
                        i++
                    }
                    blocks += MarkdownBlock.ListBlock(ordered = ordered, items = items)
                }

                else -> {
                    val paragraph = StringBuilder()
                    while (i < lines.size) {
                        val line = lines[i]
                        val lineTrimmed = line.trim()
                        if (lineTrimmed.isEmpty()) break
                        if (paragraph.isNotEmpty() && (startsBlock(lineTrimmed) || tableAt(i))) break
                        if (paragraph.isNotEmpty()) paragraph.append('\n')
                        paragraph.append(lineTrimmed)
                        i++
                    }
                    blocks += MarkdownBlock.Paragraph(paragraph.toString())
                }
            }
        }
        return blocks
    }

    /** 切分表格行：识别转义竖线、行内代码里的竖线，并去掉首尾外边框 */
    private fun splitTableRow(line: String): List<String> {
        val trimmed = line.trim()
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var inCode = false
        var escaped = false
        for (c in trimmed) {
            if (escaped) {
                current.append(c)
                escaped = false
                continue
            }
            when {
                c == '\\' -> {
                    current.append(c)
                    escaped = true
                }
                c == '`' -> {
                    inCode = !inCode
                    current.append(c)
                }
                c == '|' && !inCode -> {
                    cells += current.toString().trim()
                    current.clear()
                }
                else -> current.append(c)
            }
        }
        cells += current.toString().trim()
        if (cells.size > 1 && trimmed.startsWith("|") && cells.first().isEmpty()) {
            cells.removeAt(0)
        }
        if (cells.size > 1 && endsWithUnescapedPipe(trimmed) && cells.last().isEmpty()) {
            cells.removeAt(cells.lastIndex)
        }
        return cells
    }

    private fun endsWithUnescapedPipe(value: String): Boolean {
        if (!value.endsWith("|")) return false
        var backslashes = 0
        var index = value.length - 2
        while (index >= 0 && value[index] == '\\') {
            backslashes++
            index--
        }
        return backslashes % 2 == 0
    }

    fun parseInline(source: String): List<MarkdownInline> =
        parseInlineRange(source, bold = false, italic = false, strike = false)

    private fun parseInlineRange(
        source: String,
        bold: Boolean,
        italic: Boolean,
        strike: Boolean,
    ): List<MarkdownInline> {
        val out = mutableListOf<MarkdownInline>()
        val plain = StringBuilder()

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                out += MarkdownInline.Text(
                    text = decodeEntities(plain.toString()),
                    bold = bold,
                    italic = italic,
                    strike = strike,
                )
                plain.clear()
            }
        }

        fun appendFormula(latex: String, display: Boolean) {
            flushPlain()
            out += MarkdownInline.Formula(latex.trim(), display = display)
        }

        var i = 0
        while (i < source.length) {
            val c = source[i]
            when {
                c == '`' -> {
                    val end = source.indexOf('`', i + 1)
                    if (end > i + 1) {
                        flushPlain()
                        out += MarkdownInline.Text(
                            text = source.substring(i + 1, end),
                            bold = bold,
                            italic = italic,
                            code = true,
                            strike = strike,
                        )
                        i = end + 1
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                source.startsWith("$$", i) -> {
                    val end = source.indexOf("$$", i + 2)
                    val latex = if (end > i + 2) source.substring(i + 2, end).trim() else ""
                    if (latex.isNotEmpty()) {
                        appendFormula(latex, display = true)
                        i = end + 2
                    } else {
                        plain.append("$$")
                        i += 2
                    }
                }

                source.startsWith("\\(", i) -> {
                    val end = source.indexOf("\\)", i + 2)
                    val latex = if (end > i + 2) source.substring(i + 2, end).trim() else ""
                    if (latex.isNotEmpty()) {
                        appendFormula(latex, display = false)
                        i = end + 2
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                source.startsWith("\\[", i) -> {
                    val end = source.indexOf("\\]", i + 2)
                    val latex = if (end > i + 2) source.substring(i + 2, end).trim() else ""
                    if (latex.isNotEmpty()) {
                        appendFormula(latex, display = true)
                        i = end + 2
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                c == '$' -> {
                    var end = -1
                    var j = i + 1
                    while (j < source.length) {
                        if (source[j] == '\n') break
                        if (source[j] == '$' && source[j - 1] != '\\') {
                            end = j
                            break
                        }
                        j++
                    }
                    val openingOk = i + 1 < source.length && !source[i + 1].isWhitespace()
                    val closingOk = end > i + 1 && !source[end - 1].isWhitespace()
                    val latex = if (end > i + 1) source.substring(i + 1, end).trim() else ""
                    if (latex.isNotEmpty() && openingOk && closingOk) {
                        appendFormula(latex, display = false)
                        i = end + 1
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                (source.startsWith("***", i) || source.startsWith("___", i)) -> {
                    val marker = source.substring(i, i + 3)
                    val allowed = marker == "***" ||
                        (i == 0 || !source[i - 1].isLetterOrDigit())
                    val end = if (allowed) source.indexOf(marker, i + 3) else -1
                    if (end > i + 3) {
                        flushPlain()
                        out += parseInlineRange(
                            source.substring(i + 3, end),
                            bold = true,
                            italic = true,
                            strike = strike,
                        )
                        i = end + 3
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                source.startsWith("**", i) || source.startsWith("__", i) -> {
                    val marker = source.substring(i, i + 2)
                    val allowed = marker == "**" ||
                        (i == 0 || !source[i - 1].isLetterOrDigit())
                    val end = if (allowed) source.indexOf(marker, i + 2) else -1
                    if (end > i + 2) {
                        flushPlain()
                        out += parseInlineRange(
                            source.substring(i + 2, end),
                            bold = true,
                            italic = italic,
                            strike = strike,
                        )
                        i = end + 2
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                c == '*' -> {
                    val end = source.indexOf('*', i + 1)
                    val single = end > i + 1 && source.getOrNull(end + 1) != '*'
                    if (single) {
                        flushPlain()
                        out += parseInlineRange(
                            source.substring(i + 1, end),
                            bold = bold,
                            italic = true,
                            strike = strike,
                        )
                        i = end + 1
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                c == '_' && (i == 0 || !source[i - 1].isLetterOrDigit()) &&
                    i + 1 < source.length && source[i + 1].isLetter() -> {
                    val end = source.indexOf('_', i + 1)
                    if (end > i + 1) {
                        flushPlain()
                        out += parseInlineRange(
                            source.substring(i + 1, end),
                            bold = bold,
                            italic = true,
                            strike = strike,
                        )
                        i = end + 1
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                source.startsWith("~~", i) -> {
                    val end = source.indexOf("~~", i + 2)
                    if (end > i + 2) {
                        flushPlain()
                        out += parseInlineRange(
                            source.substring(i + 2, end),
                            bold = bold,
                            italic = italic,
                            strike = true,
                        )
                        i = end + 2
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                c == '\\' && i + 1 < source.length -> {
                    val next = source[i + 1]
                    if (next in "\\`*_{}[]()#+-.!$|>~") {
                        plain.append(next)
                        i += 2
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                else -> {
                    plain.append(c)
                    i++
                }
            }
        }
        flushPlain()
        return out
    }

    /** 解码模型输出里常见的 HTML 实体与换行标签，避免表格/正文里露出 &lt; &amp; 之类源码 */
    private fun decodeEntities(value: String): String {
        if (value.indexOf('&') < 0 && value.indexOf('<') < 0) return value
        val withBreaks = brRegex.replace(value, "\n")
        return entityRegex.replace(withBreaks) { match ->
            val token = match.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) ->
                    token.drop(2).toIntOrNull(16)?.let { codePointToString(it) } ?: match.value
                token.startsWith("#") ->
                    token.drop(1).toIntOrNull()?.let { codePointToString(it) } ?: match.value
                else -> when (token.lowercase()) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "nbsp" -> "\u00A0"
                    "times" -> "×"
                    "divide" -> "÷"
                    "plusmn" -> "±"
                    "le" -> "≤"
                    "ge" -> "≥"
                    "ne" -> "≠"
                    "infin" -> "∞"
                    "sum" -> "∑"
                    "prod" -> "∏"
                    "radic" -> "√"
                    "rarr" -> "→"
                    "larr" -> "←"
                    "harr" -> "↔"
                    else -> match.value
                }
            }
        }
    }

    private fun codePointToString(codePoint: Int): String? =
        if (Character.isValidCodePoint(codePoint)) {
            String(Character.toChars(codePoint))
        } else {
            null
        }
}
