package com.riolu.vpn.core.agent

import org.json.JSONObject
import java.net.URI
import java.util.Base64

/** 一条网页搜索结果 */
data class WebSearchHit(
    val title: String,
    val url: String,
    val snippet: String,
    val source: String = "",
    val published: String = "",
    val score: Double = 0.0,
)

/**
 * 把各搜索来源的原始响应整理成统一的结果列表。
 *
 * 必应优先解析 RSS，没有结果时再退回解析 HTML 结果页；GitHub 解析仓库搜索 JSON；
 * 抖音网页端返回的是混淆脚本时解析为空，由调用方决定是否用站内检索兜底。
 */
object WebSearchParser {

    private val ITEM = Regex("<item>(.*?)</item>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val TITLE = Regex("<title>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val LINK = Regex("<link>(.*?)</link>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val DESCRIPTION = Regex("<description>(.*?)</description>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val PUB_DATE = Regex("<pubDate>(.*?)</pubDate>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    fun parseBingRss(xml: String, limit: Int, source: String = "bing"): List<WebSearchHit> {
        val hits = mutableListOf<WebSearchHit>()
        ITEM.findAll(xml).forEach { match ->
            if (hits.size >= limit) return@forEach
            val block = match.groupValues[1]
            val title = cleanText(TITLE.find(block)?.groupValues?.get(1).orEmpty())
            val rawLink = cleanText(LINK.find(block)?.groupValues?.get(1).orEmpty())
            val link = unwrapBingRedirect(rawLink)
            val desc = cleanText(DESCRIPTION.find(block)?.groupValues?.get(1).orEmpty())
            val published = cleanText(PUB_DATE.find(block)?.groupValues?.get(1).orEmpty())
            if (title.isNotBlank() && link.startsWith("http")) {
                hits += WebSearchHit(title, link, desc.take(360), source = source, published = published.take(40))
            }
        }
        return hits
    }

    fun parseBingHtml(html: String, limit: Int, source: String = "bing"): List<WebSearchHit> {
        val hits = mutableListOf<WebSearchHit>()
        val blocks = Regex("<li class=\"b_algo\".*?</li>", setOf(RegexOption.DOT_MATCHES_ALL))
            .findAll(html)
        for (block in blocks) {
            if (hits.size >= limit) break
            val body = block.value
            val anchor = Regex("<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(body) ?: continue
            val link = unwrapBingRedirect(decodeEntities(anchor.groupValues[1]))
            val title = cleanText(anchor.groupValues[2])
            val snippet = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(body)?.groupValues?.get(1)?.let { cleanText(it) }.orEmpty()
            if (title.isNotBlank() && link.startsWith("http")) {
                hits += WebSearchHit(title, link, snippet.take(360), source = source)
            }
        }
        return hits
    }

    fun parseGitHub(json: String, limit: Int): List<WebSearchHit> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val items = root.optJSONArray("items") ?: return emptyList()
        val hits = mutableListOf<WebSearchHit>()
        for (index in 0 until items.length()) {
            if (hits.size >= limit) break
            val item = items.optJSONObject(index) ?: continue
            val fullName = item.optString("full_name").ifBlank { item.optString("name") }
            val url = item.optString("html_url")
            if (fullName.isBlank() || !url.startsWith("http")) continue
            val stars = item.optInt("stargazers_count", 0)
            val language = item.optString("language").takeIf { it.isNotBlank() && it != "null" }
            val desc = item.optString("description").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            val updated = item.optString("updated_at").take(10)
            val meta = buildList {
                add("★ " + formatStars(stars))
                if (language != null) add(language)
            }.joinToString(" · ")
            val snippet = "[$meta] " + desc
            hits += WebSearchHit(
                title = fullName,
                url = url,
                snippet = snippet.take(360),
                source = "github",
                published = updated,
            )
        }
        return hits
    }

    /** 抖音网页返回数据时，尝试从内嵌 JSON 中抽取视频描述和链接 */
    fun parseDouyinHtml(html: String, limit: Int): List<WebSearchHit> {
        if (html.isBlank() || html.contains("\$_jsvmprt")) return emptyList()
        val hits = mutableListOf<WebSearchHit>()
        val pattern = Regex("\"aweme_id\"\\s*:\\s*\"(\\d+)\"[\\s\\S]{0,600}?\"desc\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        pattern.findAll(html).forEach { match ->
            if (hits.size >= limit) return@forEach
            val id = match.groupValues[1]
            val desc = decodeJsonString(match.groupValues[2])
            if (desc.isNotBlank()) {
                hits += WebSearchHit(
                    title = desc.take(60),
                    url = "https://www.douyin.com/video/" + id,
                    snippet = desc.take(360),
                    source = "douyin",
                )
            }
        }
        return hits.distinctBy { it.url }
    }

    /** 解析 SearXNG 的 JSON 搜索结果 */
    fun parseSearxngJson(json: String, limit: Int): List<WebSearchHit> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val items = root.optJSONArray("results") ?: return emptyList()
        val hits = mutableListOf<WebSearchHit>()
        for (index in 0 until items.length()) {
            if (hits.size >= limit) break
            val item = items.optJSONObject(index) ?: continue
            val title = cleanText(item.optString("title"))
            val url = item.optString("url").trim()
            if (title.isBlank() || !url.startsWith("http")) continue
            val snippet = cleanText(item.optString("content").ifBlank { item.optString("snippet") })
            val published = item.optString("publishedDate").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            val engine = item.optString("engine").takeIf { it.isNotBlank() && it != "null" }
            hits += WebSearchHit(
                title = title,
                url = url,
                snippet = snippet.take(360),
                source = engine?.let { "searxng/$it" } ?: "searxng",
                published = published.take(40),
            )
        }
        return hits
    }

    /** 解析 Tavily 的 JSON 搜索结果 */
    fun parseTavilyJson(json: String, limit: Int): List<WebSearchHit> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val items = root.optJSONArray("results") ?: return emptyList()
        val hits = mutableListOf<WebSearchHit>()
        for (index in 0 until items.length()) {
            if (hits.size >= limit) break
            val item = items.optJSONObject(index) ?: continue
            val title = cleanText(item.optString("title"))
            val url = item.optString("url").trim()
            if (title.isBlank() || !url.startsWith("http")) continue
            val snippet = cleanText(item.optString("content"))
            val published = item.optString("published_date").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            hits += WebSearchHit(
                title = title,
                url = url,
                snippet = snippet.take(360),
                source = "tavily",
                published = published.take(40),
            )
        }
        return hits
    }

