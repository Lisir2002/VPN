package com.riolu.vpn.core.agent

import org.json.JSONArray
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

/** GitHub 仓库搜索结果页：区分「已解析但确实没有结果」和「解析失败/接口报错」 */
data class GitHubSearchPage(
    val hits: List<WebSearchHit> = emptyList(),
    val totalCount: Int = 0,
    val error: String = "",
    val parsed: Boolean = false,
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

    fun parseGitHub(json: String, limit: Int): List<WebSearchHit> = parseGitHubPage(json, limit).hits

    /** 解析 GitHub REST API 仓库搜索响应，保留错误说明用于排查或回退 */
    fun parseGitHubPage(json: String, limit: Int): GitHubSearchPage {
        val root = runCatching { JSONObject(json) }.getOrNull()
            ?: return GitHubSearchPage(error = "GitHub API 返回的不是有效 JSON", parsed = false)
        val items = root.optJSONArray("items")
        val message = root.optString("message").trim()
            .takeIf { it.isNotEmpty() && it != "null" }
            .orEmpty()
        if (items == null) {
            return GitHubSearchPage(
                totalCount = 0,
                error = message.ifEmpty { "GitHub API 响应缺少 items 字段" },
                parsed = false,
            )
        }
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
            val snippet = "[${githubMeta(stars, language)}] $desc"
            hits += WebSearchHit(
                title = fullName,
                url = url,
                snippet = snippet.take(360),
                source = "github",
                published = updated,
            )
        }
        return GitHubSearchPage(
            hits = hits,
            totalCount = root.optInt("total_count", hits.size),
            error = message,
            parsed = true,
        )
    }

    /**
     * 解析 GitHub 网页搜索页面内嵌的 SSR JSON。
     *
     * 网页搜索不受未认证 REST API 每分钟 10 次的搜索限额影响；
     * 返回 parsed=true 表示页面结构正常，hits 为空就是确实没有匹配结果。
     */
    fun parseGitHubHtmlPage(html: String, limit: Int): GitHubSearchPage {
        if (html.isBlank()) return GitHubSearchPage(error = "GitHub 网页搜索返回空内容", parsed = false)
        val script = Regex(
            "<script[^>]*data-target=\"react-app\\.embeddedData\"[^>]*>(.*?)</script>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)?.groupValues?.getOrNull(1)
            ?: return GitHubSearchPage(error = "GitHub 网页搜索没有返回内嵌结果数据（可能触发访问限制或页面改版）", parsed = false)
        val root = runCatching { JSONObject(script) }.getOrNull()
            ?: return GitHubSearchPage(error = "GitHub 网页搜索内嵌数据解析失败", parsed = false)
        val route = root.optJSONObject("payload")?.optJSONObject("blackbirdSearchRoute")
            ?: return GitHubSearchPage(error = "GitHub 网页搜索响应缺少结果结构", parsed = false)
        val errorText = runCatching {
            val errors = route.optJSONArray("errors") ?: return@runCatching ""
            (0 until errors.length()).mapNotNull { index ->
                val item = errors.opt(index)
                when (item) {
                    is String -> item.trim().takeIf { it.isNotEmpty() }
                    is JSONObject -> item.optString("message").trim().takeIf { it.isNotEmpty() }
                    else -> null
                }
            }.joinToString("；")
        }.getOrDefault("")
        val results = route.optJSONArray("results") ?: JSONArray()
        val hits = mutableListOf<WebSearchHit>()
        for (index in 0 until results.length()) {
            if (hits.size >= limit) break
            val item = results.optJSONObject(index) ?: continue
            val repo = item.optJSONObject("repo")?.optJSONObject("repository")
            val hlName = cleanHighlight(item.optString("hl_name"))
            val owner = repo?.optString("owner_login").orEmpty().ifBlank { hlName.substringBefore('/', "") }
            val name = repo?.optString("name").orEmpty().ifBlank { hlName.substringAfter('/', hlName) }
            val fullName = if (owner.isNotBlank() && name.isNotBlank()) "$owner/$name" else hlName
            if (fullName.isBlank()) continue
            val stars = item.optInt("followers", 0)
            val language = item.optString("language").takeIf { it.isNotBlank() && it != "null" }
            val desc = cleanHighlight(item.optString("hl_trunc_description"))
                .takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            val updated = repo?.optString("updated_at").orEmpty().take(10)
            val snippet = "[${githubMeta(stars, language)}] $desc"
            hits += WebSearchHit(
                title = fullName,
                url = "https://github.com/$fullName",
                snippet = snippet.take(360),
                source = "github",
                published = updated,
            )
        }
        return GitHubSearchPage(
            hits = hits,
            totalCount = route.optInt("result_count", hits.size),
            error = errorText,
            parsed = true,
        )
    }

    /** GitHub 高亮标签会把中文词拆成多个 <em>，直接去标签避免字与字之间被插入空格 */
    private fun cleanHighlight(value: String): String =
        cleanText(value.replace(Regex("</?em>", RegexOption.IGNORE_CASE), ""))

    private fun githubMeta(stars: Int, language: String?): String = buildList {
        add("★ " + formatStars(stars))
        if (language != null) add(language)
    }.joinToString(" · ")

    /**
     * 解析抖音移动端搜索页（so.douyin.com/s）的 SSR 数据。
     *
     * 页面脚本里会写入一段 `let data = {"business_data":[...]}`，视频卡片在
     * `aweme_info` / `aweme_list`，外部网页结果在 `raw_data.display.display`；
     * 这里按大括号配对逐段尝试解析，避免被脚本里的转义字符串或其他同名变量干扰。
     */
    fun parseDouyinMobileHtml(html: String, limit: Int): List<WebSearchHit> {
        if (html.isBlank() || limit <= 0) return emptyList()
        val root = extractDouyinBusinessData(html) ?: return emptyList()
        val business = root.optJSONArray("business_data") ?: return emptyList()
        val hits = mutableListOf<WebSearchHit>()
        val seen = linkedSetOf<String>()
        fun add(hit: WebSearchHit) {
            if (hit.title.isBlank() || hit.url.isBlank()) return
            val key = WebSearchOptimizer.canonicalUrl(hit.url)
            if (!seen.add(key)) return
            hits += hit
        }
        fun addAweme(item: JSONObject?) {
            if (item == null) return
            val id = item.optString("aweme_id").ifBlank { item.optString("awemeId") }.trim()
            if (id.isEmpty()) return
            val desc = cleanText(item.optString("desc"))
            val author = item.optJSONObject("author")?.optString("nickname").orEmpty().let(::cleanText)
            val stats = item.optJSONObject("statistics")
            val digg = stats?.optInt("digg_count", 0) ?: 0
            val comment = stats?.optInt("comment_count", 0) ?: 0
            val isNote = item.optInt("aweme_type", 0) == 68
            val url = if (isNote) "https://www.douyin.com/note/$id" else "https://www.douyin.com/video/$id"
            val title = desc.ifBlank { "抖音视频 $id" }.take(60)
            val snippet = buildString {
                if (author.isNotBlank()) append("作者：").append(author).append(" · ")
                if (digg > 0) append("赞 ").append(formatCount(digg)).append(" · ")
                if (comment > 0) append("评 ").append(formatCount(comment)).append(" · ")
                append(desc.take(240))
            }.trim().trimEnd('·', ' ', '：')
            add(WebSearchHit(title = title, url = url, snippet = snippet.take(360), source = "douyin"))
        }
        fun walk(value: Any?, depth: Int = 0) {
            if (depth > 6 || value == null) return
            when (value) {
                is JSONObject -> {
                    value.optJSONObject("aweme_info")?.let(::addAweme)
                    val list = value.optJSONArray("aweme_list")
                    if (list != null) {
                        for (i in 0 until list.length()) addAweme(list.optJSONObject(i))
                    }
                    for (key in value.keys()) {
                        if (key == "aweme_info" || key == "aweme_list") continue
                        walk(value.opt(key), depth + 1)
                    }
                }
                is JSONArray -> {
                    for (i in 0 until value.length()) walk(value.opt(i), depth + 1)
                }
            }
        }
        for (i in 0 until business.length()) {
            val card = business.optJSONObject(i) ?: continue
            val data = card.optJSONObject("data") ?: continue
            walk(data)
            val display = data.optJSONObject("raw_data")
                ?.optJSONObject("display")
                ?.optJSONObject("display") ?: continue
            val title = displayText(display.opt("title"))
            val summary = displayText(display.opt("summary"))
            val url = display.optJSONObject("info")?.optString("url").orEmpty().trim()
            if (title.isNotBlank() && (url.startsWith("https://") || url.startsWith("http://"))) {
                add(WebSearchHit(
                    title = title.take(120),
                    url = url,
                    snippet = summary.take(320),
                    source = "抖音网页",
                ))
            }
        }
        return hits.take(limit)
    }

    private fun extractDouyinBusinessData(html: String): JSONObject? {
        val marker = Regex("let\\s+data\\s*=\\s*\\{")
        for (match in marker.findAll(html).take(6)) {
            val start = match.range.last
            val raw = balancedObject(html, start, 3_000_000) ?: continue
            if (!raw.contains("\"business_data\"")) continue
            val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            if (parsed.has("business_data")) return parsed
        }
        return null
    }

    /** 从起始 `{` 开始按字符串转义规则做括号配对，返回完整的 JSON 对象文本 */
    private fun balancedObject(text: String, start: Int, maxChars: Int): String? {
        if (start !in text.indices || text[start] != '{') return null
        var depth = 0
        var inString = false
        var escaped = false
        val endLimit = minOf(text.length, start + maxChars)
        var i = start
        while (i < endLimit) {
            val ch = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return text.substring(start, i + 1)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun displayText(value: Any?): String = when (value) {
        is JSONObject -> cleanInline(value.optString("text").ifBlank { value.optString("marked") })
        is JSONArray -> (0 until value.length()).joinToString(" ") { displayText(value.opt(it)) }.trim()
        is String -> cleanInline(value)
        else -> ""
    }

    /** 高亮标签是行内标记，直接去掉即可，不能像块级标签那样替换成空格 */
    private fun cleanInline(raw: String): String =
        cleanText(raw.replace(Regex("</?(?:em|b|strong|font)[^>]*>", RegexOption.IGNORE_CASE), ""))

    private fun formatCount(value: Int): String =
        if (value >= 10000) String.format(java.util.Locale.ROOT, "%.1f万", value / 10000.0) else value.toString()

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
