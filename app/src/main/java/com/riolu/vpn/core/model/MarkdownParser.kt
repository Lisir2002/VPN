package com.riolu.vpn.core.model

/**
 * 聊天正文用到的轻量 Markdown 结构。
 *
 * 只覆盖对话里常见的几种块：标题、段落、代码块、引用、列表、分隔线与公式块；
 * 解析不依赖 Android 与 Compose，方便单测，也能在流式输出时对半截文本安全解析。
 */
sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class ListBlock(val ordered: Boolean, val items: List<String>) : MarkdownBlock
    data class Formula(val latex: String) : MarkdownBlock
    data object Divider : MarkdownBlock
}

/** 行内片段：带粗体 / 斜体 / 行内代码标记的文字，或一段行内公式 */
sealed interface MarkdownInline {
    data class Text(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
    ) : MarkdownInline

    data class Formula(val latex: String) : MarkdownInline
}

/**
 * Markdown 解析器。
 *
 * 块级解析按行扫描，未闭合的代码围栏、公式块会一直收到文末，
 * 这样流式输出到一半也能边收边显示；行内解析支持 **粗体**、*斜体*、`行内代码`、
 * 行内公式 $...$ 与反斜杠转义。
 */
object MarkdownParser {

    private val headingRegex = Regex("""^(#{1,6})\s+(.*)$""")
    private val bulletRegex = Regex("""^[-*+]\s+(.*)$""")
    private val orderedRegex = Regex("""^\d+[.)]\s+(.*)$""")

    fun parse(source: String): List<MarkdownBlock> {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = mutableListOf<MarkdownBlock>()
        var i = 0

        fun startsBlock(trimmed: String): Boolean =
            trimmed.startsWith("```") ||
                trimmed.startsWith("$$") ||
                headingRegex.matches(trimmed) ||
                trimmed.startsWith(">") ||
                bulletRegex.matches(trimmed) ||
                orderedRegex.matches(trimmed) ||
                trimmed == "---" ||
                trimmed == "***" ||
                trimmed == "___"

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
                    var rest = trimmed.removePrefix("$$")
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

                trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                    blocks += MarkdownBlock.Divider
                    i++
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
                        if (paragraph.isNotEmpty() && startsBlock(lineTrimmed)) break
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

    fun parseInline(source: String): List<MarkdownInline> = parseInlineRange(source, bold = false, italic = false)

    private fun parseInlineRange(source: String, bold: Boolean, italic: Boolean): List<MarkdownInline> {
        val out = mutableListOf<MarkdownInline>()
        val plain = StringBuilder()

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                out += MarkdownInline.Text(plain.toString(), bold = bold, italic = italic)
                plain.clear()
            }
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
                        )
                        i = end + 1
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                c == '$' && !source.startsWith("$$", i) -> {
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
                    val latex = if (end > i + 1) source.substring(i + 1, end).trim() else ""
                    if (latex.isNotEmpty()) {
                        flushPlain()
                        out += MarkdownInline.Formula(latex)
                        i = end + 1
                    } else {
                        plain.append(c)
                        i++
                    }
                }

                source.startsWith("**", i) || source.startsWith("__", i) -> {
                    val marker = source.substring(i, i + 2)
                    val end = source.indexOf(marker, i + 2)
                    if (end > i + 2) {
                        flushPlain()
                        out += parseInlineRange(source.substring(i + 2, end), bold = true, italic = italic)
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
                        out += parseInlineRange(source.substring(i + 1, end), bold = bold, italic = true)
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
                        out += parseInlineRange(source.substring(i + 1, end), bold = bold, italic = true)
                        i = end + 1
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
}
