package com.riolu.vpn.core.agent

/**
 * 从网页 HTML 中提取与查询相关的正文段落。
 *
 * 在本地完成脚本/样式/导航清理和段落相关性选择，只把少量正文交给模型，
 * 避免整页 HTML 占用上下文。
 */
object WebPageExtractor {

    private val DROP_BLOCKS = listOf(
        "script", "style", "noscript", "svg", "template", "nav", "header", "footer", "form", "iframe",
    )

    fun extract(html: String, query: String, maxPassages: Int = 2, maxChars: Int = 700): String {
        if (html.isBlank()) return ""
        var text = html.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), " ")
        for (tag in DROP_BLOCKS) {
            text = text.replace(
                Regex("<$tag\\b[^>]*>.*?</$tag\\s*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
                "\n",
            )
        }
        text = text
            .replace(Regex("</?(p|div|section|article|li|ul|ol|h[1-6]|tr|td|th|br|blockquote|pre)\\b[^>]*>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), " ")
        text = WebSearchParser.decodeEntities(text)

        val candidates = mutableListOf<String>()
        text.lineSequence().forEach { line ->
            val cleaned = line.replace(Regex("[\\t\\x0B\\f\\r ]+"), " ").trim()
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
