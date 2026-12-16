package com.riolu.vpn.core.agent

import org.json.JSONObject

/** 一条网页搜索结果 */
data class WebSearchHit(
    val title: String,
    val url: String,
    val snippet: String,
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

    fun parseBingRss(xml: String, limit: Int): List<WebSearchHit> {
        val hits = mutableListOf<WebSearchHit>()
        ITEM.findAll(xml).forEach { match ->
            if (hits.size >= limit) return@forEach
            val block = match.groupValues[1]
            val title = cleanText(TITLE.find(block)?.groupValues?.get(1).orEmpty())
            val link = cleanText(LINK.find(block)?.groupValues?.get(1).orEmpty())
            val desc = cleanText(DESCRIPTION.find(block)?.groupValues?.get(1).orEmpty())
            if (title.isNotBlank() && link.startsWith("http")) {
                hits += WebSearchHit(title, link, desc.take(220))
            }
        }
        return hits
    }

    fun parseBingHtml(html: String, limit: Int): List<WebSearchHit> {
        val hits = mutableListOf<WebSearchHit>()
        val blocks = Regex("<li class=\"b_algo\".*?</li>", setOf(RegexOption.DOT_MATCHES_ALL))
            .findAll(html)
        for (block in blocks) {
            if (hits.size >= limit) break
            val body = block.value
            val anchor = Regex("<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(body) ?: continue
            val link = decodeEntities(anchor.groupValues[1])
            val title = cleanText(anchor.groupValues[2])
            val snippet = Regex("<p[^>]*>(.*?)</p>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(body)?.groupValues?.get(1)?.let { cleanText(it) }.orEmpty()
            if (title.isNotBlank() && link.startsWith("http")) {
                hits += WebSearchHit(title, link, snippet.take(220))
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
            val meta = buildList {
                add("★ " + formatStars(stars))
                if (language != null) add(language)
            }.joinToString(" · ")
            val snippet = "[$meta] " + desc
            hits += WebSearchHit(fullName, url, snippet.take(220))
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
                    snippet = desc.take(220),
                )
            }
        }
        return hits.distinctBy { it.url }
    }

    fun cleanText(value: String): String {
        val noTags = value
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return decodeEntities(noTags)
    }

    private fun decodeEntities(value: String): String {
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

    private fun decodeJsonString(value: String): String = runCatching {
        JSONObject("{\"v\":\"" + value + "\"}").optString("v")
    }.getOrDefault(value)

    fun formatStars(stars: Int): String = when {
        stars >= 1000 -> String.format(java.util.Locale.US, "%.1fk", stars / 1000.0)
        else -> stars.toString()
    }
}
