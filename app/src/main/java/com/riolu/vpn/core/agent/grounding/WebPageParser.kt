package com.riolu.vpn.core.agent.grounding

import com.riolu.vpn.core.agent.WebPageExtractor
import com.riolu.vpn.core.agent.WebSearchParser
import java.net.URI

/**
 * 无依赖 HTML 结构化解析。
 *
 * 提取标题、作者、发布时间、站点、标题层级、列表、表格、代码块、引用、JSON-LD
 * 与正文链接；正文可读文本沿用 [WebPageExtractor]。解析失败的字段保留空值，
 * 不臆造元数据。相对链接按 base URL 绝对化。
 */
object WebPageParser {

    private val ATTR_VALUE = Regex("""(?:href|content|src)\s*=\s*"([^"]*)"""")

    /** 解析 HTML 为结构化页面；[baseUrl] 用于相对链接绝对化 */
    fun parse(html: String, baseUrl: String, fetchedAtMs: Long = 0L): FetchedPage {
        if (html.isBlank()) {
            return FetchedPage(finalUrl = baseUrl, fetchedAtMs = fetchedAtMs)
        }
        return FetchedPage(
            finalUrl = baseUrl,
            canonicalUrl = metaContent(html, "canonical") ?: canonicalLink(html),
            title = extractTitle(html),
            author = metaContent(html, "author") ?: metaContent(html, "article:author").orEmpty(),
            published = metaContent(html, "article:published_time") ?: metaContent(html, "date").orEmpty(),
            site = metaContent(html, "og:site_name").orEmpty(),
            headings = extractHeadings(html),
            lists = extractLists(html),
            tables = extractTables(html),
            codeBlocks = extractCodeBlocks(html),
            quotes = extractQuotes(html),
            jsonLd = extractJsonLd(html),
            links = extractLinks(html, baseUrl),
            text = WebPageExtractor.readableText(html),
            fetchedAtMs = fetchedAtMs,
        )
    }

    private fun extractTitle(html: String): String {
        val match = Regex("<title\\b[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html) ?: return ""
        return clean(match.groupValues[1])
    }

    private fun canonicalLink(html: String): String {
        val match = Regex("<link\\b[^>]*rel\\s*=\\s*\"canonical\"[^>]*>", RegexOption.IGNORE_CASE).find(html)
            ?: return ""
        return ATTR_VALUE.find(match.value)?.groupValues?.get(1)?.let { absolute(it, null) }.orEmpty()
    }

    private fun metaContent(html: String, name: String): String? {
        val pattern = Regex(
            """<meta\b[^>]*(?:name|property)\s*=\s*"$name"[^>]*>""",
            RegexOption.IGNORE_CASE,
        )
        val tag = pattern.find(html) ?: return null
        val value = ATTR_VALUE.find(tag.value)?.groupValues?.get(1) ?: return null
        return value.ifBlank { null }?.let { clean(it) }
    }

    private fun extractHeadings(html: String): List<Heading> {
        val result = mutableListOf<Heading>()
        Regex("<h([1-6])\\b[^>]*>(.*?)</h\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html).forEach { match ->
                val level = match.groupValues[1].toIntOrNull() ?: 1
                val text = clean(match.groupValues[2])
                if (text.isNotBlank()) result += Heading(level, text)
            }
        return result
    }

    private fun extractLists(html: String): List<List<String>> {
        val lists = mutableListOf<List<String>>()
        Regex("<(ul|ol)\\b[^>]*>(.*?)</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html).forEach { listMatch ->
                val items = Regex("<li\\b[^>]*>(.*?)</li>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                    .findAll(listMatch.groupValues[2]).map { clean(it.groupValues[1]) }.filter { it.isNotBlank() }.toList()
                if (items.isNotEmpty()) lists += items
            }
        return lists
    }

    private fun extractTables(html: String): List<Table> {
        val tables = mutableListOf<Table>()
        Regex("<table\\b[^>]*>(.*?)</table>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html).forEach { tableMatch ->
                val rows = Regex("<tr\\b[^>]*>(.*?)</tr>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                    .findAll(tableMatch.groupValues[1]).map { rowMatch ->
                        Regex("<t[hd]\\b[^>]*>(.*?)</t[hd]>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                            .findAll(rowMatch.groupValues[1]).map { clean(it.groupValues[1]) }.toList()
                    }.filter { it.isNotEmpty() }.toList()
                if (rows.isNotEmpty()) tables += Table(rows)
            }
        return tables
    }

    private fun extractCodeBlocks(html: String): List<String> {
        val blocks = mutableListOf<String>()
        Regex("<pre\\b[^>]*>(.*?)</pre>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html).forEach { match ->
                val text = clean(match.groupValues[1])
                if (text.isNotBlank()) blocks += text
            }
        Regex("<code\\b[^>]*>(.*?)</code>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html).forEach { match ->
                val text = clean(match.groupValues[1])
                if (text.isNotBlank() && blocks.none { it.contains(text) }) blocks += text
            }
        return blocks
    }

    private fun extractQuotes(html: String): List<String> =
        Regex("<blockquote\\b[^>]*>(.*?)</blockquote>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html).map { clean(it.groupValues[1]) }.filter { it.isNotBlank() }.toList()

    private fun extractJsonLd(html: String): List<String> =
        Regex("<script\\b[^>]*type\\s*=\\s*\"application/ld\\+json\"[^>]*>(.*?)</script>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html).map { it.groupValues[1].trim() }.filter { it.isNotBlank() }.toList()

    private fun extractLinks(html: String, baseUrl: String): List<PageLink> {
        val links = mutableListOf<PageLink>()
        Regex("<a\\b[^>]*href\\s*=\\s*\"([^\"]*)\"[^>]*>(.*?)</a>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html).forEach { match ->
                val href = absolute(match.groupValues[1], baseUrl)
                val text = clean(match.groupValues[2])
                if (href.isNotBlank()) links += PageLink(href, text)
            }
        return links.distinctBy { it.href }
    }

    private fun absolute(href: String, baseUrl: String?): String {
        val trimmed = href.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        val base = baseUrl.orEmpty()
        if (base.isEmpty()) return trimmed
        return runCatching { URI(base).resolve(trimmed).toString() }.getOrDefault(trimmed)
    }

    private fun clean(value: String): String =
        WebSearchParser.decodeEntities(WebSearchParser.cleanText(value.replace(Regex("<[^>]+>"), " ")))
            .replace(Regex("\\s+"), " ").trim()
}
