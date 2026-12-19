package com.riolu.vpn.data

import com.riolu.vpn.core.agent.ContainerFiles
import com.riolu.vpn.core.agent.ContainerHttp
import com.riolu.vpn.core.agent.GitHubSearchPage
import com.riolu.vpn.core.agent.ScratchWorkspace
import com.riolu.vpn.core.agent.SearchFailureClassifier
import com.riolu.vpn.core.agent.SearchFailureCode
import com.riolu.vpn.core.agent.SearchProviderConfig
import com.riolu.vpn.core.agent.ToolOutcome
import com.riolu.vpn.core.agent.WebSearchHit
import com.riolu.vpn.core.agent.WebPageExtractor
import com.riolu.vpn.core.agent.WebSearchOptimizer
import com.riolu.vpn.core.agent.WebSearchParser
import com.riolu.vpn.core.agent.rethrowIfCancellation
import com.riolu.vpn.core.agent.runCatchingCancellable
import com.riolu.vpn.linux.LinuxEnv
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 网页搜索编排：负责引擎路由、结果缓存、必应 / GitHub / 抖音解析与摘要整理。
 *
 * 容器命令、地址校验和通用 HTTP 抓取由 [AgentToolHost] 注入，
 * 这里只保留搜索业务本身的流程，避免把各工具实现堆在同一个文件里。
 */