    /** 解析博查 Web Search API 的 JSON 搜索结果 */
    fun parseBochaJson(json: String, limit: Int): List<WebSearchHit> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val data = root.optJSONObject("data") ?: root
        val pages = data.optJSONObject("webPages") ?: root.optJSONObject("webPages") ?: return emptyList()
        val items = pages.optJSONArray("value") ?: return emptyList()
        val hits = mutableListOf<WebSearchHit>()
        for (index in 0 until items.length()) {
            if (hits.size >= limit) break
            val item = items.optJSONObject(index) ?: continue
            val title = cleanText(item.optString("name").ifBlank { item.optString("title") })
            val url = item.optString("url").trim()
            if (title.isBlank() || !url.startsWith("http")) continue
            val rawSnippet = item.optString("summary").takeIf { it.isNotBlank() && it != "null" }
                ?: item.optString("snippet")
            val snippet = cleanText(rawSnippet)
            val published = item.optString("datePublished").ifBlank { item.optString("dateLastCrawled") }
                .takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            val site = item.optString("siteName").takeIf { it.isNotBlank() && it != "null" }
            hits += WebSearchHit(
                title = title,
                url = url,
                snippet = (if (site != null) "[$site] " else "") + snippet,
                source = "bocha",
                published = published.take(40),
            )
        }
        return hits
    }

    /** 去掉 HTML 标签并解码实体的通用文本清洗 */
    fun cleanText(value: String): String {
        val noTags = value
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return decodeEntities(noTags)
    }

    /** 解码常见 HTML 实体与数字实体 */
    fun decodeEntities(value: String): String {
        var text = value
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
        val numeric = Regex("&#(x?)([0-9a-fA-F]+);")
        text = numeric.replace(text) { match ->
            val radix = if (match.groupValues[1].isNotEmpty()) 16 else 10
            val code = match.groupValues[2].toIntOrNull(radix)
            if (code != null && code > 0) String(Character.toChars(code)) else match.value
        }
        return text
    }

    /** 必应 HTML 结果常经过 bing.com/ck/a 跳转，尽量还原真实目标地址 */
    fun unwrapBingRedirect(raw: String): String {
        val trimmed = raw.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val host = uri.host?.lowercase().orEmpty()
        if (!host.endsWith("bing.com")) return trimmed
        val param = uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("u=a1") }?.substring(4)
            ?: return trimmed
        val decoded = runCatching {
            val padded = param + "=".repeat((4 - param.length % 4) % 4)
            String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
        }.getOrNull() ?: return trimmed
        return if (decoded.startsWith("http://") || decoded.startsWith("https://")) decoded else trimmed
    }

    private fun decodeJsonString(value: String): String = runCatching {
        JSONObject("{\"v\":\"" + value + "\"}").optString("v")
    }.getOrDefault(value)

    fun formatStars(stars: Int): String = when {
        stars >= 1000 -> String.format(java.util.Locale.US, "%.1fk", stars / 1000.0)
        else -> stars.toString()
    }
}
