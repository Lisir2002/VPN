package com.riolu.vpn.core.agent

import java.net.URI

/** 网页搜索结果卡片使用的单条结果 */
data class WebSearchCard(
    val index: Int,
    val title: String,
    val url: String,
    val domain: String,
    val source: String,
    val published: String,
    val snippet: String,
    val excerpt: String = "",
)

/** 把网页搜索工具的文本输出拆成摘要与可点击卡片 */
data class WebSearchCards(
    val summary: String,
    val items: List<WebSearchCard>,
)

/**
 * 解析 web_search / search_and_fetch 返回的编号结果文本。
 *
 * 结果格式由 AgentToolHost.formatHitsBody 统一生成，各搜索来源格式一致；
 * 这里只提取能安全打开的结果，无法解析时返回 null，由界面回退为原始文本。
 */
object WebSearchResultParser {

    private const val URL_SCHEME_HTTP = "http://"
    private const val URL_SCHEME_HTTPS = "https://"
    private val MARKER = Regex("(?m)^\\[(\\d+)]\\s*")
    private val CHINESE_DATE = Regex("(\\d{1,2})\\s+(\\d{1,2})月\\s+(\\d{4})")

    fun parse(raw: String): WebSearchCards? {
        if (raw.isBlank()) return null
        val text = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
        val markers = MARKER.findAll(text).toList()
        if (markers.isEmpty()) return null
        val summary = summarize(text.substring(0, markers.first().range.first))
        val items = markers.mapIndexedNotNull { position, marker ->
            val start = marker.range.last + 1
            val end = markers.getOrNull(position + 1)?.range?.first ?: text.length
            val number = marker.groupValues[1].toIntOrNull() ?: (position + 1)
            parseBlock(number, text.substring(start, end).trim())
        }
        if (items.isEmpty()) return null
        return WebSearchCards(summary = summary, items = items)
    }

    private fun summarize(prefix: String): String {
        val lines = prefix.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "搜索并读取正文：" && it != "搜索并读取正文:" }
        return lines.joinToString(" ")
            .trim()
            .trimEnd('：', ':')
    }

    private fun parseBlock(index: Int, block: String): WebSearchCard? {
        val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val title = lines.first()
        var url = ""
        var source = ""
        var domain = ""
        var published = ""
        val snippet = StringBuilder()
        val excerpt = StringBuilder()
        lines.drop(1).forEach { line ->
            when {
                url.isEmpty() && (line.startsWith(URL_SCHEME_HTTP) || line.startsWith(URL_SCHEME_HTTPS)) -> {
                    url = line.substringBefore(' ').trim()
                }

                line.contains("来源 ") || line.contains(" · 域名 ") -> {
                    line.split(" · ").forEach { part ->
                        val item = part.trim()
                        when {
                            item.startsWith("来源 ") -> source = item.removePrefix("来源 ").trim()
                            item.startsWith("域名 ") -> domain = item.removePrefix("域名 ").trim()
                            item.startsWith("时间 ") -> published = item.removePrefix("时间 ").trim()
                        }
                    }
                }

                line.startsWith("正文摘录:") || line.startsWith("正文摘录：") -> {
                    val value = line.substringAfter(':', "").ifEmpty { line.substringAfter('：', "") }.trim()
                    if (value.isNotEmpty()) {
                        if (excerpt.isNotEmpty()) excerpt.append(' ')
                        excerpt.append(value)
                    }
                }

                else -> {
                    if (snippet.isNotEmpty()) snippet.append(' ')
                    snippet.append(line)
                }
            }
        }
        if (url.isEmpty() || !isWebUrl(url)) return null
        val host = domain.ifEmpty { hostOf(url) }
        return WebSearchCard(
            index = index,
            title = title.ifEmpty { host.ifEmpty { url } },
            url = url,
            domain = host,
            source = sourceLabel(source),
            published = normalizeDate(published),
            snippet = snippet.toString().trim(),
            excerpt = excerpt.toString().trim(),
        )
    }

    private fun isWebUrl(url: String): Boolean {
        if (!url.startsWith(URL_SCHEME_HTTP) && !url.startsWith(URL_SCHEME_HTTPS)) return false
        return runCatching { URI(url).host }.getOrNull()?.isNotBlank() == true
    }

    private fun hostOf(url: String): String =
        runCatching { URI(url).host }.getOrNull().orEmpty().removePrefix("www.")

    private fun sourceLabel(source: String): String = when (source.lowercase()) {
        "bing", "必应" -> "必应"
        "github" -> "GitHub"
        "douyin", "抖音" -> "抖音"
        else -> source
    }

    private fun normalizeDate(raw: String): String {
        if (raw.isBlank()) return ""
        val match = CHINESE_DATE.find(raw)
        if (match != null) {
            val day = match.groupValues[1].padStart(2, '0')
            val month = match.groupValues[2].padStart(2, '0')
            val year = match.groupValues[3]
            return "$year-$month-$day"
        }
        return raw.take(24)
    }
}