internal class WebSearchHost(
    private val linux: LinuxEnv,
    private val mobileUserAgent: String,
    private val workspaceId: suspend () -> String,
    private val taskId: suspend () -> String,
    private val resolvePins: suspend (String) -> List<String>,
    private val fetchTextRetry: suspend (String, Map<String, String>, String, String?, Int) -> String,
) {

    private val searchOutputLimit = 10_000
    private val searchCacheDir = "/root/.cache/riolu-search"

    suspend fun webSearch(
        query: String,
        engine: String,
        limit: Int,
        site: String,
        fetchTop: Int,
        timeRange: String = "",
    ): ToolOutcome {
        val text = query.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return ToolOutcome("搜索关键词不能为空", true)
        if (text.length > 2000) return ToolOutcome("搜索关键词过长，请提炼到 2000 字符以内", true)
        val cleanSite = WebSearchOptimizer.normalizeSite(site)
            ?: return ToolOutcome("site 不合法：" + site + "，请填写域名，例如 github.com", true)
        val cleanRange = timeRange.trim().lowercase(Locale.ROOT)
        if (cleanRange.isNotEmpty() && cleanRange !in setOf("any", "day", "week", "month", "year")) {
            return ToolOutcome("time_range 只能是 any、day、week、month、year", true)
        }
        val count = limit.coerceIn(1, 10)
        val topPages = fetchTop.coerceIn(0, 3)
        val provider = resolveSearchProvider(engine, text)
        if (provider !in ALL_SEARCH_PROVIDERS) {
            return ToolOutcome("不支持的 engine：" + engine + "，可用 auto / bing / github / douyin", true)
        }
        val cacheKey = searchCacheKey(
            listOf(provider, text, cleanSite, count.toString(), topPages.toString(), cleanRange),
        )
        val ttlSeconds = when (provider) {
            "douyin" -> 300L
            "github" -> 600L
            else -> 900L
        }
        readSearchCache(cacheKey, ttlSeconds)?.let { cached ->
            return ToolOutcome(cached)
        }
        return try {
            val outcome = when (provider) {
                SearchProviderConfig.PRIMARY_GITHUB -> searchGithub(text, count, topPages)
                SearchProviderConfig.PRIMARY_DOUYIN -> searchDouyin(text, cleanSite, count, topPages)
                else -> searchBing(text, cleanSite, count, topPages, cleanRange)
            }
            if (!outcome.isError && topPages == 0 && outcome.output.isNotBlank()) {
                writeSearchCache(cacheKey, outcome.output)
            }
            outcome
        } catch (error: Throwable) {
            error.rethrowIfCancellation()
            ToolOutcome("网页搜索失败：" + (error.message ?: "未知原因"), true)
        }
    }

    private fun resolveSearchProvider(requestedRaw: String, text: String): String {
        val requested = requestedRaw.trim().lowercase(Locale.ROOT).ifEmpty { SearchProviderConfig.PRIMARY_AUTO }
        if (requested != SearchProviderConfig.PRIMARY_AUTO) return requested
        val vertical = WebSearchOptimizer.detectEngine(SearchProviderConfig.PRIMARY_AUTO, text)
        if (vertical == SearchProviderConfig.PRIMARY_GITHUB || vertical == SearchProviderConfig.PRIMARY_DOUYIN) {
            return vertical
        }
        return SearchProviderConfig.PRIMARY_BING
    }

    private suspend fun searchBing(
        text: String,
        site: String,
        count: Int,
        topPages: Int,
        timeRange: String = "",
    ): ToolOutcome {
        val baseQueries = WebSearchOptimizer.buildQueries(text)
        val queries = baseQueries.map {
            WebSearchOptimizer.applyTimeRange(WebSearchOptimizer.applySite(it, site), timeRange)
        }.distinct()
        val candidateLimit = (count * 2).coerceIn(5, 20)
        val attempts = coroutineScope {
            queries.map { item ->
                async { runCatchingCancellable { bingSearch(item, candidateLimit) } }
            }.awaitAll()
        }
        val lists = attempts.mapNotNull { it.getOrNull() }
        if (lists.isEmpty() && attempts.any { it.isFailure }) {
            val error = attempts.firstNotNullOfOrNull { it.exceptionOrNull() }
            return ToolOutcome(
                "必应搜索失败：" + (error?.message ?: "未知原因") + "；可以稍后重试，或改用 github / douyin 引擎。",
                true,
            )
        }
        val hits = WebSearchOptimizer.rank(text, lists, count)
        if (hits.isEmpty()) {
            return ToolOutcome("在必应搜索没有找到「" + text + "」的相关结果，可以换个关键词、去掉 site 限制或稍后重试。")
        }
        val excerpts = fetchExcerpts(hits, topPages, text)
        val extra = if (queries.size > 1) "（已自动拆分为 ${queries.size} 个查询）" else ""
        return ToolOutcome(
            "必应搜索「" + text + "」" + extra + "共 " + hits.size + " 条结果，已去重并重排：\n\n" +
                formatHitsBody(hits, excerpts),
        )
    }

    private suspend fun searchGithub(text: String, count: Int, topPages: Int): ToolOutcome {
        val candidateLimit = (count * 2).coerceIn(5, 20)
        val baseQuery = WebSearchOptimizer.buildGithubQuery(text)
        val query = WebSearchOptimizer.buildGithubSearchQuery(text)
        if (query.isBlank()) {
            return ToolOutcome(
                "GitHub 搜索需要具体的项目名、技术栈或功能关键词，不能只填写 GitHub 或开源项目。" +
                    "请在 query 中补充关键词，例如「个人主页 新拟态」。",
                true,
            )
        }
        val queryNote = if (baseQuery != text.trim()) {
            "（检索词：" + baseQuery + "；匹配仓库名称、描述和 README）"
        } else {
            "（匹配仓库名称、描述和 README）"
        }
        // 优先走 GitHub 网页搜索的内嵌结果：不受未认证 REST API 每分钟 10 次搜索限额影响
        val htmlUrl = "https://github.com/search?q=" + encode(query) +
            "&type=repositories&s=stars&o=desc"
        val apiUrl = "https://api.github.com/search/repositories?q=" + encode(query) +
            "&sort=stars&order=desc&per_page=" + candidateLimit
        val failures = mutableListOf<String>()
        val signals = mutableListOf<String>()
        var page: GitHubSearchPage? = null
        var channel = ""

        // 通道一：GitHub 网页搜索
        try {
            val html = fetchTextRetry(
                htmlUrl,
                mapOf(
                    "User-Agent" to mobileUserAgent,
                    "Accept" to "text/html,application/xhtml+xml",
                    "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
                    "Referer" to "https://github.com/",
                ),
                "GET",
                null,
                2,
            )
            val parsed = WebSearchParser.parseGitHubHtmlPage(html, candidateLimit)
            if (parsed.parsed) {
                page = parsed
                channel = "网页搜索"
                if (parsed.error.isNotBlank()) signals += parsed.error
            } else {
                val detail = parsed.error.ifBlank { "未找到结果数据" }
                failures += "网页搜索：" + detail
                signals += detail
                signals += html.take(4000)
            }
        } catch (error: Throwable) {
            error.rethrowIfCancellation()
            val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
            failures += "网页搜索：" + detail
            signals += detail
        }

        // 通道二：公开 REST API（仅瞬时故障自动重试；风控/限流只请求一次）
        if (page == null) {
            try {
                val json = fetchTextRetry(
                    apiUrl,
                    mapOf(
                        "Accept" to "application/vnd.github+json",
                        "User-Agent" to "RioluVPN",
                        "X-GitHub-Api-Version" to "2022-11-28",
                    ),
                    "GET",
                    null,
                    2,
                )
                val parsed = WebSearchParser.parseGitHubPage(json, candidateLimit)
                if (parsed.parsed) {
                    page = parsed
                    channel = "公开 API"
                    if (parsed.error.isNotBlank()) signals += parsed.error
                } else {
                    val detail = parsed.error.ifBlank { "解析失败" }
                    failures += "公开 API：" + detail
                    signals += detail
                    signals += json.take(2000)
                }
            } catch (error: Throwable) {
                error.rethrowIfCancellation()
                val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                failures += "公开 API：" + detail
                signals += detail
            }
        }

        // 通道三：直连失败或确实没有匹配时，用 Bing 的 site:github.com 站内检索兜底
        var fallbackHits: List<WebSearchHit> = emptyList()
        val fallbackQuery = WebSearchOptimizer.buildGithubFallbackQuery(text)
        val needsFallback = page?.hits.isNullOrEmpty()
        if (needsFallback && fallbackQuery.isNotBlank()) {
            try {
                val raw = bingSearch(fallbackQuery, candidateLimit)
                val githubOnly = raw.filter { isGithubResult(it.url) }
                fallbackHits = WebSearchOptimizer.rank(
                    text,
                    listOf(githubOnly),
                    count,
                    maxPerDomain = count,
                )
                if (fallbackHits.isEmpty()) {
                    failures += "Bing 站内兜底：未返回 github.com 结果"
                    signals += "Bing 站内兜底未找到结果"
                }
            } catch (error: Throwable) {
                error.rethrowIfCancellation()
                val detail = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                failures += "Bing 站内兜底：" + detail
                signals += detail
            }
        }

        if (fallbackHits.isNotEmpty()) {
            val excerpts = fetchExcerpts(fallbackHits, topPages, text)
            val prefix = if (page == null) {
                val code = SearchFailureClassifier.classify(signals)
                "GitHub 直连通道不可用 [" + code.name + "]，已自动改用 Bing 站内检索"
            } else {
                "GitHub 直接搜索没有匹配结果 [EMPTY_RESULT]，已自动改用 Bing 站内检索"
            }
            return ToolOutcome(
                prefix + "「" + text + "」共 " + fallbackHits.size +
                    " 条结果（通道：Bing 站内兜底，已去重并重排）：\n\n" +
                    formatHitsBody(fallbackHits, excerpts),
            )
        }

        val resultPage = page
        if (resultPage == null) {
            val code = SearchFailureClassifier.classify(signals)
            val detail = failures.joinToString("；").take(500)
            RioluLogger.w("AgentToolHost", "GitHub 搜索三个通道均失败 [" + code.name + "]：" + detail.take(400))
            return ToolOutcome(
                "GitHub 搜索失败 [" + code.name + "]：已自动尝试网页搜索、公开 API 和 Bing 站内兜底，均未成功。\n" +
                    "失败详情：" + detail + "\n建议：" + SearchFailureClassifier.describe(code),
                true,
            )
        }
        val hits = WebSearchOptimizer.rank(text, listOf(resultPage.hits), count)
        if (hits.isEmpty()) {
            val code = if (resultPage.error.isNotBlank()) {
                SearchFailureClassifier.classify(listOf(resultPage.error))
            } else {
                SearchFailureCode.EMPTY_RESULT
            }
            val hint = if (resultPage.error.isNotBlank()) {
                "（GitHub 返回提示：" + resultPage.error.take(200) + "）"
            } else {
                ""
            }
            return ToolOutcome(
                "在 GitHub 开源搜索没有找到「" + text + "」的相关仓库 [" + code.name + "]" + hint + "。" +
                    queryNote + "\n建议：" + SearchFailureClassifier.describe(code),
            )
        }
        val excerpts = fetchExcerpts(hits, topPages, text)
        return ToolOutcome(
            "GitHub 开源搜索「" + text + "」" + queryNote + "共 " + hits.size +
                " 条结果（通道：" + channel + "，已去重并重排）：\n\n" +
                formatHitsBody(hits, excerpts),
        )
    }

    private fun isGithubResult(url: String): Boolean {
        val domain = WebSearchOptimizer.domainOf(url)
        return domain == "github.com" || domain.endsWith(".github.com")
    }

    private suspend fun searchDouyin(
        text: String,
        site: String,
        count: Int,
        topPages: Int,
    ): ToolOutcome {
        val candidateLimit = (count * 2).coerceIn(5, 20)
        val mobileHtml = runCatchingCancellable {
            val file = downloadSearchPageToScratch(
                url = WebSearchOptimizer.buildDouyinMobileSearchUrl(text),
                headers = mapOf(
                    "User-Agent" to mobileUserAgent,
                    "Accept" to "text/html,application/xhtml+xml",
                    "Accept-Language" to "zh-CN,zh;q=0.9",
                ),
                prefix = "douyin-search",
            )
            try {
                withContext(Dispatchers.IO) { file.readText(Charsets.UTF_8) }
            } finally {
                withContext(Dispatchers.IO) { runCatching { file.delete() } }
            }
        }.getOrNull().orEmpty()
        val mobileHits = WebSearchOptimizer.rank(
            text,
            listOf(WebSearchParser.parseDouyinMobileHtml(mobileHtml, candidateLimit)),
            count,
            maxPerDomain = count,
        )
        if (mobileHits.isNotEmpty()) {
            val excerpts = fetchExcerpts(mobileHits, topPages, text)
            return ToolOutcome(
                "抖音移动端搜索「" + text + "」共 " + mobileHits.size + " 条结果，已去重并重排：\n\n" +
                    formatHitsBody(mobileHits, excerpts),
            )
        }
        val regexHits = WebSearchOptimizer.rank(
            text,
            listOf(WebSearchParser.parseDouyinHtml(mobileHtml, candidateLimit)),
            count,
            maxPerDomain = count,
        )
        if (regexHits.isNotEmpty()) {
            val excerpts = fetchExcerpts(regexHits, topPages, text)
            return ToolOutcome(
                "抖音搜索「" + text + "」共 " + regexHits.size + " 条结果，已去重并重排：\n\n" +
                    formatHitsBody(regexHits, excerpts),
            )
        }
        val fallbackQuery = "site:" + site.ifBlank { "douyin.com" } + " " + text
        val fallback = runCatchingCancellable { bingSearch(fallbackQuery, candidateLimit) }.getOrElse { emptyList() }
        val hits = WebSearchOptimizer.rank(text, listOf(fallback), count)
        if (hits.isEmpty()) {
            return ToolOutcome(
                "抖音搜索「" + text + "」没有返回结果（可能该词在抖音内容较少，或页面校验未通过）。" +
                    "可以换用更短的关键词，或改用 web_search 搜索「" + text + " 抖音」相关内容。",
                true,
            )
        }
        val excerpts = fetchExcerpts(hits, topPages, text)
        return ToolOutcome(
            "抖音移动端搜索未直接返回结果；以下是必应对抖音内容的站内检索（共 " +
                hits.size + " 条，已去重并重排）：\n\n" + formatHitsBody(hits, excerpts),
        )
    }

    /**
     * 把体积较大的搜索页直接下载到当前任务的临时目录 logs/ 下再读取。
     *
     * 普通 HTTP 通道只回传前 480KB，而抖音移动端搜索页超过 1MB，内嵌数据位于靠后位置，
     * 截断后会拿不到完整 JSON；落盘后再读取可以完整解析，并在解析后删除临时文件。
     */
    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private suspend fun downloadSearchPageToScratch(
        url: String,
        headers: Map<String, String>,
        prefix: String,
        maxBytes: Long = 8L * 1024L * 1024L,
    ): File {
        ContainerHttp.validateHeaders(headers)?.let { throw IllegalArgumentException(it) }
        if (!linux.ensureCurl()) throw IllegalStateException("容器内缺少 curl 且安装失败，无法下载搜索页")
        val workspaceId = workspaceId()
        val taskId = taskId()
        val hostDir = File(ScratchWorkspace.ensureTask(linux.workDir(workspaceId), taskId), ScratchWorkspace.LOGS_DIR)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        val name = prefix + "-" + stamp + ".html"
        val hostFile = File(hostDir, name)
        val containerFile = ScratchWorkspace.containerPath(taskId) + "/" + ScratchWorkspace.LOGS_DIR + "/" + name
        val headerArgs = headers.entries.joinToString(" ") { (key, value) ->
            "--header " + ContainerFiles.quote("$key: $value")
        }
        val headerPart = if (headerArgs.isBlank()) "" else "$headerArgs "
        var current = url
        var hops = 0
        try {
            while (true) {
                val pinArgs = resolvePins(current)
                val pinPart = if (pinArgs.isEmpty()) "" else pinArgs.joinToString(" ") + " "
                val command = """
                    set +e
                    d=${'$'}(mktemp -d /tmp/riolu-search.XXXXXX 2>/dev/null) || exit 1
                    trap 'rm -rf "${'$'}d"' EXIT
                    code=${'$'}(/usr/bin/curl -sS --connect-timeout 10 --max-time 25 --proto '=http,https' --max-redirs 0 --max-filesize $maxBytes $pinPart$headerPart-o ${ContainerFiles.quote(containerFile)} -D "${'$'}d/hdr" -w '%{http_code}' -- ${ContainerFiles.quote(current)} 2>"${'$'}d/err")
                    rc=${'$'}?
                    if [ ${'$'}rc -ne 0 ]; then echo "__RIOLU_DL_ERROR__"; tail -c 300 "${'$'}d/err"; exit 1; fi
                    printf '__RIOLU_DL_CODE__%s\n' "${'$'}code"
                    cat "${'$'}d/hdr"
                """.trimIndent()
                val result = linux.run(command, 60_000L)
                if (result.exitCode != 0 || !hostFile.isFile) {
                    val detail = result.output.replace("__RIOLU_DL_ERROR__", "").trim().take(300)
                        .ifEmpty { "退出码 " + result.exitCode }
                    throw IllegalStateException("下载搜索页失败：" + detail)
                }
                val normalizedOutput = result.output.replace("\r\n", "\n")
                val codeLine = normalizedOutput.lineSequence().firstOrNull { it.startsWith("__RIOLU_DL_CODE__") }
                    ?: throw IllegalStateException("下载搜索页失败：容器没有返回状态码")
                val status = codeLine.removePrefix("__RIOLU_DL_CODE__").trim().toIntOrNull()
                    ?: throw IllegalStateException("下载搜索页失败：无法解析状态码")
                if (status in 200..299) break
                if (status in 300..399) {
                    if (hops >= 5) throw IllegalStateException("下载搜索页失败：重定向次数过多")
                    val headerText = normalizedOutput.lines()
                        .dropWhile { !it.startsWith("__RIOLU_DL_CODE__") }
                        .drop(1)
                        .joinToString("\n")
                    val location = Regex("(?im)^location:\\s*(.+?)\\s*$").findAll(headerText)
                        .map { it.groupValues[1] }.lastOrNull()
                        ?: throw IllegalStateException("下载搜索页失败：HTTP $status 没有 Location 响应头")
                    current = runCatching { URI(current).resolve(location.trim()).toString() }.getOrNull()
                        ?: throw IllegalStateException("下载搜索页失败：重定向地址无效")
                    hops++
                    continue
                }
                throw IllegalStateException("下载搜索页失败：HTTP $status")
            }
        } catch (error: Throwable) {
            runCatching { hostFile.delete() }
            throw error
        }
        if (hostFile.length() > maxBytes) {
            val tooLarge = hostFile.length()
            runCatching { hostFile.delete() }
            throw IllegalStateException("搜索页体积过大（" + formatBytes(tooLarge) + "）")
        }
        return hostFile
    }

    private suspend fun bingSearch(query: String, limit: Int): List<WebSearchHit> {
        val rss = runCatchingCancellable {
            fetchTextRetry(
                "https://www.bing.com/search?q=" + encode(query) + "&format=rss&count=" + limit +
                    "&setmkt=zh-CN&setlang=zh-CN",
                mapOf(
                    "User-Agent" to mobileUserAgent,
                    "Accept" to "application/rss+xml, application/xml, text/xml, */*",
                ),
                "GET",
                null,
                2,
            )
        }.getOrNull()
        val fromRss = rss?.let { WebSearchParser.parseBingRss(it, limit) }.orEmpty()
        if (fromRss.isNotEmpty()) return fromRss
        val html = fetchTextRetry(
            "https://www.bing.com/search?q=" + encode(query) + "&setlang=zh-hans",
            mapOf(
                "User-Agent" to mobileUserAgent,
                "Accept" to "text/html,application/xhtml+xml",
            ),
            "GET",
            null,
            2,
        )
        return WebSearchParser.parseBingHtml(html, limit)
    }

    /** 抓取排在前面的结果网页，并只提取与查询相关的少量正文 */
    private suspend fun fetchExcerpts(
        hits: List<WebSearchHit>,
        topPages: Int,
        query: String,
    ): Map<Int, String> {
        if (topPages <= 0) return emptyMap()
        val targets = hits.take(topPages)
        val excerpts = coroutineScope {
            targets.map { hit ->
                async {
                    runCatchingCancellable {
                        val html = fetchTextRetry(
                            hit.url,
                            mapOf(
                                "User-Agent" to mobileUserAgent,
                                "Accept" to "text/html,application/xhtml+xml",
                            ),
                            "GET",
                            null,
                            1,
                        )
                        WebPageExtractor.extract(html, query, maxPassages = 2, maxChars = 600)
                    }.getOrDefault("")
                }
            }.awaitAll()
        }
        val result = linkedMapOf<Int, String>()
        excerpts.forEachIndexed { index, excerpt ->
            if (excerpt.isNotBlank()) result[index] = excerpt
        }
        return result
    }

    private fun formatHitsBody(hits: List<WebSearchHit>, excerpts: Map<Int, String> = emptyMap()): String =
        hits.mapIndexed { index, hit ->
            val meta = buildList {
                if (hit.source.isNotBlank()) add("来源 " + hit.source)
                val domain = WebSearchOptimizer.domainOf(hit.url)
                if (domain.isNotBlank()) add("域名 " + domain)
                if (hit.published.isNotBlank()) add("时间 " + hit.published)
            }.joinToString(" · ")
            buildString {
                append("[").append(index + 1).append("] ").append(hit.title)
                append("\n   ").append(hit.url)
                if (meta.isNotBlank()) append("\n   ").append(meta)
                if (hit.snippet.isNotBlank()) append("\n   ").append(hit.snippet)
                excerpts[index]?.takeIf { it.isNotBlank() }?.let { append("\n   正文摘录: ").append(it) }
            }
        }.joinToString("\n\n").take(searchOutputLimit)

    private fun searchCacheKey(parts: List<String>): String {
        val raw = parts.joinToString("\u001f")
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** 从容器缓存目录读取仍在有效期内的搜索结果 */
    private suspend fun readSearchCache(key: String, ttlSeconds: Long): String? {
        val path = searchCacheDir + "/" + key + ".txt"
        val quoted = ContainerFiles.quote(path)
        val script = "f=$quoted; [ -f \"\$f\" ] || exit 5; " +
            "now=\$(date +%s 2>/dev/null || echo 0); m=\$(stat -c %Y \"\$f\" 2>/dev/null || echo 0); " +
            "age=\$((now - m)); [ \"\$age\" -ge 0 ] && [ \"\$age\" -le $ttlSeconds ] || exit 4; " +
            "cat -- \"\$f\""
        val result = linux.run(script, 10_000L)
        if (result.exitCode == 0 && result.output.isNotBlank()) return result.output.trimEnd()
        return null
    }

    /** 把搜索结果写入容器缓存目录 */
    private suspend fun writeSearchCache(key: String, text: String) {
        val path = searchCacheDir + "/" + key + ".txt"
        for (command in ContainerFiles.writeCommands(path, text.take(searchOutputLimit), append = false)) {
            val result = linux.run(command, 10_000L)
            if (result.exitCode != 0) return
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private companion object {
        val ALL_SEARCH_PROVIDERS = setOf(
            SearchProviderConfig.PRIMARY_BING,
            SearchProviderConfig.PRIMARY_GITHUB,
            SearchProviderConfig.PRIMARY_DOUYIN,
        )
    }
}
