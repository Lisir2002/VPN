package com.riolu.vpn.data

import com.riolu.vpn.core.agent.ContainerFiles
import com.riolu.vpn.core.agent.ContainerHttp
import com.riolu.vpn.core.agent.ContainerHttpResponse
import com.riolu.vpn.core.agent.MemoryDraft
import com.riolu.vpn.core.agent.MemoryRanking
import com.riolu.vpn.core.agent.SearchProviderConfig
import com.riolu.vpn.core.agent.MemoryRecord
import com.riolu.vpn.core.agent.MemoryVector
import com.riolu.vpn.core.agent.ToolHost
import com.riolu.vpn.core.agent.ToolOutcome
import com.riolu.vpn.core.agent.UrlGuard
import com.riolu.vpn.core.agent.WebSearchHit
import com.riolu.vpn.core.agent.WebSearchParser
import com.riolu.vpn.linux.ContainerProvision
import com.riolu.vpn.linux.LinuxEnv
import com.riolu.vpn.core.agent.WebPageExtractor
import com.riolu.vpn.core.agent.WebSearchOptimizer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * 工具宿主实现。
 *
 * 所有会访问容器资源的能力都交给本地 Linux 容器执行：文件读写与增删改查、
 * 命令、HTTP 与网页搜索、软件包安装和记忆库操作都在容器内完成；
 * 应用进程只做参数校验、命令构造和结果整理，不再使用宿主文件 API 或宿主 OkHttp 代替工具执行。
 */
