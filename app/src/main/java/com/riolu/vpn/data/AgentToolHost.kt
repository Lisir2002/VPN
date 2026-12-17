package com.riolu.vpn.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.riolu.vpn.core.agent.CheckpointInfo
import com.riolu.vpn.core.agent.Checkpoints
import com.riolu.vpn.core.agent.ContainerFiles
import com.riolu.vpn.core.agent.FileDiff
import com.riolu.vpn.core.agent.FileDiffResult
import com.riolu.vpn.core.agent.JobLogBuffer
import com.riolu.vpn.core.agent.TodoItem
import com.riolu.vpn.core.agent.TodoList
import com.riolu.vpn.core.agent.rethrowIfCancellation
import com.riolu.vpn.core.agent.runCatchingCancellable
import com.riolu.vpn.core.agent.ContainerGlob
import com.riolu.vpn.core.agent.ContainerHttp
import com.riolu.vpn.core.agent.ContainerHttpResponse
import com.riolu.vpn.core.agent.ContainerPatch
import com.riolu.vpn.core.agent.MemoryDraft
import com.riolu.vpn.core.agent.MemoryRanking
import com.riolu.vpn.core.agent.SearchProviderConfig
import com.riolu.vpn.core.agent.MemoryRecord
import com.riolu.vpn.core.agent.MemoryVector
import com.riolu.vpn.core.agent.ToolHost
import com.riolu.vpn.core.agent.ToolOutcome
import com.riolu.vpn.core.agent.ToolProgressReporter
import com.riolu.vpn.core.agent.ToolProgressUpdate
import com.riolu.vpn.core.agent.UrlGuard
import com.riolu.vpn.core.agent.WebSearchHit
import com.riolu.vpn.core.agent.WebSearchParser
import com.riolu.vpn.linux.ContainerProvision
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.core.model.WorkspaceDefaults
import com.riolu.vpn.linux.LinuxEnv
import com.riolu.vpn.linux.WorkspaceContext
import com.riolu.vpn.linux.LinuxEvent
import com.riolu.vpn.linux.LinuxSession
import com.riolu.vpn.core.agent.WebPageExtractor
import com.riolu.vpn.core.agent.WebSearchOptimizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.UUID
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
    private val appContext: Context,
) : ToolHost {

    /** 记忆库每次操作都会启停 PostgreSQL，串行执行避免并发读写互相打断 */
    private val memoryDbMutex = Mutex()

    /** 后台任务由宿主统一持有，切换对话或上下文压缩都不会打断 */
    private val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, BackgroundJob>()
    private val jobCounter = AtomicInteger(0)

    /** 单次输出最多带回多少字符，避免把上下文撑爆 */
    private val outputLimit = 8_000

    /** 搜索结果加上正文摘录后的输出上限，比普通工具略宽 */
    private val searchOutputLimit = 10_000

    /** 搜索缓存放在容器工作目录内，随容器持久保留 */
    private val searchCacheDir = "/root/.cache/riolu-search"

    /** 文件读取单页允许带回的字符数，按行截断并提示下一行 */
    private val readPageCharLimit = 12_000

    /** 目录与查找结果输出上限 */
    private val listingCharLimit = 12_000

    /** 容器命令列表缓存：同一容器短时间内不重复扫描，避免多次超时与结果波动 */
    @Volatile
    private var cachedContainerTools: ToolOutcome? = null

    @Volatile
    private var cachedContainerToolsAt = 0L

    /** 手动跟随重定向的回应码与次数上限 */
    private val redirectCodes = setOf(301, 302, 303, 307, 308)
    private val maxRedirects = 5

    private val mobileUserAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    override suspend fun listContainerTools(): ToolOutcome {
        val now = System.currentTimeMillis()
        cachedContainerTools?.let { cached ->
            if (now - cachedContainerToolsAt < 300_000L) return cached
        }
        // 固定命令，不拼接任何外部输入：先列 busybox 自带 applet，再补 PATH 里的可执行文件。
        // 用 shell 参数展开取文件名，避免为每个文件启动一次 basename 进程导致超时。
        val command = "{ busybox --list 2>/dev/null; " +
            "for d in /bin /sbin /usr/bin /usr/sbin /usr/local/bin /usr/local/sbin; do " +
            "[ -d \"\$d\" ] || continue; for f in \"\$d\"/*; do " +
            "[ -x \"\$f\" ] && [ ! -d \"\$f\" ] && printf '%s\\n' \"\${f##*/}\"; " +
            "done; done; } | sort -u"
        val result = linux.run(command, 20_000L)
        if (result.exitCode == -1) {
            return ToolOutcome("读取容器工具列表超时或被中断，已经获取的列表不完整；可以直接使用常见命令，或稍后再试。", true)
        }
        val names = result.output.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.contains(' ') && !it.startsWith("\"") }
            .distinct()
            .sorted()
        if (names.isEmpty()) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("获取容器工具列表失败：" + reason, true)
        }
        val header = "容器内可用工具（" + names.size + " 个）。提示：列表已获取，同一对话中不要再次调用 list_tools，" +
            "直接从已有工具开始任务；默认未安装 python3、node、git，也没有 httpd，需要时用 apk_tool 安装；" +
            "确认单个命令是否存在可在 shell 里执行 command -v 名称。\n"
        val outcome = ToolOutcome((header + names.joinToString("  ")).take(outputLimit))
        cachedContainerTools = outcome
        cachedContainerToolsAt = now
        return outcome
    }

    override suspend fun runShell(command: String): ToolOutcome {
        val result = linux.run(command, 120_000L)
        val body = result.output.trim().ifEmpty { "（没有输出）" }
        val prefix = if (result.exitCode == -1) {
            "命令超时或被中断（退出码 -1）；耗时或常驻任务请改用 job 工具后台运行。\n"
        } else {
            "退出码 " + result.exitCode + "\n"
        }
        return ToolOutcome(
            output = prefix + body.take(outputLimit),
            isError = result.exitCode != 0,
        )
    }

    override suspend fun readFile(path: String, offset: Int, limit: Int): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        val guest = ContainerFiles.resolveReadPath(cleaned)
            ?: return ToolOutcome(
                "路径不合法：" + cleaned + "。工作目录内的文件请传相对路径（相对容器 /root），" +
                    "容器系统文件请传以 / 开头的绝对路径。",
                true,
            )
        val startLine = offset.coerceIn(1, 1_000_000_000)
        val maxLines = limit.coerceIn(1, 500)
        val endLine = (startLine + maxLines - 1).coerceAtLeast(startLine)
        val result = linux.run(ContainerFiles.readRangeCommand(guest, startLine, endLine), 30_000L)
        if (result.exitCode != 0) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }.take(600)
            return ToolOutcome("读取失败：" + cleaned + "\n" + reason, true)
        }
        val outputLines = result.output.split('\n')
        val markerIndex = outputLines.indexOfFirst { it.startsWith("__RIOLU_TOTAL__") }
        if (markerIndex < 0) return ToolOutcome("读取失败：容器返回内容缺少行数信息", true)
        val total = outputLines[markerIndex].removePrefix("__RIOLU_TOTAL__").trim().toIntOrNull()
            ?: return ToolOutcome("读取失败：无法解析文件总行数", true)
        if (total == 0) return ToolOutcome("文件存在但内容为空：" + cleaned)
        if (startLine > total) {
            return ToolOutcome("offset=$startLine 超出文件总行数（共 $total 行），请把 offset 调到 1-$total。")
        }
        val contentLines = outputLines.drop(markerIndex + 1).let { lines ->
            if (lines.isNotEmpty() && lines.last().isEmpty()) lines.dropLast(1) else lines
        }
        val body = StringBuilder()
        var lastLine = startLine - 1
        var returned = 0
        for ((index, rawLine) in contentLines.withIndex()) {
            val lineNo = startLine + index
            if (lineNo > total) break
            val line = rawLine.removeSuffix("\r")
            val shown = if (line.length > 2000) line.take(2000) + " …（本行已截断）" else line
            val row = String.format(Locale.ROOT, "%4d| %s\n", lineNo, shown)
            if (returned > 0 && body.length + row.length > readPageCharLimit) break
            body.append(row)
            returned++
            lastLine = lineNo
        }
        if (returned == 0) {
            return ToolOutcome("读取失败：容器没有返回第 $startLine 行附近的内容", true)
        }
        val header = "文件：" + cleaned + "（共 " + total + " 行，显示第 " + startLine + "-" + lastLine + " 行）\n"
        val footer = if (lastLine < total) {
            "\n还有 " + (total - lastLine) + " 行未读，继续读取请传 offset=" + (lastLine + 1) + "，limit=" + maxLines
        } else {
            "\n已到文件末尾。"
        }
        return ToolOutcome(header + body.toString() + footer)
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
        return ToolOutcome(
            "已在容器内" + mode + " " + cleaned + "（容器内路径 " + guest + "，" + content.length + " 字符）",
        )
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
        val bytes = runCatchingCancellable { Base64.getMimeDecoder().decode(readResult.output.trim()) }.getOrNull()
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

    override suspend fun listDir(
        path: String,
        recursive: Boolean,
        maxDepth: Int,
        limit: Int,
    ): ToolOutcome {
        val cleaned = path.trim().ifEmpty { "." }
        val guest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：" + cleaned + "，目录操作只能位于容器工作目录 /root 内。", true)
        if (!recursive) {
            val result = linux.run(ContainerFiles.listCommand(guest), 20_000L)
            if (result.exitCode != 0) {
                val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
                return ToolOutcome("列出目录失败：" + cleaned + "\n" + reason.take(600), true)
            }
            return ToolOutcome(result.output.trim().ifEmpty { "目录为空：" + cleaned }.take(outputLimit))
        }
        if (!containerIsDirectory(guest)) {
            return ToolOutcome("目录不存在或不是目录：" + cleaned, true)
        }
        val depth = maxDepth.coerceIn(1, 20)
        val maxItems = limit.coerceIn(1, 1000)
        val result = linux.run(ContainerFiles.findStatCommand(guest, depth, "any", includeHidden = false), 30_000L)
        val stats = result.output.lines().mapNotNull { parseStatLine(it) }
        if (stats.isEmpty()) {
            val detail = result.output.trim()
            if (detail.isNotEmpty() && !detail.contains("Permission denied")) {
                return ToolOutcome("目录为空或没有可列出的条目：" + cleaned)
            }
            return ToolOutcome("目录为空或没有可列出的条目：" + cleaned)
        }
        val sorted = stats.sortedWith(compareBy({ displayWorkPath(it.path) }, { it.path }))
        val shown = sorted.take(maxItems)
        val builder = StringBuilder()
        builder.append("目录：").append(displayWorkPath(guest))
            .append("（递归深度 ").append(depth).append("，共 ").append(sorted.size).append(" 项")
        if (sorted.size > shown.size) builder.append("，显示前 ").append(shown.size).append(" 项")
        builder.append("）\n")
        for (entry in shown) {
            val relative = entry.path.removePrefix(guest).trimStart('/')
            if (relative.isEmpty()) continue
            val level = relative.count { it == '/' }
            val indent = "  ".repeat(level.coerceAtMost(depth))
            val name = relative.substringAfterLast('/')
            val isDir = entry.type.contains("directory", ignoreCase = true)
            val isLink = entry.type.contains("link", ignoreCase = true)
            val suffix = when {
                isDir -> "/"
                isLink -> "  [链接]"
                else -> "  (" + formatBytes(entry.size) + ")"
            }
            val line = indent + name + suffix + "\n"
            if (builder.length + line.length > listingCharLimit) {
                builder.append("…（输出已截断）\n")
                break
            }
            builder.append(line)
        }
        if (sorted.size > shown.size) {
            builder.append("…（还有 ").append(sorted.size - shown.size).append(" 项未显示，可缩小 path 或调大 limit）")
        }
        return ToolOutcome(builder.toString().trimEnd())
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

    override suspend fun searchFiles(
        pattern: String,
        path: String,
        glob: String,
        regex: Boolean,
        ignoreCase: Boolean,
        includeHidden: Boolean,
        maxResults: Int,
    ): ToolOutcome {
        if (pattern.isBlank()) return ToolOutcome("搜索内容不能为空", true)
        if (pattern.length > 2000) return ToolOutcome("搜索内容过长，请控制在 2000 字符以内", true)
        if (pattern.any { it == '\n' || it == '\r' || it == '\u0000' }) {
            return ToolOutcome("搜索内容不能包含换行符或空字符", true)
        }
        if (regex) {
            val invalid = runCatchingCancellable { Regex(pattern) }.exceptionOrNull()
            if (invalid != null) return ToolOutcome("正则表达式不合法：" + (invalid.message ?: "语法错误"), true)
        }
        val cleanGlob = glob.trim()
        if (cleanGlob.length > 500 || cleanGlob.any { it == '\n' || it == '\r' || it == '\u0000' }) {
            return ToolOutcome("glob 不合法，请控制在 500 字符以内且不要包含换行", true)
        }
        val matcher = if (cleanGlob.isBlank()) {
            null
        } else {
            runCatchingCancellable { ContainerGlob.Matcher(cleanGlob) }.getOrNull()
                ?: return ToolOutcome("glob 不合法：" + cleanGlob, true)
        }
        val cleanedPath = path.trim().ifEmpty { "." }
        val guest = ContainerFiles.resolveWorkPath(cleanedPath)
            ?: return ToolOutcome("路径不合法：" + cleanedPath + "，内容搜索只能位于容器工作目录 /root 内。", true)
        if (!containerIsDirectory(guest)) {
            return ToolOutcome("搜索路径不存在或不是目录：" + cleanedPath, true)
        }
        val result = linux.run(ContainerFiles.findFilesCommand(guest, 30, includeHidden), 30_000L)
        val rawCandidates = result.output.lines().map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        val scanTruncated = rawCandidates.size > ContainerFiles.SCAN_CANDIDATE_LIMIT
        val candidates = rawCandidates.take(ContainerFiles.SCAN_CANDIDATE_LIMIT)
        val selected = candidates.filter { absolute ->
            val relative = absolute.removePrefix(guest).trimStart('/')
            if (relative.isEmpty()) return@filter false
            if (!includeHidden && relative.split('/').any { it.startsWith(".") }) return@filter false
            matcher == null || matcher.matches(relative)
        }
        if (selected.isEmpty()) {
            val hint = if (cleanGlob.isNotBlank()) "，请检查 glob 或 include_hidden" else ""
            return ToolOutcome("在 " + displayWorkPath(guest) + " 没有找到可搜索的文件" + hint + "。")
        }
        val cleanMax = maxResults.coerceIn(1, 200)
        val token = UUID.randomUUID().toString().take(12)
        val tempList = "/root/.cache/riolu-tools/search-list-" + token + ".bin"
        val payload = selected.joinToString("\u0000") + "\u0000"
        for (command in ContainerFiles.writeCommands(tempList, payload, append = false)) {
            val written = linux.run(command, 30_000L)
            if (written.exitCode != 0) {
                linux.run("/bin/rm -f -- " + ContainerFiles.quote(tempList), 10_000L)
                return ToolOutcome("准备搜索文件列表失败：" + written.output.trim().take(400), true)
            }
        }
        val output = try {
            val flags = buildString {
                append("-H -n -m 50")
                if (regex) append(" -E") else append(" -F")
                if (ignoreCase) append(" -i")
            }
            val scanLines = cleanMax + 1
            val command = "/usr/bin/xargs -0 -r /bin/grep $flags -e " + ContainerFiles.quote(pattern) +
                " -- < " + ContainerFiles.quote(tempList) + " 2>/dev/null | /usr/bin/head -n $scanLines"
            linux.run(command, 60_000L).output
        } finally {
            linux.run("/bin/rm -f -- " + ContainerFiles.quote(tempList), 10_000L)
        }
        val sortedSelected = selected.sortedByDescending { it.length }
        val matches = mutableListOf<String>()
        var truncated = false
        for (rawLine in output.lines()) {
            val line = rawLine.removeSuffix("\r")
            if (line.isEmpty()) continue
            val absolute = sortedSelected.firstOrNull { line.startsWith(it + ":") } ?: continue
            val rest = line.substring(absolute.length + 1)
            val colon = rest.indexOf(':')
            if (colon <= 0) continue
            val lineNo = rest.substring(0, colon).toIntOrNull() ?: continue
            val content = rest.substring(colon + 1).let { if (it.length > 260) it.take(260) + " …" else it }
            if (matches.size >= cleanMax) {
                truncated = true
                break
            }
            matches += displayWorkPath(absolute) + ":" + lineNo + ": " + content
        }
        if (matches.isEmpty()) {
            val filter = if (cleanGlob.isNotBlank()) "（glob=$cleanGlob）" else ""
            return ToolOutcome("在 " + displayWorkPath(guest) + " 没有找到与「$pattern」匹配的内容$filter。")
        }
        val label = (if (regex) "正则" else "固定文本") + (if (ignoreCase) "，忽略大小写" else "")
        val builder = StringBuilder()
        builder.append("在容器内搜索「").append(pattern).append("」（").append(label).append("）")
            .append("找到 ").append(matches.size).append(if (truncated) "+" else "").append(" 处匹配：\n\n")
        for (line in matches) {
            if (builder.length + line.length + 1 > searchOutputLimit) {
                builder.append("…（结果较多已截断，请用 glob 缩小范围或调小 max_results）")
                break
            }
            builder.append(line).append('\n')
        }
        if (scanTruncated) {
            builder.append("\n提示：目录内文件超过 ").append(ContainerFiles.SCAN_CANDIDATE_LIMIT)
                .append(" 个，只扫描了前一部分，请缩小 path。")
        } else if (truncated) {
            builder.append("\n命中结果较多，可调大 max_results 或用 glob 限定文件。")
        }
        return ToolOutcome(builder.toString().trimEnd())
    }

    override suspend fun findFiles(
        pattern: String,
        path: String,
        type: String,
        maxDepth: Int,
        includeHidden: Boolean,
        maxResults: Int,
    ): ToolOutcome {
        val cleanPattern = pattern.trim()
        if (cleanPattern.isEmpty()) return ToolOutcome("pattern 不能为空，例如 *.kt 或 **/*.json", true)
        if (cleanPattern.length > 500 || cleanPattern.any { it == '\n' || it == '\r' || it == '\u0000' }) {
            return ToolOutcome("pattern 不合法，请控制在 500 字符以内且不要包含换行", true)
        }
        val matcher = runCatchingCancellable { ContainerGlob.Matcher(cleanPattern) }.getOrNull()
            ?: return ToolOutcome("pattern 不合法：" + cleanPattern, true)
        val cleanedPath = path.trim().ifEmpty { "." }
        val guest = ContainerFiles.resolveWorkPath(cleanedPath)
            ?: return ToolOutcome("路径不合法：" + cleanedPath + "，文件查找只能位于容器工作目录 /root 内。", true)
        if (!containerIsDirectory(guest)) {
            return ToolOutcome("查找路径不存在或不是目录：" + cleanedPath, true)
        }
        val cleanType = when (type.trim().lowercase(Locale.ROOT)) {
            "", "file", "f", "文件" -> "file"
            "dir", "directory", "d", "目录" -> "dir"
            "any", "all", "任意" -> "any"
            else -> return ToolOutcome("type 只能是 file、dir 或 any", true)
        }
        val depth = maxDepth.coerceIn(1, 30)
        val cleanMax = maxResults.coerceIn(1, 200)
        val result = linux.run(ContainerFiles.findStatCommand(guest, depth, cleanType, includeHidden), 30_000L)
        val raw = result.output.lines().map { it.trimEnd('\r') }.filter { it.isNotBlank() }
        val scanTruncated = raw.size > ContainerFiles.SCAN_CANDIDATE_LIMIT
        val entries = raw.take(ContainerFiles.SCAN_CANDIDATE_LIMIT).mapNotNull { parseStatLine(it) }
            .filter { entry ->
                val relative = entry.path.removePrefix(guest).trimStart('/')
                if (relative.isEmpty()) return@filter false
                if (!includeHidden && relative.split('/').any { it.startsWith(".") }) return@filter false
                matcher.matches(relative)
            }
            .sortedWith(compareByDescending<StatEntry> { it.mtime }.thenBy { displayWorkPath(it.path) })
        val shown = entries.take(cleanMax)
        val typeLabel = when (cleanType) {
            "file" -> "文件"
            "dir" -> "目录"
            else -> "文件或目录"
        }
        if (entries.isEmpty()) {
            val hiddenHint = if (includeHidden) "" else "；隐藏文件默认跳过，可设 include_hidden=true"
            return ToolOutcome("在 " + displayWorkPath(guest) + " 没有找到匹配「$cleanPattern」的$typeLabel（深度 $depth$hiddenHint）。")
        }
        val builder = StringBuilder()
        builder.append("在容器内找到 ").append(entries.size).append(" 个匹配「").append(cleanPattern).append("」的")
            .append(typeLabel).append("（路径 ").append(displayWorkPath(guest)).append("，按修改时间从新到旧）：\n\n")
        var listed = 0
        for (entry in shown) {
            val kind = when {
                entry.type.contains("directory", ignoreCase = true) -> "[目录]"
                entry.type.contains("link", ignoreCase = true) -> "[链接]"
                else -> "[文件]"
            }
            val row = kind + " " + displayWorkPath(entry.path) + "  " + formatBytes(entry.size) + "  " + formatTime(entry.mtime) + "\n"
            if (builder.length + row.length > listingCharLimit) break
            builder.append(row)
            listed++
        }
        val cut = listed < entries.size || scanTruncated
        if (cut) {
            builder.append("\n结果已截断（显示 ").append(listed).append(" / ").append(entries.size)
                .append(" 项），可以缩小 path、缩小 max_depth 或换更精确的 pattern。")
        }
        return ToolOutcome(builder.toString().trimEnd())
    }

    override suspend fun statPath(path: String): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        val guest = ContainerFiles.resolveReadPath(cleaned)
            ?: return ToolOutcome("路径不合法：" + cleaned + "，请传容器 /root 内路径或以 / 开头的系统路径。", true)
        val result = linux.run(ContainerFiles.statCommand(guest), 20_000L)
        if (result.exitCode != 0) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("查看路径信息失败：" + cleaned + "\n" + reason.take(600), true)
        }
        val line = result.output.lines().firstOrNull { it.isNotBlank() } ?: return ToolOutcome("查看路径信息失败：没有返回结果", true)
        val parts = line.split("|", limit = 5)
        if (parts.size < 5) return ToolOutcome("查看路径信息失败：无法解析结果", true)
        val type = parts[0]
        val size = parts[1].toLongOrNull() ?: 0L
        val mtime = parts[2].toLongOrNull() ?: 0L
        val mode = parts[3]
        val nameInfo = parts[4]
        val typeLabel = translateFileType(type)
        val linkLine = if (type.contains("link", ignoreCase = true)) "\n软链接：" + nameInfo else ""
        return ToolOutcome(
            "路径：" + cleaned +
                "\n类型：" + typeLabel +
                "\n大小：" + size + " 字节（" + formatBytes(size) + "）" +
                "\n权限：" + mode +
                "\n修改时间：" + formatTime(mtime) +
                linkLine,
        )
    }

    override suspend fun applyPatch(patch: String): ToolOutcome {
        val parsed = ContainerPatch.parse(patch)
        if (parsed.error != null) return ToolOutcome("补丁解析失败：" + parsed.error, true)
        val original = linkedMapOf<String, String?>()
        val overlay = linkedMapOf<String, String?>()
        val summaries = mutableListOf<String>()

        suspend fun current(guest: String): PatchRead {
            if (overlay.containsKey(guest)) {
                val value = overlay[guest]
                return PatchRead(true, value != null, value, null)
            }
            val loaded = readPatchFile(guest)
            if (loaded.ok && !original.containsKey(guest)) original[guest] = if (loaded.exists) loaded.content else null
            return loaded
        }

        for (op in parsed.ops) {
            when (op) {
                is com.riolu.vpn.core.agent.FilePatchOp.Add -> {
                    val guest = ContainerFiles.resolveWorkPath(op.rawPath)
                        ?: return ToolOutcome("补丁路径不合法：" + op.rawPath + "，只能操作容器 /root 下的路径。", true)
                    if (guest == ContainerFiles.HOME) return ToolOutcome("补丁不能把文件写到 /root 本身", true)
                    val exists = if (overlay.containsKey(guest)) {
                        overlay[guest] != null
                    } else {
                        containerPathKind(guest) != "N"
                    }
                    if (exists) return ToolOutcome("新增失败：路径已存在（" + displayWorkPath(guest) + "）", true)
                    if (!original.containsKey(guest)) original[guest] = null
                    overlay[guest] = op.content
                    summaries += "新增 " + displayWorkPath(guest)
                }
                is com.riolu.vpn.core.agent.FilePatchOp.Delete -> {
                    val guest = ContainerFiles.resolveWorkPath(op.rawPath)
                        ?: return ToolOutcome("补丁路径不合法：" + op.rawPath + "，只能操作容器 /root 下的路径。", true)
                    if (guest == ContainerFiles.HOME) return ToolOutcome("补丁不能删除 /root 本身", true)
                    val exists = if (overlay.containsKey(guest)) {
                        overlay[guest] != null
                    } else {
                        when (val kind = containerPathKind(guest)) {
                            "F", "L" -> {
                                original[guest] = ""
                                true
                            }
                            "N" -> false
                            else -> return ToolOutcome("删除失败：路径不是普通文件（" + displayWorkPath(guest) + "）", true)
                        }
                    }
                    if (!exists) return ToolOutcome("删除失败：文件不存在（" + displayWorkPath(guest) + "）", true)
                    overlay[guest] = null
                    summaries += "删除 " + displayWorkPath(guest)
                }
                is com.riolu.vpn.core.agent.FilePatchOp.Update -> {
                    val guest = ContainerFiles.resolveWorkPath(op.rawPath)
                        ?: return ToolOutcome("补丁路径不合法：" + op.rawPath + "，只能操作容器 /root 下的路径。", true)
                    if (guest == ContainerFiles.HOME) return ToolOutcome("补丁不能修改 /root 本身", true)
                    val cur = current(guest)
                    if (!cur.ok) return ToolOutcome("读取待修改文件失败：" + displayWorkPath(guest) + "：" + (cur.error ?: "未知原因"), true)
                    if (!cur.exists) return ToolOutcome("修改失败：文件不存在（" + displayWorkPath(guest) + "）", true)
                    val source = cur.content ?: ""
                    var moveGuest: String? = null
                    if (!op.moveTo.isNullOrBlank()) {
                        val target = ContainerFiles.resolveWorkPath(op.moveTo)
                            ?: return ToolOutcome("移动目标路径不合法：" + op.moveTo, true)
                        if (target == ContainerFiles.HOME) return ToolOutcome("补丁不能移动到 /root 本身", true)
                        if (target != guest) {
                            val destKind = if (overlay.containsKey(target)) {
                                if (overlay[target] != null) "F" else "N"
                            } else {
                                containerPathKind(target)
                            }
                            if (destKind != "N") return ToolOutcome("移动失败：目标已存在（" + displayWorkPath(target) + "）", true)
                            moveGuest = target
                        }
                    }
                    val applied = ContainerPatch.applyUpdate(source, op)
                    if (applied.error != null) {
                        return ToolOutcome("补丁应用失败：" + displayWorkPath(guest) + "：" + applied.error, true)
                    }
                    val updated = applied.content ?: ""
                    if (updated.toByteArray(Charsets.UTF_8).size > ContainerFiles.WRITE_MAX_BYTES) {
                        return ToolOutcome("修改后文件过大，超过单次写入上限：" + displayWorkPath(guest), true)
                    }
                    if (moveGuest == null) {
                        overlay[guest] = updated
                        summaries += (if (op.hunks.isEmpty()) "保持 " else "修改 ") + displayWorkPath(guest)
                    } else {
                        if (!original.containsKey(moveGuest)) {
                            val destCur = current(moveGuest)
                            if (!destCur.ok) return ToolOutcome("读取移动目标失败：" + (destCur.error ?: "未知原因"), true)
                        }
                        overlay[guest] = null
                        overlay[moveGuest] = updated
                        summaries += "移动 " + displayWorkPath(guest) + " → " + displayWorkPath(moveGuest)
                    }
                }
                else -> return ToolOutcome("补丁包含未知操作", true)
            }
        }
        val paths = linkedSetOf<String>().apply {
            addAll(original.keys)
            addAll(overlay.keys)
        }
        for (path in paths) {
            val before = original[path]
            val after = if (overlay.containsKey(path)) overlay[path] else before
            if (after != null && after != before) {
                for (command in ContainerFiles.writeCommands(path, after, append = false)) {
                    val written = linux.run(command, 30_000L)
                    if (written.exitCode != 0) {
                        return ToolOutcome("写入失败：" + displayWorkPath(path) + "：" + written.output.trim().take(400), true)
                    }
                }
            }
        }
        for (path in paths) {
            val before = original[path]
            val after = if (overlay.containsKey(path)) overlay[path] else before
            if (before != null && after == null) {
                val removed = linux.run(ContainerFiles.deleteCommand(path, recursive = false), 20_000L)
                if (removed.exitCode != 0) {
                    return ToolOutcome("删除失败：" + displayWorkPath(path) + "：" + removed.output.trim().take(400), true)
                }
            }
        }
        return ToolOutcome("已在容器内应用补丁（" + summaries.size + " 项操作）：\n" + summaries.joinToString("\n"))
    }

    override suspend fun chmodPath(path: String, mode: String, recursive: Boolean): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        val guest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：" + cleaned + "，只能操作容器工作目录 /root 下的路径。", true)
        if (guest == ContainerFiles.HOME) return ToolOutcome("不能修改 /root 本身的权限", true)
        val cleanMode = mode.trim()
        if (!ContainerFiles.isValidChmodMode(cleanMode)) {
            return ToolOutcome("权限模式不合法：$mode，请填写 755、644 或 u+x 这类模式。", true)
        }
        val result = linux.run(ContainerFiles.chmodCommand(guest, cleanMode, recursive), 20_000L)
        if (result.exitCode != 0) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("修改权限失败：" + displayWorkPath(guest) + "\n" + reason.take(600), true)
        }
        val extra = if (recursive) "（递归）" else ""
        return ToolOutcome("已在容器内修改权限：" + displayWorkPath(guest) + " → " + cleanMode + extra)
    }

    override suspend fun downloadFile(url: String, path: String, overwrite: Boolean): ToolOutcome {
        val cleanedUrl = url.trim()
        val initial = parseHttpUri(cleanedUrl) ?: return ToolOutcome("下载地址不合法：" + url, true)
        if (!isAllowedHttpUri(initial)) return ToolOutcome("不允许访问本机或内网地址：" + (initial.host ?: url), true)
        val cleanedPath = path.trim()
        if (cleanedPath.isEmpty()) return ToolOutcome("保存路径不能为空", true)
        val dest = ContainerFiles.resolveWorkPath(cleanedPath)
            ?: return ToolOutcome("路径不合法：" + cleanedPath + "，只能保存到容器工作目录 /root 下。", true)
        if (dest == ContainerFiles.HOME) return ToolOutcome("保存路径不能是 /root 本身", true)
        val destQ = ContainerFiles.quote(dest)
        val existsCheck = linux.run(
            "if [ -e $destQ ] || [ -L $destQ ]; then echo __RIOLU_EXISTS__; else echo __RIOLU_FREE__; fi",
            10_000L,
        )
        if (existsCheck.output.contains("__RIOLU_EXISTS__") && !overwrite) {
            return ToolOutcome("目标文件已存在：" + displayWorkPath(dest) + "；如需覆盖请传 overwrite=true。", true)
        }
        if (!linux.ensureCurl()) return ToolOutcome("容器内缺少 curl 且安装失败，无法下载文件。", true)
        val tempDir = "/tmp/riolu-dl-" + UUID.randomUUID().toString().take(12)
        val bodyFile = tempDir + "/body"
        val headerFile = tempDir + "/headers"
        val errorFile = tempDir + "/error"
        linux.run("/bin/mkdir -p -- " + ContainerFiles.quote(tempDir), 10_000L)
        try {
            var current = initial
            var hops = 0
            var finalStatus = 0
            while (true) {
                val command = "code=\$(/usr/bin/curl -sS --max-time 60 --max-filesize " + ContainerFiles.DOWNLOAD_MAX_BYTES +
                    " -A " + ContainerFiles.quote(mobileUserAgent) +
                    " -o " + ContainerFiles.quote(bodyFile) +
                    " -D " + ContainerFiles.quote(headerFile) +
                    " -w '%{http_code}' -- " + ContainerFiles.quote(current.toString()) +
                    " 2>" + ContainerFiles.quote(errorFile) + "); rc=\$?; " +
                    "if [ \$rc -ne 0 ]; then echo '__RIOLU_DL_ERROR__'; /bin/cat " + ContainerFiles.quote(errorFile) + "; exit 1; fi; " +
                    "printf '__RIOLU_DL_CODE__%s\\n' \"\$code\"; /bin/cat " + ContainerFiles.quote(headerFile)
                val result = linux.run(command, 90_000L)
                if (result.exitCode != 0 || result.output.contains("__RIOLU_DL_ERROR__")) {
                    val detail = result.output.replace("__RIOLU_DL_ERROR__", "").trim().take(500)
                    return ToolOutcome("下载失败：" + (detail.ifEmpty { "curl 退出码 " + result.exitCode }), true)
                }
                val lines = result.output.replace("\r\n", "\n").split('\n')
                val statusLine = lines.firstOrNull { it.startsWith("__RIOLU_DL_CODE__") }
                    ?: return ToolOutcome("下载失败：容器没有返回 HTTP 状态码", true)
                val status = statusLine.removePrefix("__RIOLU_DL_CODE__").trim().toIntOrNull()
                    ?: return ToolOutcome("下载失败：无法解析 HTTP 状态码", true)
                finalStatus = status
                if (status in 200..299) break
                if (status in redirectCodes) {
                    if (hops >= maxRedirects) return ToolOutcome("下载失败：重定向次数过多", true)
                    val headerText = lines.dropWhile { !it.startsWith("__RIOLU_DL_CODE__") }.drop(1).joinToString("\n")
                    val location = Regex("(?im)^location:\\s*(.+?)\\s*$").findAll(headerText)
                        .map { it.groupValues[1] }.lastOrNull()
                        ?: return ToolOutcome("下载失败：HTTP $status 没有 Location 响应头", true)
                    val next = runCatchingCancellable { current.resolve(location) }.getOrNull()
                        ?: return ToolOutcome("下载失败：重定向地址无效", true)
                    if (!isAllowedHttpUri(next)) return ToolOutcome("下载失败：重定向目标不在允许范围（" + (next.host ?: "无效地址") + "）", true)
                    current = next
                    hops++
                    continue
                }
                return ToolOutcome("下载失败：HTTP $status", true)
            }
            val moveCommand = "if [ ! -f " + ContainerFiles.quote(bodyFile) + " ]; then echo '__RIOLU_NO_BODY__'; exit 1; fi; " +
                "/bin/mkdir -p -- " + ContainerFiles.quote(ContainerFiles.parentPath(dest)) + " && " +
                (if (!overwrite) {
                    "if [ -e $destQ ] || [ -L $destQ ]; then echo '__RIOLU_EXISTS__'; exit 2; fi; "
                } else {
                    ""
                }) +
                "/bin/mv -f -- " + ContainerFiles.quote(bodyFile) + " " + destQ + " && /usr/bin/wc -c < " + destQ
            val moved = linux.run(moveCommand, 30_000L)
            if (moved.exitCode != 0) {
                val detail = moved.output.trim().take(400)
                return ToolOutcome("保存下载文件失败：" + detail, true)
            }
            val size = moved.output.lines().lastOrNull { it.trim().toLongOrNull() != null }?.trim()?.toLongOrNull() ?: 0L
            val redirectNote = if (hops > 0) "\n最终地址：" + current else ""
            return ToolOutcome(
                "已在容器内下载文件：" + displayWorkPath(dest) + "（HTTP $finalStatus，" + formatBytes(size) + "）" + redirectNote,
            )
        } finally {
            linux.run("/bin/rm -rf -- " + ContainerFiles.quote(tempDir), 10_000L)
        }
    }

    override suspend fun exportFile(path: String, name: String): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        val guest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：" + cleaned + "，只能导出容器工作目录 /root 下的文件。", true)
        if (guest == ContainerFiles.HOME) return ToolOutcome("不能导出 /root 目录本身，请指定具体文件", true)
        val result = linux.run(ContainerFiles.exportReadCommand(guest), 60_000L)
        if (result.exitCode != 0) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("读取待导出文件失败：" + displayWorkPath(guest) + "\n" + reason.take(500), true)
        }
        val bytes = runCatchingCancellable { Base64.getMimeDecoder().decode(result.output.trim()) }.getOrNull()
            ?: return ToolOutcome("导出失败：无法解码文件内容", true)
        if (bytes.size > ContainerFiles.EXPORT_MAX_BYTES) {
            return ToolOutcome("导出失败：文件超过 " + ContainerFiles.EXPORT_MAX_BYTES + " 字节上限", true)
        }
        val defaultName = guest.substringAfterLast('/')
        val rawName = name.trim().ifEmpty { defaultName }
        val safeName = rawName
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_")
            .trim()
            .trim('.')
            .take(120)
        if (safeName.isBlank()) return ToolOutcome("导出文件名不合法", true)
        val extension = safeName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = appContext.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return ToolOutcome("导出失败：系统下载目录不可写", true)
                try {
                    val stream = resolver.openOutputStream(uri)
                        ?: return ToolOutcome("导出失败：无法打开目标文件", true)
                    stream.use { it.write(bytes) }
                    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    resolver.update(uri, done, null, null)
                } catch (error: Throwable) {
                    runCatchingCancellable { resolver.delete(uri, null, null) }
                    return ToolOutcome("导出失败：" + (error.message ?: "写入系统下载目录出错"), true)
                }
                ToolOutcome("已导出到手机「下载」目录：$safeName（" + formatBytes(bytes.size.toLong()) + "）")
            } else {
                val dir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: return ToolOutcome("导出失败：应用下载目录不可用", true)
                if (!dir.exists()) dir.mkdirs()
                val target = File(dir, safeName)
                target.writeBytes(bytes)
                ToolOutcome("已导出到应用下载目录：" + target.absolutePath + "（" + formatBytes(bytes.size.toLong()) + "）")
            }
        } catch (error: Throwable) {
            error.rethrowIfCancellation()
            ToolOutcome("导出失败：" + (error.message ?: "未知原因"), true)
        }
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
                val next = runCatchingCancellable { current.resolve(location.trim()) }.getOrNull()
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
        val uri = runCatchingCancellable { URI(trimmed) }.getOrNull() ?: return null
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
        val reporter = currentCoroutineContext()[ToolProgressReporter]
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
                command = "apk --progress add --no-cache " + tokens.joinToString(" ") + " 2>&1"
                timeout = 240_000L
            }

            "update" -> {
                command = "apk --progress update 2>&1"
                timeout = 120_000L
            }

            else -> return ToolOutcome("不支持的 action：" + action + "，可用 search / info / list / install / update", true)
        }
        val result = if (verb == "install" || verb == "update") {
            val parser = ApkProgressParser()
            val initial = if (verb == "install") "正在解析软件包索引…" else "正在更新软件包索引…"
            reporter?.onProgress?.invoke(ToolProgressUpdate(percent = null, text = initial))
            val outcome = linux.runApk(command, timeout) { chunk ->
                parser.feed(chunk)?.let { update -> reporter?.onProgress?.invoke(update) }
            }
            parser.finish(outcome.exitCode == 0).let { update ->
                reporter?.onProgress?.invoke(update)
            }
            outcome
        } else {
            linux.run(command, timeout)
        }
        if (verb == "install" && result.exitCode == 0) {
            cachedContainerTools = null
            cachedContainerToolsAt = 0L
        }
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
        val workspaceId = currentWorkspaceId()
        val wsLit = sqlLiteral(workspaceId)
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
                sql = buildStoreSql(text, storedKind, storedImportance, workspaceId)
            }

            "search" -> {
                val text = query.trim()
                if (text.isEmpty()) return ToolOutcome("search 需要提供 query（要检索的问题或关键词）", true)
                val kindFilter = MemoryRanking.normalizeKindFilter(kind)
                val candidateLimit = (count * 6).coerceIn(20, 80)
                val vec = MemoryVector.literal(text)
                val where = "active AND workspace_id = $wsLit" +
                    if (kindFilter.isEmpty()) "" else " AND kind = '$kindFilter'"
                sql = "SELECT id, round((1 - (embedding <=> '$vec'::vector))::numeric, 4), kind, " +
                    "round(importance::numeric, 2), round((extract(epoch from created_at) * 1000)::numeric)::bigint, " +
                    "access_count, replace(replace(replace(content, E'\\t', ' '), chr(10), ' '), chr(13), ' ') " +
                    "FROM riolu_memories WHERE $where ORDER BY embedding <=> '$vec'::vector LIMIT $candidateLimit;"
            }

            "recent" -> {
                sql = "SELECT id, round(extract(epoch from created_at))::bigint, kind, round(importance::numeric, 2), " +
                    "replace(replace(replace(content, E'\\t', ' '), chr(10), ' '), chr(13), ' ') " +
                    "FROM riolu_memories WHERE active AND workspace_id = $wsLit ORDER BY id DESC LIMIT $count;"
            }

            "delete" -> {
                if (id <= 0L) return ToolOutcome("delete 需要提供有效的记忆编号 id", true)
                sql = "DELETE FROM riolu_memories WHERE id = " + id + " AND workspace_id = $wsLit RETURNING id;"
            }

            "status" -> {
                sql = "SELECT count(*), count(*) FILTER (WHERE active), " +
                    "COALESCE(to_char(max(updated_at), 'YYYY-MM-DD'), '-') FROM riolu_memories " +
                    "WHERE workspace_id = $wsLit;"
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
        val workspaceId = currentWorkspaceId()
        val statements = drafts.take(20).mapNotNull { draft ->
            val text = MemoryRanking.normalizeContent(draft.content)
            if (text.isEmpty() || text.length > 4000) return@mapNotNull null
            val kind = MemoryRanking.normalizeKind(draft.kind, text)
            val importance = draft.importance.coerceIn(0.1, 1.0)
            buildStoreSql(text, kind, importance, workspaceId)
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

    /** 当前协程绑定的工作区；没有绑定时归入默认工作区 */
    private suspend fun currentWorkspaceId(): String =
        currentCoroutineContext()[WorkspaceContext]?.workspaceId?.takeIf { it.isNotBlank() }
            ?: WorkspaceDefaults.DEFAULT_ID

    /** 删除某个工作区在记忆库里的全部条目，工作区被删除时清理，不影响其他工作区 */
    suspend fun purgeWorkspaceMemories(workspaceId: String) {
        if (workspaceId.isBlank() || workspaceId == WorkspaceDefaults.DEFAULT_ID) return
        if (!linux.isReady() || !linux.isProvisioned()) return
        val sql = "DELETE FROM riolu_memories WHERE workspace_id = " + sqlLiteral(workspaceId) + ";"
        val result = memoryDbMutex.withLock {
            linux.runUnprivileged(ContainerProvision.queryScript(sql, true), 60_000L)
        }
        if (result.exitCode != 0) {
            RioluLogger.w("AgentToolHost", "清理工作区记忆失败：${result.output.take(300)}")
        }
    }

    /** 单条记忆写入 SQL：同指纹或高相似度记忆合并强化，否则插入新记录 */
    private fun buildStoreSql(text: String, kind: String, importance: Double, workspaceId: String): String {
        val lit = sqlLiteral(text)
        val wsLit = sqlLiteral(workspaceId)
        val vec = MemoryVector.literal(text)
        val hash = MemoryRanking.contentHash(text)
        val imp = String.format(Locale.US, "%.3f", importance.coerceIn(0.1, 1.0))
        return """
            WITH candidate AS (
              SELECT id, sim FROM (
                (SELECT id, (1 - (embedding <=> '$vec'::vector))::float8 AS sim
                   FROM riolu_memories WHERE active AND workspace_id = $wsLit
                  ORDER BY embedding <=> '$vec'::vector LIMIT 3)
                UNION
                (SELECT id, 1.0::float8 AS sim FROM riolu_memories
                  WHERE active AND workspace_id = $wsLit AND content_hash = '$hash' LIMIT 1)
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
              INSERT INTO riolu_memories(content, embedding, kind, importance, content_hash, workspace_id)
              SELECT $lit, '$vec'::vector, '$kind', $imp, '$hash', $wsLit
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
            error.rethrowIfCancellation()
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
            error.rethrowIfCancellation()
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

    override suspend fun jobTool(
        action: String,
        command: String,
        id: String,
        offset: Long,
        lines: Int,
    ): ToolOutcome {
        return when (action.trim().lowercase(Locale.ROOT)) {
            "start" -> startBackgroundJob(command)
            "status" -> jobStatus(id)
            "logs" -> jobLogs(id, offset, lines)
            "stop" -> stopBackgroundJob(id)
            "list" -> listBackgroundJobs()
            else -> ToolOutcome("action 只能是 start、status、logs、stop、list。", true)
        }
    }

    private suspend fun startBackgroundJob(command: String): ToolOutcome {
        val cmd = command.trim()
        if (cmd.isEmpty()) return ToolOutcome("action=start 需要提供 command。", true)
        val active = jobs.values.count { it.status == BackgroundJob.STATUS_RUNNING }
        if (active >= MAX_ACTIVE_JOBS) {
            return ToolOutcome("后台任务已有 $active 个在运行，最多同时运行 $MAX_ACTIVE_JOBS 个；请先停止不需要的任务。", true)
        }
        val id = "job-" + jobCounter.incrementAndGet()
        val scriptPath = JOB_DIR + "/" + id + ".sh"
        val logPath = JOB_DIR + "/" + id + ".log"
        val script = buildString {
            appendLine("#!/bin/sh")
            appendLine("set -o pipefail 2>/dev/null")
            appendLine("{")
            appendLine(cmd)
            appendLine("} 2>&1 | tee -a " + ContainerFiles.quote(logPath))
        }
        val prepare = "set -e\n" + ContainerFiles.writeCommands(scriptPath, script).joinToString("\n")
        val prepared = linux.run(prepare, 30_000L)
        if (prepared.exitCode != 0) {
            val reason = prepared.output.trim().ifEmpty { "退出码 " + prepared.exitCode }.take(600)
            return ToolOutcome("启动后台任务失败：无法写入任务脚本\n" + reason, true)
        }
        val session = linux.openCommand("/bin/sh " + scriptPath, capture = false)
            ?: return ToolOutcome(
                "后台任务无法启动：隔离进程当前不可用，命令未执行（不会退回应用主进程运行）。",
                true,
            )
        val job = BackgroundJob(
            id = id,
            command = cmd,
            logPath = logPath,
            scriptPath = scriptPath,
            session = session,
            startedAt = System.currentTimeMillis(),
        )
        jobs[id] = job
        pruneJobHistory()
        collectJobOutput(job)
        // 等一小会儿收集启动输出，让立刻失败的命令能在结果里直接看到原因
        delay(250L)
        return ToolOutcome(formatJobStart(job))
    }

    private fun collectJobOutput(job: BackgroundJob) {
        jobScope.launch {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
            val chars = CharBuffer.allocate(16 * 1024)
            try {
                job.session.events.collect { event ->
                    when (event) {
                        is LinuxEvent.Output -> {
                            val bytes = ByteBuffer.wrap(event.bytes)
                            while (true) {
                                chars.clear()
                                val result = decoder.decode(bytes, chars, false)
                                chars.flip()
                                if (chars.hasRemaining()) {
                                    job.append(chars.toString())
                                }
                                if (!result.isOverflow) break
                            }
                        }

                        is LinuxEvent.Exit -> job.markExited(event.code)
                        is LinuxEvent.Failure -> job.markFailed(event.message)
                    }
                }
                if (job.status == BackgroundJob.STATUS_RUNNING) {
                    job.markFailed("任务输出流意外结束")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                error.rethrowIfCancellation()
                job.markFailed(error.message ?: "读取任务输出失败")
            }
        }
    }

    private fun pruneJobHistory() {
        if (jobs.size <= MAX_RETAINED_JOBS) return
        val removable = jobs.values
            .filter { it.status != BackgroundJob.STATUS_RUNNING }
            .sortedBy { it.startedAt }
        var excess = jobs.size - MAX_RETAINED_JOBS
        for (job in removable) {
            if (excess <= 0) break
            jobs.remove(job.id, job)
            excess--
        }
    }

    private fun findJob(id: String): BackgroundJob? {
        val key = id.trim()
        if (key.isEmpty()) return null
        return jobs[key]
    }

    private fun formatJobStart(job: BackgroundJob): String {
        val builder = StringBuilder()
        builder.append("后台任务已启动\n")
        builder.append("任务：").append(job.id).append('\n')
        builder.append("状态：").append(job.statusLabel()).append('\n')
        job.exitCode?.let { builder.append("退出码：").append(it).append('\n') }
        job.error?.let { builder.append("错误：").append(it.take(400)).append('\n') }
        builder.append("命令：").append(job.command.replace('\n', ' ').take(300)).append('\n')
        builder.append("工作目录：/root\n")
        builder.append("日志：").append(job.logPath).append('\n')
        builder.append("查看状态：job(action=status, id=").append(job.id).append(")；")
        builder.append("读取输出：job(action=logs, id=").append(job.id).append(")")
        val tail = job.logBuffer.tail(20, 1200)
        if (tail.isBlank()) {
            if (job.status == BackgroundJob.STATUS_RUNNING) {
                builder.append("\n\n任务正在后台运行，暂时没有输出。")
            }
        } else {
            builder.append("\n\n启动输出：\n").append(tail)
        }
        return builder.toString()
    }

    private fun jobStatus(id: String): ToolOutcome {
        val raw = id.trim()
        if (raw.isEmpty()) return ToolOutcome("action=status 需要提供任务编号 id。", true)
        val job = findJob(raw)
            ?: return ToolOutcome("没有找到后台任务：$raw（用 action=list 查看现有任务）。", true)
        val now = System.currentTimeMillis()
        val elapsedSeconds = ((job.finishedAt ?: now) - job.startedAt).coerceAtLeast(0L) / 1000L
        val builder = StringBuilder()
        builder.append("任务：").append(job.id).append('\n')
        builder.append("状态：").append(job.statusLabel()).append('\n')
        builder.append("退出码：").append(job.exitCode?.toString() ?: "尚未结束").append('\n')
        job.error?.let { builder.append("错误：").append(it.take(400)).append('\n') }
        builder.append("命令：").append(job.command.replace('\n', ' ').take(300)).append('\n')
        builder.append("耗时：").append(elapsedSeconds).append(" 秒\n")
        builder.append("日志：").append(job.logPath).append('\n')
        builder.append("输出：累计 ").append(job.logBuffer.total).append(" 字符，内存保留从偏移 ")
            .append(job.logBuffer.bufferedFrom).append(" 开始\n")
        val tail = job.logBuffer.tail(40, 2200)
        builder.append("最近输出：\n")
        if (tail.isBlank()) builder.append("（暂时没有输出）") else builder.append(tail)
        return ToolOutcome(builder.toString())
    }

    private fun jobLogs(id: String, offset: Long, lines: Int): ToolOutcome {
        val raw = id.trim()
        if (raw.isEmpty()) return ToolOutcome("action=logs 需要提供任务编号 id。", true)
        val job = findJob(raw)
            ?: return ToolOutcome("没有找到后台任务：$raw（用 action=list 查看现有任务）。", true)
        val maxChars = 6_000
        val builder = StringBuilder()
        builder.append("任务：").append(job.id)
        builder.append("  状态：").append(job.statusLabel())
        job.exitCode?.let { builder.append("  退出码：").append(it) }
        builder.append('\n').append("日志：").append(job.logPath).append('\n')
        if (offset >= 0L) {
            val slice = job.logBuffer.readSince(offset, maxChars)
            if (slice.truncated) {
                builder.append("注意：偏移 ").append(offset).append(" 之前的输出已被内存缓冲淘汰，最早保留偏移为 ")
                    .append(slice.retainedFrom).append("；完整日志见上方文件路径。\n")
            }
            if (slice.text.isEmpty()) {
                builder.append("从 offset=").append(slice.nextOffset).append(" 开始没有新的输出。")
                if (job.status == BackgroundJob.STATUS_RUNNING) builder.append("任务仍在运行，稍后再查。")
            } else {
                builder.append(slice.text)
                builder.append("\n\nnext_offset=").append(slice.nextOffset)
                if (slice.remainingChars > 0L) {
                    builder.append("；还有 ").append(slice.remainingChars)
                        .append(" 字符未读，继续用 offset=").append(slice.nextOffset).append(" 读取")
                } else if (job.status == BackgroundJob.STATUS_RUNNING) {
                    builder.append("；任务仍在运行，稍后用 offset=").append(slice.nextOffset).append(" 读取新增输出")
                } else {
                    builder.append("；任务已结束，没有更多输出")
                }
            }
            return ToolOutcome(builder.toString())
        }
        val safeLines = lines.coerceIn(1, 500)
        val tail = job.logBuffer.tail(safeLines, maxChars)
        if (job.logBuffer.bufferedFrom > 0L) {
            builder.append("注意：更早的输出已从内存缓冲淘汰（保留从偏移 ")
                .append(job.logBuffer.bufferedFrom).append(" 开始），完整日志见上方文件路径。\n")
        }
        val next = job.logBuffer.total
        builder.append("最近输出（next_offset=").append(next).append("）：\n")
        if (tail.isBlank()) builder.append("（暂时没有输出）") else builder.append(tail)
        builder.append("\n\n后续增量读取用 offset=").append(next)
        return ToolOutcome(builder.toString())
    }

    private fun stopBackgroundJob(id: String): ToolOutcome {
        val raw = id.trim()
        if (raw.isEmpty()) return ToolOutcome("action=stop 需要提供任务编号 id。", true)
        val job = findJob(raw)
            ?: return ToolOutcome("没有找到后台任务：$raw（用 action=list 查看现有任务）。", true)
        if (job.status != BackgroundJob.STATUS_RUNNING) {
            return ToolOutcome("任务 ${job.id} 已经结束（${job.statusLabel()}），不需要停止。\n日志：${job.logPath}")
        }
        job.markStopped()
        runCatching { job.session.close() }
        return ToolOutcome(
            "已停止后台任务 ${job.id}。\n命令：" + job.command.replace('\n', ' ').take(200) +
                "\n日志保留在：" + job.logPath,
        )
    }

    private fun listBackgroundJobs(): ToolOutcome {
        if (jobs.isEmpty()) return ToolOutcome("当前没有后台任务。")
        val now = System.currentTimeMillis()
        val builder = StringBuilder("后台任务（").append(jobs.size).append(" 个）：\n")
        jobs.values.sortedBy { it.startedAt }.forEach { job ->
            val elapsed = ((job.finishedAt ?: now) - job.startedAt).coerceAtLeast(0L) / 1000L
            builder.append("- ").append(job.id).append(" · ").append(job.statusLabel())
            job.exitCode?.let { builder.append(" · 退出码 ").append(it) }
            builder.append(" · ").append(elapsed).append(" 秒 · ")
                .append(job.command.replace('\n', ' ').take(120)).append('\n')
        }
        builder.append("用 action=status 或 logs 查看某个任务的详情，传 id 指定任务。")
        return ToolOutcome(builder.toString())
    }

    override suspend fun checkpointTool(action: String, id: String, note: String): ToolOutcome {
        return when (action.trim().lowercase(Locale.ROOT)) {
            "create" -> {
                val (created, error) = createCheckpointSnapshot(note)
                if (created == null) {
                    ToolOutcome(error ?: "创建检查点失败", true)
                } else {
                    val active = jobs.values.count { it.status == BackgroundJob.STATUS_RUNNING }
                    val warning = if (active > 0) "\n提示：当前还有 $active 个后台任务在运行，快照可能只捕捉到中间状态。" else ""
                    ToolOutcome(
                        "已创建检查点：${created.id}\n大小：${formatByteSize(created.sizeBytes)}\n" +
                            "说明：${Checkpoints.sanitizeNote(note).ifBlank { "（无）" }}$warning\n" +
                            "需要回滚时调用 checkpoint(action=restore, id=${created.id})。",
                    )
                }
            }

            "list" -> listCheckpoints()

            "diff" -> {
                val key = id.trim()
                if (!Checkpoints.validId(key)) return ToolOutcome("检查点编号不合法：$key", true)
                val result = linux.run(Checkpoints.diffCommand(key), 60_000L)
                val output = result.output.trim()
                if (result.exitCode != 0 || output.contains(Checkpoints.MISSING_MARKER) || output.contains(Checkpoints.BROKEN_MARKER)) {
                    val reason = output.lineSequence()
                        .filterNot { it == Checkpoints.MISSING_MARKER || it == Checkpoints.BROKEN_MARKER }
                        .joinToString("\n").trim()
                        .ifEmpty { "退出码 " + result.exitCode }
                    return ToolOutcome("对比检查点失败：$reason", true)
                }
                val diffText = output.lines()
                    .filterNot { it == Checkpoints.MISSING_MARKER || it == Checkpoints.BROKEN_MARKER }
                    .joinToString("\n").trim()
                if (diffText.isEmpty()) {
                    ToolOutcome("当前工作目录与检查点 $key 完全一致。")
                } else {
                    ToolOutcome("检查点 $key 与当前工作目录的差异（快照 → 当前）：\n" + diffText.take(outputLimit))
                }
            }

            "restore" -> restoreCheckpoint(id)

            else -> ToolOutcome("action 只能是 create、list、diff、restore。", true)
        }
    }

    private suspend fun createCheckpointSnapshot(note: String): Pair<CreatedCheckpoint?, String?> {
        val created = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        for (attempt in 1..20) {
            val id = if (attempt == 1) "cp-$stamp" else "cp-$stamp-$attempt"
            val result = linux.run(Checkpoints.createCommand(id, note, created), 180_000L)
            val output = result.output.trim()
            if (output.contains(Checkpoints.EXISTS_MARKER)) continue
            if (result.exitCode != 0) {
                val reason = output.lineSequence()
                    .filterNot { it.contains(Checkpoints.OK_MARKER) || it == Checkpoints.EXISTS_MARKER }
                    .joinToString("\n").trim()
                    .ifEmpty { "退出码 " + result.exitCode }
                return null to "创建检查点失败：$reason"
            }
            val markerLine = output.lineSequence().firstOrNull { it.startsWith(Checkpoints.OK_MARKER) }
            if (markerLine == null) {
                return null to "创建检查点失败：容器没有返回成功标记\n" + output.take(500)
            }
            val size = markerLine.removePrefix(Checkpoints.OK_MARKER).trim().split(' ').lastOrNull()?.toLongOrNull() ?: 0L
            return CreatedCheckpoint(id, size) to null
        }
        return null to "创建检查点失败：短时间内同名快照过多，请稍后再试"
    }

    private suspend fun listCheckpoints(): ToolOutcome {
        val result = linux.run(Checkpoints.listCommand(), 30_000L)
        val output = result.output.trim()
        if (result.exitCode != 0) {
            return ToolOutcome("读取检查点列表失败：" + output.ifEmpty { "退出码 " + result.exitCode }.take(600), true)
        }
        val items = Checkpoints.parseList(output)
        if (items.isEmpty()) return ToolOutcome("还没有检查点。需要回滚保护时先调用 checkpoint(action=create)。")
        val builder = StringBuilder("检查点列表（共 ").append(items.size).append(" 个，最多保留 ")
            .append(Checkpoints.MAX_KEEP).append(" 个）：\n")
        items.forEach { item ->
            builder.append("- ").append(item.id)
                .append(" · ").append(item.created.ifBlank { "时间未知" })
                .append(" · ").append(formatByteSize(item.sizeBytes))
            if (item.note.isNotBlank()) builder.append(" · ").append(item.note)
            builder.append('\n')
        }
        builder.append("对比用 checkpoint(action=diff, id=...)；恢复用 checkpoint(action=restore, id=...)。")
        return ToolOutcome(builder.toString())
    }

    private suspend fun restoreCheckpoint(id: String): ToolOutcome {
        val key = id.trim()
        if (!Checkpoints.validId(key)) return ToolOutcome("检查点编号不合法：$key", true)
        val active = jobs.values.count { it.status == BackgroundJob.STATUS_RUNNING }
        if (active > 0) {
            return ToolOutcome("还有 $active 个后台任务在运行，先停止它们再恢复检查点，避免文件被同时改写。", true)
        }
        val archive = Checkpoints.ROOT + "/" + key + "/workspace.tar.gz"
        val check = linux.run("if [ -f " + ContainerFiles.quote(archive) + " ]; then echo '__RIOLU_FOUND__'; else echo '__RIOLU_MISSING__'; fi", 10_000L)
        if (!check.output.contains("__RIOLU_FOUND__")) {
            return ToolOutcome("检查点不存在或已损坏：$key（用 action=list 查看可用检查点）。", true)
        }
        val (safety, safetyError) = createCheckpointSnapshot("恢复 $key 前自动备份")
        if (safety == null) {
            return ToolOutcome("恢复已取消：无法先备份当前工作目录。\n" + (safetyError ?: ""), true)
        }
        val result = linux.run(Checkpoints.restoreCommand(key), 180_000L)
        val output = result.output.trim()
        if (result.exitCode != 0 || !output.contains(Checkpoints.RESTORE_OK_MARKER)) {
            val reason = output.lineSequence()
                .filterNot { it == Checkpoints.RESTORE_OK_MARKER || it == Checkpoints.MISSING_MARKER || it == Checkpoints.BROKEN_MARKER }
                .joinToString("\n").trim()
                .ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome(
                "恢复检查点 $key 失败：$reason\n当前状态已提前备份到：${safety.id}（可用它再次恢复）",
                true,
            )
        }
        return ToolOutcome(
            "已把工作目录 /root 恢复到检查点 $key。\n" +
                "恢复前的状态自动备份为：${safety.id}\n" +
                "运行数据目录（.riolu、.riolu-checkpoints、.cache）保持不变。",
        )
    }

    override suspend fun todoTool(action: String, items: List<TodoItem>, explanation: String): ToolOutcome {
        return when (action.trim().lowercase(Locale.ROOT)) {
            "read" -> {
                val path = ContainerFiles.quote(TODO_FILE)
                val result = linux.run(
                    "if [ -f $path ]; then cat -- $path; else echo '__RIOLU_TODO_EMPTY__'; fi",
                    30_000L,
                )
                if (result.exitCode != 0) {
                    return ToolOutcome("读取任务清单失败：" + result.output.trim().take(600), true)
                }
                val raw = result.output.trim()
                if (raw.isEmpty() || raw == "__RIOLU_TODO_EMPTY__") {
                    return ToolOutcome("当前没有任务清单。可以用 action=write 写入清单。")
                }
                val (state, error) = TodoList.decode(raw)
                if (state == null) return ToolOutcome(error ?: "读取任务清单失败", true)
                ToolOutcome(TodoList.render(state.items, state.explanation))
            }

            "write" -> {
                val json = TodoList.encode(items, explanation, System.currentTimeMillis())
                val commands = "set -e\n" + ContainerFiles.writeCommands(TODO_FILE, json).joinToString("\n")
                val result = linux.run(commands, 30_000L)
                if (result.exitCode != 0) {
                    return ToolOutcome("写入任务清单失败：" + result.output.trim().take(600), true)
                }
                if (items.isEmpty()) {
                    ToolOutcome("任务清单已清空。")
                } else {
                    ToolOutcome("任务清单已更新。\n" + TodoList.render(items, explanation))
                }
            }

            else -> ToolOutcome("action 只能是 read 或 write。", true)
        }
    }

    override suspend fun workspaceTool(action: String, id: String, query: String, limit: Int): ToolOutcome {
        return when (action.trim().lowercase(Locale.ROOT)) {
            "status" -> workspaceStatus()
            "memory" -> {
                val count = limit.coerceIn(1, 20)
                val text = query.trim()
                if (text.isEmpty()) {
                    memoryTool("recent", "", "", -1L, count, "", 0.0)
                } else {
                    memoryTool("search", "", text, -1L, count, "", 0.0)
                }
            }
            "rollback" -> {
                val requested = id.trim()
                val key = if (requested.isEmpty()) {
                    latestCheckpoint()?.id
                        ?: return ToolOutcome("还没有检查点，无法回滚。需要保护现场时先调用 checkpoint(action=create)。", true)
                } else {
                    if (!Checkpoints.validId(requested)) return ToolOutcome("检查点编号不合法：$requested", true)
                    requested
                }
                val outcome = restoreCheckpoint(key)
                if (outcome.isError) outcome else ToolOutcome("工作区已回滚：\n" + outcome.output)
            }
            else -> ToolOutcome("action 只能是 status、memory、rollback。", true)
        }
    }

    private suspend fun workspaceStatus(): ToolOutcome {
        val statCmd = "cd /root || exit 2; " +
            "files=\$(find . -type f ! -path './.riolu-checkpoints/*' ! -path './.riolu/*' ! -path './.cache/*' 2>/dev/null | wc -l | tr -d ' '); " +
            "size=\$(du -sk . 2>/dev/null | cut -f1 | tr -d ' '); " +
            "echo '__RIOLU_WS_STAT__|'\$files'|'\$size; " +
            "ls -1A . 2>/dev/null | grep -v -E '^\\.(riolu|riolu-checkpoints|cache)\$' | head -20"
        val stat = linux.run(statCmd, 30_000L)
        if (stat.exitCode != 0) {
            return ToolOutcome("读取工作区状态失败：" + stat.output.trim().ifEmpty { "退出码 " + stat.exitCode }.take(600), true)
        }
        val statLines = stat.output.lines().map { it.trimEnd('\r') }
        val markerIndex = statLines.indexOfFirst { it.startsWith("__RIOLU_WS_STAT__|") }
        if (markerIndex < 0) {
            return ToolOutcome("读取工作区状态失败：容器没有返回统计信息。", true)
        }
        val statParts = statLines[markerIndex].removePrefix("__RIOLU_WS_STAT__|").split('|')
        val files = statParts.getOrNull(0)?.trim()?.toLongOrNull() ?: 0L
        val sizeKb = statParts.getOrNull(1)?.trim()?.toLongOrNull() ?: 0L
        val entries = statLines.drop(markerIndex + 1).map { it.trim() }.filter { it.isNotEmpty() }.take(20)

        val builder = StringBuilder()
        builder.append("工作区 /root：").append(files).append(" 个文件，占用约 ")
            .append(formatByteSize(sizeKb * 1024L)).append("（含运行数据目录）\n")
        builder.append("顶层条目（最多 20 个）：\n")
        if (entries.isEmpty()) builder.append("（空）\n") else {
            entries.forEach { builder.append("- ").append(it).append('\n') }
        }

        val todo = todoTool("read", emptyList(), "")
        builder.append("任务清单：\n")
        if (todo.isError) {
            builder.append(todo.output.take(600)).append('\n')
        } else if (todo.output.startsWith("当前没有任务清单")) {
            builder.append("暂无任务清单（可用 todo 工具写入）\n")
        } else {
            builder.append(todo.output.take(1500)).append('\n')
        }

        val list = linux.run(Checkpoints.listCommand(), 30_000L)
        val checkpoints = if (list.exitCode == 0) Checkpoints.parseList(list.output) else emptyList()
        if (checkpoints.isEmpty()) {
            builder.append("检查点：暂无（修改文件前可用 checkpoint(action=create) 创建）\n")
        } else {
            builder.append("检查点：共 ").append(checkpoints.size).append(" 个，最近 ")
                .append(minOf(3, checkpoints.size)).append(" 个：\n")
            checkpoints.take(3).forEach { item ->
                builder.append("- ").append(item.id)
                    .append(" · ").append(item.created.ifBlank { "时间未知" })
                    .append(" · ").append(formatByteSize(item.sizeBytes))
                if (item.note.isNotBlank()) builder.append(" · ").append(item.note)
                builder.append('\n')
            }
        }

        val memory = memoryTool("status", "", "", -1L, 5, "", 0.0)
        builder.append("长期记忆：").append(memory.output.trim().take(400)).append('\n')
        builder.append("查看具体记忆用 workspace(action=memory, query=...)；回滚用 workspace(action=rollback)。")
        return ToolOutcome(builder.toString().take(outputLimit))
    }

    private suspend fun latestCheckpoint(): CheckpointInfo? {
        val result = linux.run(Checkpoints.listCommand(), 30_000L)
        if (result.exitCode != 0) return null
        return Checkpoints.parseList(result.output).firstOrNull()
    }

    override suspend fun diffFile(
        path: String,
        other: String,
        checkpoint: String,
        context: Int,
        offset: Int,
        maxLines: Int,
    ): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("path 不能为空。", true)
        val newGuest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：$cleaned。请传工作区内的相对路径（相对 /root）。", true)
        if (newGuest == ContainerFiles.HOME) return ToolOutcome("diff_file 只比较单个文件，不能比较整个 /root。", true)
        val otherRaw = other.trim()
        val checkpointRaw = checkpoint.trim()
        if (otherRaw.isNotEmpty() && checkpointRaw.isNotEmpty()) {
            return ToolOutcome("other 和 checkpoint 只能选一个。", true)
        }
        val ctx = context.coerceIn(0, 10)
        val start = offset.coerceAtLeast(0)
        val max = maxLines.coerceIn(20, 400)
        val relNew = newGuest.removePrefix(ContainerFiles.HOME + "/")

        val oldGuest: String?
        val checkpointId: String?
        if (otherRaw.isNotEmpty()) {
            val resolved = ContainerFiles.resolveWorkPath(otherRaw)
                ?: return ToolOutcome("other 路径不合法：$otherRaw。请传工作区内的相对路径（相对 /root）。", true)
            if (resolved == ContainerFiles.HOME) return ToolOutcome("diff_file 只比较单个文件。", true)
            oldGuest = resolved
            checkpointId = null
        } else {
            oldGuest = null
            checkpointId = checkpointRaw.ifEmpty {
                latestCheckpoint()?.id
                    ?: return ToolOutcome("还没有检查点，无法与历史版本对比。可以传 other 比较两个当前文件，或先创建检查点。", true)
            }
            if (!Checkpoints.validId(checkpointId)) return ToolOutcome("检查点编号不合法：$checkpointId", true)
        }

        val command = if (oldGuest != null) {
            FileDiff.twoFilesCommand(oldGuest, newGuest, ctx, start, max)
        } else {
            FileDiff.checkpointCommand(newGuest, checkpointId!!, ctx, start, max)
        }
        val result = linux.run(command, 60_000L)
        return when (val parsed = FileDiff.parse(result.output)) {
            is FileDiffResult.Failure -> ToolOutcome("对比文件失败：" + parsed.message, true)
            is FileDiffResult.Same -> {
                val title = if (oldGuest != null) {
                    "「" + oldGuest.removePrefix(ContainerFiles.HOME + "/") + "」与「" + relNew + "」"
                } else {
                    "检查点 $checkpointId 的快照与当前文件「$relNew」"
                }
                ToolOutcome("$title 完全一致，没有差异。")
            }
            is FileDiffResult.Diff -> formatFileDiff(parsed, oldGuest, checkpointId, relNew)
        }
    }

    private fun formatFileDiff(
        diff: FileDiffResult.Diff,
        oldGuest: String?,
        checkpointId: String?,
        relNew: String,
    ): ToolOutcome {
        val builder = StringBuilder()
        if (oldGuest != null) {
            val relOld = oldGuest.removePrefix(ContainerFiles.HOME + "/")
            builder.append("文件差异：").append(relOld).append(" → ").append(relNew).append('\n')
        } else {
            builder.append("文件差异：检查点 ").append(checkpointId).append(" 的快照 → 当前 ").append(relNew).append('\n')
        }
        if (!diff.oldExists) {
            if (oldGuest != null) builder.append("注意：旧文件不存在，以下差异视为整段新增。\n")
            else builder.append("注意：检查点快照中不存在该文件，以下差异视为整段新增。\n")
        }
        if (!diff.newExists) builder.append("注意：当前文件中不存在该路径，以下差异视为整段删除。\n")
        builder.append("差异统计：共 ").append(diff.totalLines).append(" 行，新增（+）")
            .append(diff.added).append(" 行，删除（-）").append(diff.removed).append(" 行\n")
        if (diff.offset >= diff.totalLines) {
            builder.append("offset=").append(diff.offset).append(" 超出差异总行数 ")
                .append(diff.totalLines).append("，没有更多内容。")
            return ToolOutcome(builder.toString())
        }
        if (diff.text.isNotBlank()) {
            builder.append(diff.text).append('\n').append('\n')
        } else {
            builder.append("（这次没有取到差异正文，请减小 max_lines 或稍后重试）\n\n")
        }
        val next = diff.offset + diff.shownLines
        if (next < diff.totalLines) {
            builder.append("已显示第 ").append(diff.offset + 1).append('-').append(next)
                .append(" 行（共 ").append(diff.totalLines).append(" 行）。继续读取请传 offset=")
                .append(next).append("。")
        } else {
            builder.append("已显示全部差异。")
        }
        val text = builder.toString()
        return if (text.length > 24_000) {
            ToolOutcome(text.take(24_000) + "\n…（本次差异输出过长已截断，请减小 context 或 max_lines 后重试）")
        } else {
            ToolOutcome(text)
        }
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
                    runCatchingCancellable {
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
            error.rethrowIfCancellation()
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
            error.rethrowIfCancellation()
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
            error.rethrowIfCancellation()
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
        val page = runCatchingCancellable {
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
        val fallback = runCatchingCancellable { bingSearch(fallbackQuery, candidateLimit) }.getOrElse { emptyList() }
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
        val rss = runCatchingCancellable {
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
                    runCatchingCancellable {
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
                error.rethrowIfCancellation()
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
                val next = runCatchingCancellable { current.resolve(location.trim()) }.getOrNull()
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

    private fun displayWorkPath(path: String): String = when {
        path == ContainerFiles.HOME -> "/root"
        path.startsWith(ContainerFiles.HOME + "/") -> path.removePrefix(ContainerFiles.HOME + "/")
        else -> path
    }

    private fun parseStatLine(line: String): StatEntry? {
        val parts = line.split("|", limit = 5)
        if (parts.size < 5) return null
        return StatEntry(
            mtime = parts[0].toLongOrNull() ?: 0L,
            type = parts[1],
            size = parts[2].toLongOrNull() ?: 0L,
            mode = parts[3],
            path = parts[4],
        )
    }

    private fun formatBytes(size: Long): String = when {
        size >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", size / (1024.0 * 1024.0))
        size >= 1024L -> String.format(Locale.ROOT, "%.1f KB", size / 1024.0)
        else -> size.toString() + " B"
    }

    private fun formatTime(epochSeconds: Long): String {
        if (epochSeconds <= 0L) return "未知"
        return runCatchingCancellable {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(epochSeconds * 1000L)) +
                "（" + epochSeconds + "）"
        }.getOrDefault(epochSeconds.toString())
    }

    private fun translateFileType(type: String): String {
        val lower = type.lowercase(Locale.ROOT)
        return when {
            lower.contains("directory") -> "目录"
            lower.contains("symbolic") || lower.contains("link") -> "符号链接"
            lower.contains("regular") || lower == "file" -> "普通文件"
            lower.contains("character") -> "字符设备"
            lower.contains("block") -> "块设备"
            lower.contains("fifo") || lower.contains("pipe") -> "管道"
            lower.contains("socket") -> "套接字"
            else -> type
        }
    }

    private suspend fun containerIsDirectory(guest: String): Boolean {
        val q = ContainerFiles.quote(guest)
        val result = linux.run("if [ -d $q ]; then echo D; else echo N; fi", 10_000L)
        return result.output.lines().any { it.trim() == "D" }
    }

    private suspend fun containerPathKind(guest: String): String {
        val q = ContainerFiles.quote(guest)
        val result = linux.run(
            "if [ -f $q ]; then echo F; elif [ -L $q ]; then echo L; elif [ -e $q ]; then echo O; else echo N; fi",
            10_000L,
        )
        return result.output.lines().map { it.trim() }.lastOrNull { it in setOf("F", "L", "O", "N") } ?: "N"
    }

    private suspend fun readPatchFile(guest: String): PatchRead {
        val result = linux.run(ContainerFiles.patchReadCommand(guest), 30_000L)
        if (result.exitCode != 0) {
            val out = result.output.trim()
            if (result.exitCode == 2 && out.contains("文件不存在")) {
                return PatchRead(ok = true, exists = false, content = null, error = null)
            }
            return PatchRead(
                ok = false,
                exists = false,
                content = null,
                error = out.ifEmpty { "退出码 " + result.exitCode }.take(400),
            )
        }
        val bytes = runCatchingCancellable { Base64.getMimeDecoder().decode(result.output.trim()) }.getOrNull()
            ?: return PatchRead(ok = false, exists = false, content = null, error = "文件内容无法解码")
        if (bytes.any { it == 0.toByte() }) {
            return PatchRead(ok = false, exists = false, content = null, error = "文件包含二进制内容，apply_patch 只处理文本")
        }
        val content = String(bytes, Charsets.UTF_8)
        if (!content.toByteArray(Charsets.UTF_8).contentEquals(bytes)) {
            return PatchRead(ok = false, exists = false, content = null, error = "文件不是有效的 UTF-8 文本")
        }
        return PatchRead(ok = true, exists = true, content = content, error = null)
    }

    private data class StatEntry(
        val mtime: Long,
        val type: String,
        val size: Long,
        val mode: String,
        val path: String,
    )

    private data class PatchRead(
        val ok: Boolean,
        val exists: Boolean,
        val content: String?,
        val error: String?,
    )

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

    private fun formatByteSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private data class CreatedCheckpoint(val id: String, val sizeBytes: Long)

    /** 一个后台任务：容器会话、累计输出和结束状态都由宿主保存 */
    private class BackgroundJob(
        val id: String,
        val command: String,
        val logPath: String,
        val scriptPath: String,
        val session: LinuxSession,
        val startedAt: Long,
    ) {
        val logBuffer = JobLogBuffer(JOB_BUFFER_CHARS)

        @Volatile
        var status: String = STATUS_RUNNING
            private set

        @Volatile
        var exitCode: Int? = null
            private set

        @Volatile
        var error: String? = null
            private set

        @Volatile
        var finishedAt: Long? = null
            private set

        @Synchronized
        fun append(text: String) {
            if (text.isEmpty()) return
            logBuffer.append(text.replace("\r\n", "\n"))
        }

        @Synchronized
        fun markExited(code: Int) {
            if (status != STATUS_RUNNING) return
            exitCode = code
            status = if (code == 0) STATUS_COMPLETED else STATUS_FAILED
            finishedAt = System.currentTimeMillis()
        }

        @Synchronized
        fun markFailed(message: String) {
            if (status != STATUS_RUNNING) return
            status = STATUS_FAILED
            error = message
            exitCode = exitCode ?: -1
            finishedAt = System.currentTimeMillis()
        }

        @Synchronized
        fun markStopped() {
            if (status != STATUS_RUNNING) return
            status = STATUS_STOPPED
            finishedAt = System.currentTimeMillis()
        }

        fun statusLabel(): String = when (status) {
            STATUS_RUNNING -> "运行中（running）"
            STATUS_COMPLETED -> "已完成（completed）"
            STATUS_FAILED -> "失败（failed）"
            STATUS_STOPPED -> "已停止（stopped）"
            else -> status
        }

        companion object {
            const val STATUS_RUNNING = "running"
            const val STATUS_COMPLETED = "completed"
            const val STATUS_FAILED = "failed"
            const val STATUS_STOPPED = "stopped"
        }
    }

    private companion object {
        const val JOB_DIR = "/root/.riolu/jobs"
        const val TODO_FILE = "/root/.riolu/todo.json"
        const val MAX_ACTIVE_JOBS = 6
        const val MAX_RETAINED_JOBS = 30
        const val JOB_BUFFER_CHARS = 128 * 1024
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
