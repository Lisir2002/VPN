package com.riolu.vpn.core.agent

/**
 * 从网页 HTML 中提取可读正文与查询相关段落。
 *
 * 在本地完成脚本/样式/导航清理、段落整理和相关性选择，只把少量正文交给模型，
 * 避免整页 HTML 占用上下文。
 */
object WebPageExtractor {

    private val DROP_BLOCKS = listOf(
        "script", "style", "noscript", "svg", "template", "nav", "header", "footer", "form", "iframe", "aside",
    )

    private const val MAX_READABLE_CHARS = 60_000

    /** 把 HTML 转成保留标题与段落结构的纯文本 */
    fun readableText(html: String): String {
        if (html.isBlank()) return ""
        var text = html.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), " ")
        for (tag in DROP_BLOCKS) {
            text = text.replace(
                Regex("<$tag\\b[^>]*>.*?</$tag\\s*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
                "\n",
            )
        }
        text = Regex("<h([1-6])\\b[^>]*>", RegexOption.IGNORE_CASE).replace(text) { match ->
            "\n\n" + "#".repeat(match.groupValues[1].toIntOrNull()?.coerceIn(1, 6) ?: 1) + " "
        }
        text = Regex("</h[1-6]\\s*>", RegexOption.IGNORE_CASE).replace(text, "\n\n")
        text = Regex("<li\\b[^>]*>", RegexOption.IGNORE_CASE).replace(text, "\n- ")
        text = text
            .replace(
                Regex("</?(p|div|section|article|ul|ol|tr|td|th|br|blockquote|pre|table|main)\\b[^>]*>", RegexOption.IGNORE_CASE),
                "\n",
            )
            .replace(Regex("<[^>]+>"), " ")
        text = WebSearchParser.decodeEntities(text)

        val lines = mutableListOf<String>()
        for (rawLine in text.lineSequence()) {
            val cleaned = rawLine.replace(Regex("[\\t\\x0B\\f\\r ]+"), " ").trim()
            if (cleaned.isEmpty()) {
                if (lines.isNotEmpty() && lines.last().isNotEmpty()) lines += ""
            } else {
                lines += cleaned
            }
        }
        while (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.lastIndex)
        return lines.joinToString("\n").take(MAX_READABLE_CHARS).trim()
    }

    /** 从网页中挑选与查询最相关的若干段落，压缩到指定字符数内 */
    fun extract(html: String, query: String, maxPassages: Int = 2, maxChars: Int = 700): String {
        val text = readableText(html)
        if (text.isBlank()) return ""
        val candidates = mutableListOf<String>()
        text.lineSequence().forEach { line ->
            val cleaned = line.trim().removePrefix("- ").trim()
            if (cleaned.startsWith("#")) {
                val heading = cleaned.trimStart('#').trim()
                if (heading.length >= 4) candidates += heading
                return@forEach
            }
            if (cleaned.length < 12) return@forEach
            if (cleaned.length <= 260) {
                candidates += cleaned
            } else {
                cleaned.split(Regex("(?<=[。！？!?；;])|\\.\\s+"))
                    .map { it.trim() }
                    .filter { it.length >= 12 }
                    .forEach { candidates += it }
            }
        }
        val unique = candidates.distinctBy { it.take(80) }
        if (unique.isEmpty()) return ""

        val terms = WebSearchOptimizer.queryTerms(query)
        val scored = unique.map { passage ->
            val lower = passage.lowercase()
            val hits = terms.count { lower.contains(it) }
            passage to hits
        }
        val matched = scored.filter { it.second > 0 }.sortedByDescending { it.second }
        val chosen = (matched + scored.filter { it.second == 0 }).map { it.first }
            .distinct()
            .take(maxPassages.coerceAtLeast(1))

        val result = StringBuilder()
        for (passage in chosen) {
            val addition = if (result.isEmpty()) passage else " … " + passage
            if (result.length + addition.length > maxChars) {
                val remaining = maxChars - result.length
                if (remaining > 40) result.append(if (result.isEmpty()) "" else " … ").append(passage.take(remaining - 4))
                break
            }
            result.append(addition)
        }
        return result.toString().trim()
    }
}