class AgentToolHost(
    private val linux: LinuxEnv,
    private val searchProviders: SearchProviderStore,
) : ToolHost {

    /** 记忆库每次操作都会启停 PostgreSQL，串行执行避免并发读写互相打断 */
    private val memoryDbMutex = Mutex()

    /** 单次输出最多带回多少字符，避免把上下文撑爆 */
    private val outputLimit = 8_000

    /** 搜索结果加上正文摘录后的输出上限，比普通工具略宽 */
    private val searchOutputLimit = 10_000

    /** 搜索缓存放在容器工作目录内，随容器持久保留 */
    private val searchCacheDir = "/root/.cache/riolu-search"

    /** 手动跟随重定向的回应码与次数上限 */
    private val redirectCodes = setOf(301, 302, 303, 307, 308)
    private val maxRedirects = 5

    private val mobileUserAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    override suspend fun listContainerTools(): ToolOutcome {
        // 固定命令，不拼接任何外部输入：先列 busybox 自带 applet，再补 PATH 里的可执行文件
        val command = "{ busybox --list 2>/dev/null; " +
            "for d in /bin /sbin /usr/bin /usr/sbin /usr/local/bin /usr/local/sbin; do " +
            "[ -d \"\$d\" ] && for f in \"\$d\"/*; do " +
            "[ -x \"\$f\" ] && [ ! -d \"\$f\" ] && basename \"\$f\"; " +
            "done; done; } | sort -u"
        val result = linux.run(command, 20_000L)
        val names = result.output.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.contains(' ') && !it.startsWith("\"") }
            .distinct()
            .sorted()
        if (names.isEmpty()) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("获取容器工具列表失败：" + reason, true)
        }
        val text = "容器内可用工具（" + names.size + " 个）：\n" + names.joinToString("  ")
        return ToolOutcome(text.take(outputLimit))
    }

    override suspend fun runShell(command: String): ToolOutcome {
        val result = linux.run(command, 120_000L)
        val body = result.output.trim().ifEmpty { "（没有输出）" }
        return ToolOutcome(
            output = "退出码 " + result.exitCode + "\n" + body.take(outputLimit),
            isError = result.exitCode != 0,
        )
    }

    override suspend fun readFile(path: String): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        val guest = ContainerFiles.resolveReadPath(cleaned)
            ?: return ToolOutcome(
                "路径不合法：" + cleaned + "。工作目录内的文件请传相对路径（相对容器 /root），" +
                    "容器系统文件请传以 / 开头的绝对路径。",
                true,
            )
        val result = linux.run(ContainerFiles.readCommand(guest), 20_000L)
        if (result.exitCode != 0) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("读取失败：" + cleaned + "\n" + reason.take(600), true)
        }
        return ToolOutcome(result.output.take(outputLimit))
    }

    override suspend fun writeFile(path: String, content: String, append: Boolean): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        val guest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：" + cleaned + "，写入只能操作容器工作目录 /root 下的路径。", true)
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.size > ContainerFiles.WRITE_MAX_BYTES) {
            return ToolOutcome(
                "写入内容过大（${bytes.size} 字节），单次最多 ${ContainerFiles.WRITE_MAX_BYTES} 字节；请分批写入或用 shell 处理。",
                true,
            )
        }
        for (command in ContainerFiles.writeCommands(guest, content, append)) {
            val result = linux.run(command, 30_000L)
            if (result.exitCode != 0) {
                val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
                return ToolOutcome("写入失败：" + cleaned + "\n" + reason.take(600), true)
            }
        }
        val mode = if (append) "追加" else "写入"
        return ToolOutcome("已在容器内" + mode + " " + cleaned + "（" + content.length + " 字符）")
    }

    override suspend fun editFile(
        path: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean,
    ): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        if (oldText.isEmpty()) return ToolOutcome("old_text 不能为空", true)
        if (newText.toByteArray(Charsets.UTF_8).size > ContainerFiles.WRITE_MAX_BYTES) {
            return ToolOutcome("new_text 过大，超过单次写入上限；请改用 shell 或拆成多次编辑。", true)
        }
        val guest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：" + cleaned + "，编辑只能操作容器工作目录 /root 下的文件。", true)
        val readResult = linux.run(ContainerFiles.editReadCommand(guest), 20_000L)
        if (readResult.exitCode != 0) {
            val reason = readResult.output.trim().ifEmpty { "退出码 " + readResult.exitCode }
            return ToolOutcome("读取待编辑文件失败：" + cleaned + "\n" + reason.take(600), true)
        }
        val bytes = runCatching { Base64.getMimeDecoder().decode(readResult.output.trim()) }.getOrNull()
            ?: return ToolOutcome("待编辑文件内容无法解码，请确认它是 UTF-8 文本文件。", true)
        if (bytes.any { it == 0.toByte() }) {
            return ToolOutcome("待编辑文件包含二进制内容，edit_file 只能处理文本文件。", true)
        }
        val content = String(bytes, Charsets.UTF_8)
        if (!content.toByteArray(Charsets.UTF_8).contentEquals(bytes)) {
            return ToolOutcome("待编辑文件不是有效的 UTF-8 文本，edit_file 无法安全替换。", true)
        }
        val edit = ContainerFiles.applyEdit(content, oldText, newText, replaceAll)
        if (edit.error != null || edit.content == null) {
            return ToolOutcome(edit.error ?: "编辑失败", true)
        }
        val updatedBytes = edit.content.toByteArray(Charsets.UTF_8)
        if (updatedBytes.size > ContainerFiles.WRITE_MAX_BYTES) {
            return ToolOutcome("编辑后的文件过大（${updatedBytes.size} 字节），超过单次写入上限。", true)
        }
        for (command in ContainerFiles.writeCommands(guest, edit.content, append = false)) {
            val result = linux.run(command, 30_000L)
            if (result.exitCode != 0) {
                val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
                return ToolOutcome("保存编辑结果失败：" + cleaned + "\n" + reason.take(600), true)
            }
        }
        return ToolOutcome(
            "已在容器内编辑 " + cleaned + "：替换 " + edit.count + " 处（" +
                oldText.length + " 字符 → " + newText.length + " 字符）",
        )
    }

    override suspend fun listDir(path: String): ToolOutcome {
        val cleaned = path.trim().ifEmpty { "." }
        val guest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：" + cleaned + "，目录操作只能位于容器工作目录 /root 内。", true)
        val result = linux.run(ContainerFiles.listCommand(guest), 20_000L)
        if (result.exitCode != 0) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("列出目录失败：" + cleaned + "\n" + reason.take(600), true)
        }
        return ToolOutcome(result.output.trim().ifEmpty { "目录为空：" + cleaned }.take(outputLimit))
    }

    override suspend fun makeDir(path: String): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        val guest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：" + cleaned + "，只能创建容器工作目录 /root 下的文件夹。", true)
        return runPathAction("创建文件夹失败：", "已创建文件夹：", cleaned, ContainerFiles.makeDirCommand(guest))
    }

    override suspend fun copyPath(source: String, destination: String, recursive: Boolean): ToolOutcome {
        val srcRaw = source.trim()
        val dstRaw = destination.trim()
        if (srcRaw.isEmpty() || dstRaw.isEmpty()) return ToolOutcome("源路径和目标路径都不能为空", true)
        val src = ContainerFiles.resolveWorkPath(srcRaw)
            ?: return ToolOutcome("源路径不合法：" + srcRaw + "，只能操作容器工作目录 /root 下的路径。", true)
        val dst = ContainerFiles.resolveWorkPath(dstRaw)
            ?: return ToolOutcome("目标路径不合法：" + dstRaw + "，只能操作容器工作目录 /root 下的路径。", true)
        if (src == ContainerFiles.HOME) {
            return ToolOutcome("不能直接复制整个工作目录 /root，请指定具体的文件或子目录。", true)
        }
        return runPathAction(
            "复制失败：",
            "已在容器内复制：" + srcRaw + " → " + dstRaw,
            srcRaw,
            ContainerFiles.copyCommand(src, dst, recursive),
        )
    }

    override suspend fun movePath(source: String, destination: String): ToolOutcome {
        val srcRaw = source.trim()
        val dstRaw = destination.trim()
        if (srcRaw.isEmpty() || dstRaw.isEmpty()) return ToolOutcome("源路径和目标路径都不能为空", true)
        val src = ContainerFiles.resolveWorkPath(srcRaw)
            ?: return ToolOutcome("源路径不合法：" + srcRaw + "，只能操作容器工作目录 /root 下的路径。", true)
        val dst = ContainerFiles.resolveWorkPath(dstRaw)
            ?: return ToolOutcome("目标路径不合法：" + dstRaw + "，只能操作容器工作目录 /root 下的路径。", true)
        if (src == ContainerFiles.HOME || dst == ContainerFiles.HOME) {
            return ToolOutcome("不能移动或覆盖整个工作目录 /root。", true)
        }
        return runPathAction(
            "移动失败：",
            "已在容器内移动：" + srcRaw + " → " + dstRaw,
            srcRaw,
            ContainerFiles.moveCommand(src, dst),
        )
    }

    override suspend fun deletePath(path: String, recursive: Boolean): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        val guest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：" + cleaned + "，只能删除容器工作目录 /root 下的路径。", true)
        if (guest == ContainerFiles.HOME) {
            return ToolOutcome("不能删除容器工作目录 /root 本身。", true)
        }
        return runPathAction(
            "删除失败：",
            "已在容器内删除：" + cleaned,
            cleaned,
            ContainerFiles.deleteCommand(guest, recursive),
        )
    }

    private suspend fun runPathAction(
        failurePrefix: String,
        successText: String,
        label: String,
        command: String,
    ): ToolOutcome {
        val result = linux.run(command, 30_000L)
        if (result.exitCode != 0) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome(failurePrefix + label + "\n" + reason.take(600), true)
        }
        return ToolOutcome(successText)
    }

    override suspend fun httpRequest(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): ToolOutcome {
        val verb = method.trim().uppercase(Locale.ROOT)
        if (verb != "GET" && verb != "POST") {
            return ToolOutcome("只允许 GET 或 POST：" + verb, true)
        }
        ContainerHttp.validateHeaders(headers)?.let { return ToolOutcome(it, true) }
        val bodySize = body?.toByteArray(Charsets.UTF_8)?.size ?: 0
        if (bodySize > ContainerHttp.MAX_REQUEST_BODY_BYTES) {
            return ToolOutcome(
                "请求正文过大（" + bodySize + " 字节），单次最多 " + ContainerHttp.MAX_REQUEST_BODY_BYTES + " 字节。",
                true,
            )
        }
        var current = parseHttpUri(url)
            ?: return ToolOutcome("地址不合法：" + url, true)
        if (!isAllowedHttpUri(current)) {
            return ToolOutcome("不允许访问本机或内网地址：" + (current.host ?: url), true)
        }
        var currentMethod = verb
        var currentBody = body
        var hops = 0
        while (true) {
            val (response, error) = containerHttpOnce(current.toString(), currentMethod, currentBody, headers)
            if (response == null) {
                return ToolOutcome("请求失败：" + error.ifEmpty { "未知原因" }, true)
            }
            val location = response.location
            if (response.status in redirectCodes && !location.isNullOrBlank()) {
                if (hops >= maxRedirects) return ToolOutcome("重定向次数过多", true)
                val next = runCatching { current.resolve(location.trim()) }.getOrNull()
                if (next == null || !isAllowedHttpUri(next)) {
                    return ToolOutcome("重定向目标不在允许范围：" + (next?.host ?: "无效地址"), true)
                }
                if (response.status == 303 || (response.status in 301..302 && currentMethod == "POST")) {
                    currentMethod = "GET"
                    currentBody = null
                }
                current = next
                hops++
                continue
            }
            return ToolOutcome(
                "HTTP " + response.status + "\n" + response.body.take(outputLimit),
                response.status !in 200..299,
            )
        }
    }

    /** 在容器里执行一次 HTTP 请求并解析结果；重定向由上层逐跳校验 */
    private suspend fun containerHttpOnce(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): Pair<ContainerHttpResponse?, String> {
        linux.ensureCurl()
        val script = ContainerHttp.buildCommand(url, method, body, headers)
        val result = linux.run(script, 60_000L)
        val parsed = ContainerHttp.parseOutput(result.output)
        if (parsed != null) return parsed to ""
        val detail = result.output.replace("__RIOLU_ERROR__", "").trim()
            .ifEmpty { "退出码 " + result.exitCode }
        return null to detail.take(800)
    }

    private fun parseHttpUri(value: String): URI? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        return uri
    }

    private fun isAllowedHttpUri(uri: URI): Boolean {
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host ?: return false
        if (UrlGuard.isBlockedHostName(host)) return false
        return !UrlGuard.isBlockedLiteralHost(host)
    }

    override suspend fun apkTool(action: String, packages: String): ToolOutcome {
        val verb = action.trim().lowercase()
        val raw = packages.trim()
        val tokens = if (raw.isEmpty()) emptyList() else raw.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val validName = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]*$")
        val command: String
        val timeout: Long
        when (verb) {
            "search" -> {
                if (tokens.isEmpty()) return ToolOutcome("请在 packages 里填写要搜索的关键词，例如 curl 或 postgresql", true)
                val bad = tokens.firstOrNull { !validName.matches(it) }
                if (bad != null) return ToolOutcome("搜索关键词不合法：" + bad, true)
                command = "apk search -q " + tokens.joinToString(" ")
                timeout = 60_000L
            }

            "info" -> {
                if (tokens.isEmpty()) return ToolOutcome("请在 packages 里填写要查看的包名", true)
                val bad = tokens.firstOrNull { !validName.matches(it) }
                if (bad != null) return ToolOutcome("包名不合法：" + bad, true)
                command = "apk info -a " + tokens.joinToString(" ")
                timeout = 60_000L
            }

            "list" -> {
                command = if (tokens.isEmpty()) {
                    "apk info -v"
                } else {
                    val bad = tokens.firstOrNull { !validName.matches(it) }
                    if (bad != null) return ToolOutcome("包名不合法：" + bad, true)
                    "apk info -e " + tokens.joinToString(" ")
                }
                timeout = 60_000L
            }

            "install" -> {
                if (tokens.isEmpty()) return ToolOutcome("请在 packages 里填写要安装的包名，例如 curl 或 git", true)
                val bad = tokens.firstOrNull { !validName.matches(it) }
                if (bad != null) return ToolOutcome("包名不合法：" + bad, true)
                command = "apk add --no-cache " + tokens.joinToString(" ")
                timeout = 240_000L
            }

            "update" -> {
                command = "apk update"
                timeout = 120_000L
            }

            else -> return ToolOutcome("不支持的 action：" + action + "，可用 search / info / list / install / update", true)
        }
        val result = linux.run(command, timeout)
        val body = result.output.trim().ifEmpty { "（没有输出）" }
        val prefix = if (verb == "install" && result.exitCode == 0) {
            "安装完成，可以重新执行刚才缺少命令的操作。\n"
        } else {
            ""
        }
        return ToolOutcome(
            output = prefix + "退出码 " + result.exitCode + "\n" + body.take(outputLimit),
            isError = result.exitCode != 0,
        )
    }

    override suspend fun memoryTool(
        action: String,
        content: String,
        query: String,
        id: Long,
        limit: Int,
        kind: String,
        minScore: Double,
    ): ToolOutcome {
        val verb = action.trim().lowercase()
        if (!linux.isReady()) {
            return ToolOutcome("本地 Linux 环境还没装好，请先在「我的 → Linux 环境」里下载安装。", true)
        }
        if (!linux.ensureProvisioned()) {
            return ToolOutcome(
                "容器记忆库还没准备好：" + (linux.provisionError() ?: "PostgreSQL 初始化未完成，请检查网络后重试。"),
                true,
            )
        }
        val count = limit.coerceIn(1, 20)
        val sql: String
        var tupleOnly = true
        var storedKind = "fact"
        var storedImportance = 0.5
        when (verb) {
            "store" -> {
                val text = MemoryRanking.normalizeContent(content)
                if (text.isEmpty()) return ToolOutcome("store 需要提供 content（要记住的内容）", true)
                if (text.length > 4000) return ToolOutcome("记忆内容过长（${text.length} 字），请压缩到 4000 字以内。", true)
                storedKind = MemoryRanking.normalizeKind(kind, text)
                storedImportance = MemoryRanking.inferImportance(text, storedKind)
                val lit = sqlLiteral(text)
                val vec = MemoryVector.literal(text)
                val hash = MemoryRanking.contentHash(text)
                val imp = String.format(Locale.US, "%.3f", storedImportance)
                sql = buildStoreSql(text, storedKind, storedImportance)
            }

            "search" -> {
                val text = query.trim()
                if (text.isEmpty()) return ToolOutcome("search 需要提供 query（要检索的问题或关键词）", true)
                val kindFilter = MemoryRanking.normalizeKindFilter(kind)
                val candidateLimit = (count * 6).coerceIn(20, 80)
                val vec = MemoryVector.literal(text)
                val where = if (kindFilter.isEmpty()) "active" else "active AND kind = '$kindFilter'"
                sql = "SELECT id, round((1 - (embedding <=> '$vec'::vector))::numeric, 4), kind, " +
                    "round(importance::numeric, 2), round((extract(epoch from created_at) * 1000)::numeric)::bigint, " +
                    "access_count, replace(replace(replace(content, E'\\t', ' '), chr(10), ' '), chr(13), ' ') " +
                    "FROM riolu_memories WHERE $where ORDER BY embedding <=> '$vec'::vector LIMIT $candidateLimit;"
            }

            "recent" -> {
                sql = "SELECT id, round(extract(epoch from created_at))::bigint, kind, round(importance::numeric, 2), " +
                    "replace(replace(replace(content, E'\\t', ' '), chr(10), ' '), chr(13), ' ') " +
                    "FROM riolu_memories WHERE active ORDER BY id DESC LIMIT $count;"
            }

            "delete" -> {
                if (id <= 0L) return ToolOutcome("delete 需要提供有效的记忆编号 id", true)
                sql = "DELETE FROM riolu_memories WHERE id = " + id + " RETURNING id;"
            }

            "status" -> {
                sql = "SELECT count(*), count(*) FILTER (WHERE active), " +
                    "COALESCE(to_char(max(updated_at), 'YYYY-MM-DD'), '-') FROM riolu_memories;"
                tupleOnly = true
            }

            else -> return ToolOutcome("不支持的 action：" + action + "，可用 store / search / recent / status / delete", true)
        }
        val result = memoryDbMutex.withLock {
            linux.runUnprivileged(ContainerProvision.queryScript(sql, tupleOnly), 60_000L)
        }
        if (result.exitCode != 0) {
            val detail = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("记忆库操作失败：" + detail.take(1200), true)
        }
        val rows = result.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return when (verb) {
            "store" -> {
                val row = rows.lastOrNull() ?: return ToolOutcome("写入成功，但没有返回记忆编号", false)
                val parts = row.split('\t', limit = 2)
                val newId = parts[0]
                val merged = parts.getOrNull(1) == "merged"
                val actionText = if (merged) "已与已有记忆 #$newId 合并强化" else "已存入记忆 #$newId"
                ToolOutcome("$actionText（类型 $storedKind，重要度 ${String.format(Locale.US, "%.2f", storedImportance)}，PostgreSQL 向量库已保存）")
            }

            "delete" -> {
                if (rows.isEmpty()) ToolOutcome("没有找到编号为 " + id + " 的记忆，可能已被删除。", true)
                else ToolOutcome("已删除记忆 #" + id)
            }

            "status" -> {
                val parts = rows.lastOrNull()?.split('\t') ?: emptyList()
                val total = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                val active = parts.getOrNull(1)?.toLongOrNull() ?: total
                val last = parts.getOrNull(2) ?: "-"
                ToolOutcome("容器记忆库已连接：PostgreSQL + pgvector，有效记忆 $active 条（累计记录 $total 条，最近更新 $last）。")
            }

            "search" -> {
                if (rows.isEmpty()) return ToolOutcome("记忆库里没有找到与「" + query.trim() + "」相关的记忆。")
                val nowMillis = System.currentTimeMillis()
                val records = rows.mapNotNull { line ->
                    val parts = line.split('\t', limit = 7)
                    if (parts.size < 7) return@mapNotNull null
                    val recordId = parts[0].toLongOrNull() ?: return@mapNotNull null
                    MemoryRecord(
                        id = recordId,
                        content = parts[6],
                        vectorScore = parts[1].toDoubleOrNull() ?: 0.0,
                        kind = parts[2].ifBlank { "fact" },
                        importance = parts[3].toDoubleOrNull() ?: 0.5,
                        createdAtMillis = parts[4].toLongOrNull() ?: 0L,
                        accessCount = parts[5].toIntOrNull() ?: 0,
                    )
                }
                val floor = minScore.coerceIn(0.0, 1.0)
                val hits = MemoryRanking.rank(query.trim(), records, count, nowMillis, floor)
                if (hits.isEmpty()) {
                    return ToolOutcome(
                        "没有找到综合得分不低于 " + String.format(Locale.US, "%.2f", floor) +
                            " 的记忆；可以降低 min_score 或换个关键词。",
                    )
                }
                val text = hits.joinToString("\n") { hit ->
                    val finalScore = String.format(Locale.US, "%.3f", hit.finalScore)
                    val vectorScore = String.format(Locale.US, "%.3f", hit.record.vectorScore)
                    "• [#" + hit.record.id + " 综合 " + finalScore + " · 向量 " + vectorScore +
                        " · " + hit.record.kind + "] " + hit.record.content
                }
                ToolOutcome("找到 ${hits.size} 条相关记忆（综合向量、关键词、关键标识与时间因素排序）：\n" + text.take(outputLimit))
            }

            else -> {
                if (rows.isEmpty()) return ToolOutcome("记忆库还是空的，可以先调用 memory 的 store 保存内容。")
                val nowSec = System.currentTimeMillis() / 1000L
                val text = rows.map { line ->
                    val parts = line.split('\t', limit = 5)
                    if (parts.size >= 5) {
                        val minutes = ((nowSec - (parts[1].toLongOrNull() ?: nowSec)).coerceAtLeast(0L)) / 60L
                        "[#" + parts[0] + " · " + parts[2] + " · " + minutes + " 分钟前] " + parts[4]
                    } else {
                        line
                    }
                }.joinToString("\n")
                ToolOutcome("最近 ${rows.size} 条记忆：\n" + text.take(outputLimit))
            }
        }
    }

    override suspend fun memoryStoreBatch(drafts: List<MemoryDraft>): ToolOutcome {
        if (!linux.isReady()) {
            return ToolOutcome("本地 Linux 环境还没装好，暂时无法写入记忆。", true)
        }
        if (!linux.ensureProvisioned()) {
            return ToolOutcome(
                "容器记忆库还没准备好：" + (linux.provisionError() ?: "PostgreSQL 初始化未完成。"),
                true,
            )
        }
        val statements = drafts.take(20).mapNotNull { draft ->
            val text = MemoryRanking.normalizeContent(draft.content)
            if (text.isEmpty() || text.length > 4000) return@mapNotNull null
            val kind = MemoryRanking.normalizeKind(draft.kind, text)
            val importance = draft.importance.coerceIn(0.1, 1.0)
            buildStoreSql(text, kind, importance)
        }
        if (statements.isEmpty()) return ToolOutcome("没有需要写入的有效记忆。", true)
        val batchSql = statements.joinToString("\n")
        val result = memoryDbMutex.withLock {
            linux.runUnprivileged(ContainerProvision.queryScript(batchSql, true), 90_000L)
        }
        if (result.exitCode != 0) {
            val detail = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("写入记忆失败：" + detail.take(1200), true)
        }
        val rows = result.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val inserted = rows.count { it.substringAfterLast('\t') == "inserted" }
        val merged = rows.count { it.substringAfterLast('\t') == "merged" }
        return ToolOutcome("自动记忆写入完成：新增 $inserted 条，合并强化 $merged 条。")
    }

    /** 单条记忆写入 SQL：同指纹或高相似度记忆合并强化，否则插入新记录 */
    private fun buildStoreSql(text: String, kind: String, importance: Double): String {
        val lit = sqlLiteral(text)
        val vec = MemoryVector.literal(text)
        val hash = MemoryRanking.contentHash(text)
        val imp = String.format(Locale.US, "%.3f", importance.coerceIn(0.1, 1.0))
        return """
            WITH candidate AS (
              SELECT id, sim FROM (
                (SELECT id, (1 - (embedding <=> '$vec'::vector))::float8 AS sim
                   FROM riolu_memories WHERE active
                  ORDER BY embedding <=> '$vec'::vector LIMIT 3)
                UNION
                (SELECT id, 1.0::float8 AS sim FROM riolu_memories
                  WHERE active AND content_hash = '$hash' LIMIT 1)
              ) c LIMIT 4
            ),
            updated AS (
              UPDATE riolu_memories m
                 SET content = CASE WHEN char_length($lit) > char_length(m.content) THEN $lit ELSE m.content END,
                     embedding = CASE WHEN char_length($lit) > char_length(m.content) THEN '$vec'::vector ELSE m.embedding END,
                     content_hash = CASE WHEN char_length($lit) > char_length(m.content) THEN '$hash' ELSE m.content_hash END,
                     kind = CASE WHEN char_length($lit) > char_length(m.content) THEN '$kind' ELSE m.kind END,
                     importance = LEAST(1.0, GREATEST(m.importance, $imp) + 0.05),
                     access_count = m.access_count + 1,
                     last_accessed = now(),
                     updated_at = now()
                FROM candidate c
               WHERE m.id = c.id AND (m.content_hash = '$hash' OR c.sim >= 0.94)
            RETURNING m.id
            ),
            inserted AS (
              INSERT INTO riolu_memories(content, embedding, kind, importance, content_hash)
              SELECT $lit, '$vec'::vector, '$kind', $imp, '$hash'
               WHERE NOT EXISTS (SELECT 1 FROM updated)
            RETURNING id
            )
            SELECT id || E'\t' || 'merged' AS info FROM updated
            UNION ALL
            SELECT id || E'\t' || 'inserted' AS info FROM inserted;
        """.trimIndent()
    }

    override suspend fun webSearch(
        query: String,
        engine: String,
        limit: Int,
        site: String,
        fetchTop: Int,
    ): ToolOutcome {
        val text = query.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return ToolOutcome("搜索关键词不能为空", true)
        if (text.length > 2000) return ToolOutcome("搜索关键词过长，请提炼到 2000 字符以内", true)
        val cleanSite = WebSearchOptimizer.normalizeSite(site)
            ?: return ToolOutcome("site 不合法：" + site + "，请填写域名，例如 github.com", true)
        val count = limit.coerceIn(1, 10)
        val topPages = fetchTop.coerceIn(0, 3)
        val config = searchProviders.current().normalized()
        val provider = resolveSearchProvider(engine, text, config)
        if (provider !in ALL_SEARCH_PROVIDERS) {
            return ToolOutcome("不支持的 engine：" + engine + "，可用 auto / bing / searxng / tavily / bocha / douyin / github", true)
        }
        if (provider == SearchProviderConfig.PRIMARY_SEARXNG && config.searxngUrl.isBlank()) {
            return ToolOutcome("尚未配置 SearXNG 地址，请先在「我的 → 搜索服务」填写实例地址。", true)
        }
        if (provider == SearchProviderConfig.PRIMARY_TAVILY && config.tavilyKey.isBlank()) {
            return ToolOutcome("尚未配置 Tavily API Key，请先在「我的 → 搜索服务」填写。", true)
        }
        if (provider == SearchProviderConfig.PRIMARY_BOCHA && config.bochaKey.isBlank()) {
            return ToolOutcome("尚未配置博查 API Key，请先在「我的 → 搜索服务」填写。", true)
        }
        val configFingerprint = when (provider) {
            SearchProviderConfig.PRIMARY_SEARXNG -> "searxng:" + config.searxngUrl
            SearchProviderConfig.PRIMARY_TAVILY -> "tavily:" + if (config.tavilyKey.isNotBlank()) "1" else "0"
            SearchProviderConfig.PRIMARY_BOCHA -> "bocha:" + if (config.bochaKey.isNotBlank()) "1" else "0"
            else -> provider
        }
        val cacheKey = searchCacheKey(
            listOf(provider, text, cleanSite, count.toString(), topPages.toString(), configFingerprint),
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
                SearchProviderConfig.PRIMARY_SEARXNG -> searchSearxng(text, cleanSite, count, topPages, config)
                SearchProviderConfig.PRIMARY_TAVILY -> searchTavily(text, cleanSite, count, topPages, config)
                SearchProviderConfig.PRIMARY_BOCHA -> searchBocha(text, cleanSite, count, topPages, config)
                else -> searchBing(text, cleanSite, count, topPages)
            }
            val finalOutcome = if (outcome.isError && provider in OPTIONAL_WEB_PROVIDERS) {
                val fallback = searchBing(text, cleanSite, count, topPages)
                if (!fallback.isError) {
                    ToolOutcome(
                        outcome.output.lineSequence().firstOrNull().orEmpty() +
                            "\n" + SearchProviderConfig.labelOf(provider) + "不可用，已自动回退必应搜索：\n\n" +
                            fallback.output,
                    )
                } else {
                    outcome
                }
            } else {
                outcome
            }
            if (!finalOutcome.isError && topPages == 0 && finalOutcome.output.isNotBlank()) {
                writeSearchCache(cacheKey, finalOutcome.output)
            }
            finalOutcome
        } catch (error: Throwable) {
            ToolOutcome("网页搜索失败：" + (error.message ?: "未知原因"), true)
        }
    }

    override suspend fun webFetch(
        url: String,
        query: String,
        offset: Int,
        maxChars: Int,
    ): ToolOutcome {
        val cleaned = url.trim()
        if (cleaned.isEmpty()) return ToolOutcome("url 不能为空", true)
        val uri = parseHttpUri(cleaned) ?: return ToolOutcome("地址不合法：" + url, true)
        if (!isAllowedHttpUri(uri)) return ToolOutcome("不允许访问本机或内网地址：" + (uri.host ?: url), true)
        val limit = maxChars.coerceIn(500, 12_000)
        val start = offset.coerceAtLeast(0)
        val html = try {
            fetchPublicTextRetry(cleaned, mapOf("User-Agent" to mobileUserAgent, "Accept" to "text/html,application/xhtml+xml"))
        } catch (error: Throwable) {
            return ToolOutcome("网页抓取失败：" + (error.message ?: "未知原因"), true)
        }
        if (html.indexOf('\u0000') >= 0) {
            return ToolOutcome("目标地址返回的内容不是可读文本网页，无法提取正文。", true)
        }
        val readable = WebPageExtractor.readableText(html)
        if (readable.isBlank()) {
            return ToolOutcome("网页没有提取到可读正文（可能需要登录、由脚本动态渲染或禁止抓取）。", true)
        }
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)?.groupValues?.get(1)?.let { WebSearchParser.cleanText(it) }.orEmpty()
        val focus = query.replace(Regex("\\s+"), " ").trim()
        if (focus.isNotEmpty()) {
            val excerpt = WebPageExtractor.extract(html, focus, maxPassages = 3, maxChars = limit)
            if (excerpt.isNotBlank()) {
                return ToolOutcome(
                    "网页：" + cleaned + (if (title.isNotBlank()) "\n标题：" + title else "") +
                        "\n正文共 " + readable.length + " 字符（已按问题提取相关片段）：\n\n" + excerpt,
                )
            }
        }
        if (start >= readable.length) {
            return ToolOutcome("offset=$start 已超出正文长度（共 ${readable.length} 字符）。")
        }
        val end = (start + limit).coerceAtMost(readable.length)
        val chunk = readable.substring(start, end)
        val remaining = readable.length - end
        val header = buildString {
            append("网页：").append(cleaned)
            if (title.isNotBlank()) append("\n标题：").append(title)
            append("\n正文位置：").append(start).append("-").append(end).append(" / ").append(readable.length).append(" 字符")
            if (remaining > 0) append("（还有 ").append(remaining).append(" 字符，继续读取请传 offset=").append(end).append("）")
        }
        return ToolOutcome(header + "\n\n" + chunk)
    }

    override suspend fun searchAndFetch(
        query: String,
        engine: String,
        limit: Int,
        site: String,
        fetchTop: Int,
    ): ToolOutcome {
        val top = fetchTop.coerceIn(1, 3)
        val count = limit.coerceIn(1, 8)
        val outcome = webSearch(
            query = query,
            engine = engine,
            limit = count,
            site = site,
            fetchTop = top,
        )
        if (outcome.isError) return outcome
        return ToolOutcome("搜索并读取正文：\n" + outcome.output)
    }

    private fun resolveSearchProvider(requestedRaw: String, text: String, config: SearchProviderConfig): String {
        val requested = requestedRaw.trim().lowercase(Locale.ROOT).ifEmpty { SearchProviderConfig.PRIMARY_AUTO }
        if (requested != SearchProviderConfig.PRIMARY_AUTO) return requested
        val vertical = WebSearchOptimizer.detectEngine(SearchProviderConfig.PRIMARY_AUTO, text)
        if (vertical == SearchProviderConfig.PRIMARY_GITHUB || vertical == SearchProviderConfig.PRIMARY_DOUYIN) {
            return vertical
        }
        val primary = config.normalized().primary
        if (primary == SearchProviderConfig.PRIMARY_SEARXNG && config.searxngUrl.isNotBlank()) return primary
        if (primary == SearchProviderConfig.PRIMARY_TAVILY && config.tavilyKey.isNotBlank()) return primary
        if (primary == SearchProviderConfig.PRIMARY_BOCHA && config.bochaKey.isNotBlank()) return primary
        if (primary == SearchProviderConfig.PRIMARY_BING) return primary
        return config.preferredConfiguredProvider() ?: SearchProviderConfig.PRIMARY_BING
    }

    private suspend fun searchBing(
        text: String,
        site: String,
        count: Int,
        topPages: Int,
    ): ToolOutcome {
        val baseQueries = WebSearchOptimizer.buildQueries(text)
        val queries = baseQueries.map { WebSearchOptimizer.applySite(it, site) }.distinct()
        val candidateLimit = (count * 2).coerceIn(5, 20)
        val attempts = coroutineScope {
            queries.map { item ->
                async { runCatching { bingSearch(item, candidateLimit) } }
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

    private suspend fun searchSearxng(
        text: String,
        site: String,
        count: Int,
        topPages: Int,
        config: SearchProviderConfig,
    ): ToolOutcome {
        val base = config.searxngUrl.trim().trimEnd('/').let { if (it.endsWith("/search")) it else "$it/search" }
        val baseUri = parseHttpUri(base) ?: return ToolOutcome("SearXNG 地址不合法：" + config.searxngUrl, true)
        if (!isAllowedHttpUri(baseUri)) return ToolOutcome("SearXNG 地址不在允许范围：" + (baseUri.host ?: ""), true)
        val queries = WebSearchOptimizer.buildQueries(text).map { WebSearchOptimizer.applySite(it, site) }.distinct()
        val candidateLimit = (count * 2).coerceIn(5, 20)
        val headers = buildMap {
            put("Accept", "application/json")
            put("User-Agent", mobileUserAgent)
            if (config.searxngKey.isNotBlank()) put("Authorization", "Bearer " + config.searxngKey)
        }
        val attempts = coroutineScope {
            queries.map { item ->
                async {
                    runCatching {
                        val url = base + "?q=" + encode(item) + "&format=json&language=zh-CN&safesearch=1"
                        val json = fetchPublicTextRetry(url, headers)
                        WebSearchParser.parseSearxngJson(json, candidateLimit)
                    }
                }
            }.awaitAll()
        }
        val lists = attempts.mapNotNull { it.getOrNull() }
        if (lists.isEmpty() && attempts.any { it.isFailure }) {
            val detail = attempts.firstNotNullOfOrNull { it.exceptionOrNull()?.message } ?: "未知原因"
            val hint = if (detail.contains("403")) {
                "（SearXNG 实例可能未启用 JSON 格式，请在 settings.yml 的 search.formats 中加入 json）"
            } else {
                ""
            }
            return ToolOutcome("SearXNG 搜索失败：$detail$hint", true)
        }
        val hits = WebSearchOptimizer.rank(text, lists, count)
        if (hits.isEmpty()) {
            return ToolOutcome("在 SearXNG 没有找到「$text」的相关结果，可以换关键词或检查实例配置。")
        }
        val excerpts = fetchExcerpts(hits, topPages, text)
        return ToolOutcome(
            "SearXNG 搜索「$text」共 ${hits.size} 条结果，已去重并重排：\n\n" + formatHitsBody(hits, excerpts),
        )
    }

    private suspend fun searchTavily(
        text: String,
        site: String,
        count: Int,
        topPages: Int,
        config: SearchProviderConfig,
    ): ToolOutcome {
        val payload = JSONObject()
            .put("query", text)
            .put("search_depth", "basic")
            .put("max_results", count)
            .put("topic", "general")
            .put("include_answer", false)
            .put("include_raw_content", false)
            .put("include_published_date", true)
        if (site.isNotBlank()) payload.put("include_domains", JSONArray().put(site))
        val json = try {
            fetchPublicTextRetry(
                url = "https://api.tavily.com/search",
                headers = mapOf(
                    "Authorization" to "Bearer " + config.tavilyKey,
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                    "User-Agent" to "RioluVPN",
                ),
                method = "POST",
                body = payload.toString(),
                attempts = 1,
            )
        } catch (error: Throwable) {
            return ToolOutcome("Tavily 搜索失败：" + (error.message ?: "未知原因") + "（请检查 API Key、额度或网络）", true)
        }
        val hits = WebSearchOptimizer.rank(text, listOf(WebSearchParser.parseTavilyJson(json, count)), count)
        if (hits.isEmpty()) {
            return ToolOutcome("Tavily 没有找到「$text」的相关结果，或 API Key/额度异常。")
        }
        val excerpts = fetchExcerpts(hits, topPages, text)
        return ToolOutcome(
            "Tavily 搜索「$text」共 ${hits.size} 条结果，已去重并重排：\n\n" + formatHitsBody(hits, excerpts),
        )
    }

    private suspend fun searchBocha(
        text: String,
        site: String,
        count: Int,
        topPages: Int,
        config: SearchProviderConfig,
    ): ToolOutcome {
        val query = WebSearchOptimizer.applySite(text, site)
        val payload = JSONObject()
            .put("query", query)
            .put("count", count)
            .put("freshness", "noLimit")
            .put("summary", true)
        val json = try {
            fetchPublicTextRetry(
                url = "https://api.bocha.cn/v1/web-search",
                headers = mapOf(
                    "Authorization" to "Bearer " + config.bochaKey,
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                    "User-Agent" to "RioluVPN",
                ),
                method = "POST",
                body = payload.toString(),
                attempts = 1,
            )
        } catch (error: Throwable) {
            return ToolOutcome("博查搜索失败：" + (error.message ?: "未知原因") + "（请检查 API Key、额度或网络）", true)
        }
        val hits = WebSearchOptimizer.rank(text, listOf(WebSearchParser.parseBochaJson(json, count)), count)
        if (hits.isEmpty()) {
            return ToolOutcome("博查没有找到「$text」的相关结果，或 API Key/额度异常。")
        }
        val excerpts = fetchExcerpts(hits, topPages, text)
        return ToolOutcome(
            "博查搜索「$text」共 ${hits.size} 条结果，已去重并重排：\n\n" + formatHitsBody(hits, excerpts),
        )
    }

    private suspend fun searchGithub(text: String, count: Int, topPages: Int): ToolOutcome {
        val candidateLimit = (count * 2).coerceIn(5, 20)
        val url = "https://api.github.com/search/repositories?q=" + encode(text) +
            "&sort=stars&order=desc&per_page=" + candidateLimit
        val json = try {
            fetchPublicTextRetry(
                url = url,
                headers = mapOf(
                    "Accept" to "application/vnd.github+json",
                    "User-Agent" to "RioluVPN",
                ),
            )
        } catch (error: Throwable) {
            return ToolOutcome(
                "GitHub 搜索失败：" + (error.message ?: "未知原因") +
                    "。未认证的 GitHub Search API 约每分钟 10 次，请稍后再试；普通仓库访问可改用网页搜索。",
                true,
            )
        }
        val hits = WebSearchOptimizer.rank(text, listOf(WebSearchParser.parseGitHub(json, candidateLimit)), count)
        if (hits.isEmpty()) {
            return ToolOutcome("在 GitHub 开源搜索没有找到「" + text + "」的相关仓库，可以换个关键词再试。")
        }
        val excerpts = fetchExcerpts(hits, topPages, text)
        return ToolOutcome(
            "GitHub 开源搜索「" + text + "」共 " + hits.size + " 条结果，已去重并重排：\n\n" +
                formatHitsBody(hits, excerpts),
        )
    }

    private suspend fun searchDouyin(
        text: String,
        site: String,
        count: Int,
        topPages: Int,
    ): ToolOutcome {
        val candidateLimit = (count * 2).coerceIn(5, 20)
        val page = runCatching {
            fetchPublicTextRetry(
                url = "https://www.douyin.com/search/" + encode(text),
                headers = mapOf("User-Agent" to mobileUserAgent, "Accept" to "text/html,application/xhtml+xml"),
            )
        }.getOrNull().orEmpty()
        val directHits = WebSearchOptimizer.rank(
            text,
            listOf(WebSearchParser.parseDouyinHtml(page, candidateLimit)),
            count,
        )
        if (directHits.isNotEmpty()) {
            val excerpts = fetchExcerpts(directHits, topPages, text)
            return ToolOutcome(
                "抖音搜索「" + text + "」共 " + directHits.size + " 条结果，已去重并重排：\n\n" +
                    formatHitsBody(directHits, excerpts),
            )
        }
        val fallbackQuery = "site:" + site.ifBlank { "douyin.com" } + " " + text
        val fallback = runCatching { bingSearch(fallbackQuery, candidateLimit) }.getOrElse { emptyList() }
        val hits = WebSearchOptimizer.rank(text, listOf(fallback), count)
        if (hits.isEmpty()) {
            return ToolOutcome(
                "抖音网页端当前需要登录/风控校验，没有拿到搜索结果。可以改用 web_search 搜索「" +
                    text + " 抖音」相关内容。",
                true,
            )
        }
        val excerpts = fetchExcerpts(hits, topPages, text)
        return ToolOutcome(
            "抖音网页端需要登录校验，未直接返回结果；以下是必应对抖音内容的站内检索（共 " +
                hits.size + " 条，已去重并重排）：\n\n" + formatHitsBody(hits, excerpts),
        )
    }

    private suspend fun bingSearch(query: String, limit: Int): List<WebSearchHit> {
        val rss = runCatching {
            fetchPublicTextRetry(
                url = "https://www.bing.com/search?q=" + encode(query) + "&format=rss&count=" + limit +
                    "&setmkt=zh-CN&setlang=zh-CN",
                headers = mapOf(
                    "User-Agent" to mobileUserAgent,
                    "Accept" to "application/rss+xml, application/xml, text/xml, */*",
                ),
            )
        }.getOrNull()
        val fromRss = rss?.let { WebSearchParser.parseBingRss(it, limit) }.orEmpty()
        if (fromRss.isNotEmpty()) return fromRss
        val html = fetchPublicTextRetry(
            url = "https://www.bing.com/search?q=" + encode(query) + "&setlang=zh-hans",
            headers = mapOf(
                "User-Agent" to mobileUserAgent,
                "Accept" to "text/html,application/xhtml+xml",
            ),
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
                    runCatching {
                        val html = fetchPublicTextRetry(
                            url = hit.url,
                            headers = mapOf(
                                "User-Agent" to mobileUserAgent,
                                "Accept" to "text/html,application/xhtml+xml",
                            ),
                            attempts = 1,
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

    private suspend fun fetchPublicTextRetry(
        url: String,
        headers: Map<String, String>,
        method: String = "GET",
        body: String? = null,
        attempts: Int = 2,
    ): String {
        var last: Throwable? = null
        val total = attempts.coerceAtLeast(1)
        for (index in 0 until total) {
            try {
                return fetchPublicText(url, headers, method, body)
            } catch (error: Throwable) {
                last = error
                if (index < total - 1) delay(700L)
            }
        }
        throw last ?: IllegalStateException("请求失败")
    }

    private suspend fun fetchPublicText(
        url: String,
        headers: Map<String, String>,
        method: String = "GET",
        body: String? = null,
    ): String {
        ContainerHttp.validateHeaders(headers)?.let { throw IllegalArgumentException(it) }
        val bodyBytes = body?.toByteArray(Charsets.UTF_8)?.size ?: 0
        if (bodyBytes > ContainerHttp.MAX_REQUEST_BODY_BYTES) throw IllegalArgumentException("请求正文过大")
        var current = parseHttpUri(url) ?: throw IllegalArgumentException("地址不合法")
        if (!isAllowedHttpUri(current)) throw IllegalArgumentException("地址不在允许范围")
        var currentMethod = method.trim().uppercase(Locale.ROOT).ifEmpty { "GET" }
        var currentBody = body
        var hops = 0
        while (true) {
            val (response, error) = containerHttpOnce(current.toString(), currentMethod, currentBody, headers)
            if (response == null) throw IllegalStateException(error.ifEmpty { "请求失败" })
            val location = response.location
            if (response.status in redirectCodes && !location.isNullOrBlank()) {
                if (hops >= maxRedirects) throw IllegalStateException("重定向次数过多")
                val next = runCatching { current.resolve(location.trim()) }.getOrNull()
                    ?: throw IllegalStateException("重定向地址无效")
                if (!isAllowedHttpUri(next)) throw IllegalStateException("重定向目标不在允许范围")
                if (response.status == 303 || (response.status in 301..302 && currentMethod == "POST")) {
                    currentMethod = "GET"
                    currentBody = null
                }
                current = next
                hops++
            } else if (response.status !in 200..299) {
                throw IllegalStateException("HTTP " + response.status)
            } else {
                return response.body
            }
        }
    }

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

    private fun sqlLiteral(value: String): String = "'" + value.replace("'", "''") + "'"

    private companion object {
        val OPTIONAL_WEB_PROVIDERS = setOf(
            SearchProviderConfig.PRIMARY_SEARXNG,
            SearchProviderConfig.PRIMARY_TAVILY,
            SearchProviderConfig.PRIMARY_BOCHA,
        )
        val ALL_SEARCH_PROVIDERS = setOf(
            SearchProviderConfig.PRIMARY_BING,
            SearchProviderConfig.PRIMARY_GITHUB,
            SearchProviderConfig.PRIMARY_DOUYIN,
            SearchProviderConfig.PRIMARY_SEARXNG,
            SearchProviderConfig.PRIMARY_TAVILY,
            SearchProviderConfig.PRIMARY_BOCHA,
        )
    }
}
