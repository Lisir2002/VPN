package com.riolu.vpn.core.agent

import java.net.URI
import java.util.Locale

/**
 * 网页搜索结果的查询拆分、URL 规范化、去重、融合排序与来源区分。
 *
 * 这一层不访问网络，只处理已经由容器内 HTTP 请求取回的搜索结果，
 * 方便单元测试，也避免把搜索排序完全交给单一搜索引擎。
 */
object WebSearchOptimizer {

    private val TRACKING_PARAMS = setOf(
        "gclid", "fbclid", "msclkid", "yclid", "mc_cid", "mc_eid", "igshid", "spm", "scm", "vd_source",
    )

    private val CJK_RUN = Regex("[\\u4e00-\\u9fff]+")
    private val WORD = Regex("[a-z0-9][a-z0-9_+#.-]*")

    /** 支持的搜索来源；auto 会按查询词判断是否走垂直搜索 */
    fun detectEngine(requested: String, query: String): String {
        val mode = requested.trim().lowercase(Locale.ROOT)
        if (mode == "bing" || mode == "github" || mode == "douyin") return mode
        if (mode.isNotEmpty() && mode != "auto") return mode
        val lower = query.lowercase(Locale.ROOT)
        if (lower.contains("抖音") || lower.contains("douyin")) return "douyin"
        if (lower.contains("github") || lower.contains("开源") || lower.contains("repository") ||
            Regex("(^|\\s)repo(\\s|$)").containsMatchIn(lower)
        ) return "github"
        return "bing"
    }

    /**
     * 把模型或用户输入整理成适合 GitHub 仓库搜索的关键词。
     *
     * 去掉 site: 限定、GitHub 字样、口语化的「找/搜一下」开头和结尾的「开源项目/仓库」，
     * 保留真正的技术关键词；整理后为空时返回空串，由调用方提示补充关键词。
     */
    fun buildGithubQuery(raw: String): String {
        var text = raw.replace(Regex("(?i)\\bsite:\\S+"), " ")
            .replace(Regex("(?i)\\bgithub(?:\\.com)?(?:\\s*(?:上|的))?"), " ")
            .replace(Regex("开源的?"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        text = text.replace(
            Regex("^(?:请|帮我|麻烦)?\\s*(?:找一下|找找|找|搜索一下|搜索|搜一下|搜|查找|查一下|查|推荐|看看)(?:一些|几个|关于)?\\s*"),
            "",
        )
        text = text.replace(
            Regex("\\s*(?:相关|的)?\\s*(?:开源)?\\s*(?:项目|仓库|repo|repository)\\s*$", RegexOption.IGNORE_CASE),
            "",
        )
        text = text.trim().trim('"', '\'', '“', '”', '，', ',', '。', '；', ';')
        return text.replace(Regex("\\s+"), " ").trim()
    }

    /**
     * 生成 GitHub 仓库搜索 q 参数。
     *
     * 默认把匹配范围放宽到名称、描述和 README，避免中文需求词只出现在 README 时返回空列表；
     * 查询里已经包含 in: 限定时不重复追加。
     */
    fun buildGithubSearchQuery(raw: String): String {
        val base = buildGithubQuery(raw)
        if (base.isEmpty()) return ""
        val hasIn = Regex("(?i)(^|\\s)in:(name|description|readme|topics)(\\s|$)").containsMatchIn(base)
        return if (hasIn) base else "$base in:name,description,readme"
    }

    /** 生成 GitHub 直连失败时用于 Bing 站内兜底的查询：清理后的关键词 + site:github.com */
    fun buildGithubFallbackQuery(raw: String): String {
        val base = buildGithubQuery(raw)
        if (base.isEmpty()) return ""
        return applySite(base, "github.com")
    }

    /**
     * 生成抖音移动端搜索页地址。
     *
     * 移动端搜索页只有在带上 SEO 入口标记和视口尺寸时才直接返回带结果的 SSR 页面，
     * 否则只会返回一段靠脚本刷新尺寸的过渡页；reloadNavStart 用当前时间避免命中旧缓存。
     */
    fun buildDouyinMobileSearchUrl(
        raw: String,
        now: Long = System.currentTimeMillis(),
        width: Int = 412,
        height: Int = 915,
    ): String {
        val query = raw.replace(Regex("\\s+"), " ").trim()
        val params = listOf(
            "keyword" to query,
            "in_tfs" to "SEO",
            "innerWidth" to width.toString(),
            "innerHeight" to height.toString(),
            "reloadNavStart" to now.toString(),
            "is_no_width_reload" to "1",
        )
        return "https://so.douyin.com/s?" + params.joinToString("&") { (key, value) ->
            java.net.URLEncoder.encode(key, "UTF-8") + "=" + java.net.URLEncoder.encode(value, "UTF-8")
        }
    }

    /** 校验并去掉 site 参数里的协议、路径与空白 */
    fun normalizeSite(raw: String): String? {
        val value = raw.trim().lowercase(Locale.ROOT)
            .removePrefix("https://").removePrefix("http://")
            .substringBefore('/').substringBefore('?').substringBefore('#')
        if (value.isEmpty()) return ""
        if (!Regex("^[a-z0-9][a-z0-9.-]*\\.[a-z]{2,}$").matches(value)) return null
        return value
    }

    /** 把 site 条件写进查询；用户已经写了 site: 时不重复追加 */
    fun applySite(query: String, site: String?): String {
        if (site.isNullOrBlank() || query.contains("site:", ignoreCase = true)) return query
        return (query.trim() + " site:" + site).trim()
    }

    /** 把时间范围约束折算成查询提示词；各引擎对日期操作符支持不一，这里只追加中性时效词 */
    fun applyTimeRange(query: String, range: String?): String {
        val hint = when (range?.trim()?.lowercase(Locale.ROOT)) {
            "day" -> "最近一天"
            "week" -> "最近一周"
            "month" -> "最近一个月"
            "year" -> "最近一年"
            else -> return query
        }
        return (query.trim() + " " + hint).trim()
    }

    /**
     * 生成用于召回的查询列表。
     *
     * 原查询始终保留；包含问号、分号、换行或多个逗号分句的复杂问题额外拆出最多 2 个子查询，
     * 简单查询不拆分，避免无意义放大请求量。
     */
    fun buildQueries(raw: String, maxQueries: Int = 3): List<String> {
        val normalized = raw.replace(Regex("\\s+"), " ").trim()
        if (normalized.isEmpty()) return emptyList()
        val result = linkedSetOf(normalized)
        val splitSource = normalized
        val pieces = mutableListOf<String>()
        splitSource.split(Regex("[?？;；\\n]+")).forEach { pieces += it }
        if (splitSource.length > 40) {
            splitSource.split(Regex("[，,]")).forEach { pieces += it }
        }
        Regex("\\s+vs\\.?\\s+", RegexOption.IGNORE_CASE).split(splitSource).forEach { pieces += it }
        for (piece in pieces) {
            val cleaned = piece.trim().trim('"', '\'', '“', '”', '，', ',', '。', '.')
            if (cleaned.length >= 2 && cleaned != normalized) {
                result += cleaned
                if (result.size >= maxQueries) break
            }
        }
        return result.take(maxQueries)
    }

    /** 统一 URL 形态用于去重：去片段、去追踪参数、排参数顺序、去末尾斜杠 */
    fun canonicalUrl(raw: String): String {
        val trimmed = raw.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return trimmed
        val host = uri.host?.lowercase(Locale.ROOT) ?: return trimmed
        val port = if (uri.port >= 0 && !((scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443))) {
            ":" + uri.port
        } else {
            ""
        }
        val path = (uri.rawPath.orEmpty().ifEmpty { "/" }).let {
            if (it.length > 1 && it.endsWith("/")) it.dropLastWhile { ch -> ch == '/' } else it
        }.ifEmpty { "/" }
        val query = uri.rawQuery.orEmpty().split('&').filter { it.isNotBlank() }.filter { part ->
            val key = part.substringBefore('=').lowercase(Locale.ROOT)
            !key.startsWith("utm_") && key !in TRACKING_PARAMS
        }.sorted().joinToString("&")
        return buildString {
            append(scheme).append("://").append(host).append(port).append(path)
            if (query.isNotEmpty()) append('?').append(query)
        }
    }

    /** 归组用的域名，去掉 www 前缀 */
    fun domainOf(raw: String): String {
        val host = runCatching { URI(raw.trim()).host }.getOrNull()?.lowercase(Locale.ROOT).orEmpty()
        return host.removePrefix("www.")
    }

    /** 查询关键词：英文/数字词加中文二元组，用于轻量相关性打分 */
    fun queryTerms(query: String): Set<String> {
        val lower = query.lowercase(Locale.ROOT)
        val terms = linkedSetOf<String>()
        WORD.findAll(lower).forEach { term ->
            val value = term.value.trim('.', '-')
            if (value.length >= 2) terms += value
        }
        CJK_RUN.findAll(lower).forEach { run ->
            val text = run.value
            if (text.length == 1) {
                terms += text
            } else {
                for (index in 0 until text.length - 1) terms += text.substring(index, index + 2)
            }
        }
        return terms
    }

    private fun lexicalScore(query: String, hit: WebSearchHit): Double {
        val terms = queryTerms(query)
        if (terms.isEmpty()) return 0.0
        val title = hit.title.lowercase(Locale.ROOT)
        val body = (hit.snippet + " " + hit.url).lowercase(Locale.ROOT)
        var titleHits = 0
        var bodyHits = 0
        for (term in terms) {
            if (title.contains(term)) titleHits++
            if (body.contains(term)) bodyHits++
        }
        val normalizedQuery = query.replace(Regex("\\s+"), " ").trim().lowercase(Locale.ROOT)
        val exactTitle = if (normalizedQuery.isNotEmpty() && title.contains(normalizedQuery)) 0.2 else 0.0
        return (titleHits * 2.0 + bodyHits * 0.6) / (terms.size * 2.6) + exactTitle
    }

    /**
     * 跨查询/跨来源融合排序。
     *
     * 同一规范化 URL 只保留一条，命中多个列表时累加 RRF 分数并合并摘要；
     * 再叠加查询词匹配分和域名多样性约束，返回给模型的结果不再完全照搬引擎顺序。
     */
    fun rank(
        query: String,
        resultLists: List<List<WebSearchHit>>,
        limit: Int,
        maxPerDomain: Int = 2,
    ): List<WebSearchHit> {
        if (limit <= 0) return emptyList()
        data class Acc(
            val hit: WebSearchHit,
            var rrf: Double = 0.0,
            var published: String = hit.published,
            val snippets: MutableList<String> = mutableListOf(),
            val sources: LinkedHashSet<String> = linkedSetOf(),
        )
        val byUrl = linkedMapOf<String, Acc>()
        for (list in resultLists) {
            list.forEachIndexed { rank, hit ->
                val key = canonicalUrl(hit.url)
                val acc = byUrl.getOrPut(key) { Acc(hit) }
                acc.rrf += 1.0 / (60.0 + rank + 1.0)
                if (hit.snippet.isNotBlank() && acc.snippets.none { it == hit.snippet }) acc.snippets += hit.snippet
                if (hit.source.isNotBlank()) acc.sources += hit.source
                if (acc.published.isBlank() && hit.published.isNotBlank()) acc.published = hit.published
            }
        }
        val scored = byUrl.map { (_, acc) ->
            val base = acc.hit.copy(
                snippet = acc.snippets.joinToString(" … ").ifBlank { acc.hit.snippet }.take(400),
                source = acc.sources.joinToString("/"),
                published = acc.published,
            )
            val score = acc.rrf * 12.0 + lexicalScore(query, base) * 0.8
            base.copy(score = score) to score
        }.sortedWith(compareByDescending<Pair<WebSearchHit, Double>> { it.second }
            .thenByDescending { it.first.title.length })

        val selected = mutableListOf<WebSearchHit>()
        val domainCounts = mutableMapOf<String, Int>()
        val overflow = mutableListOf<WebSearchHit>()
        for (item in scored) {
            val hit = item.first
            val domain = domainOf(hit.url)
            val used = domainCounts[domain] ?: 0
            if (domain.isNotEmpty() && used >= maxPerDomain) {
                overflow += hit
            } else {
                selected += hit
                if (domain.isNotEmpty()) domainCounts[domain] = used + 1
            }
            if (selected.size >= limit) break
        }
        if (selected.size < limit) {
            for (hit in overflow) {
                if (selected.size >= limit) break
                selected += hit
            }
        }
        return selected.take(limit)
    }
}
