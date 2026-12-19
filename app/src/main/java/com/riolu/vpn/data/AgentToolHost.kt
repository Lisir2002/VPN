package com.riolu.vpn.data

import android.content.Context
import android.net.Uri
import com.riolu.vpn.core.agent.CheckpointInfo
import com.riolu.vpn.core.agent.Checkpoints
import com.riolu.vpn.core.agent.ContainerFiles
import com.riolu.vpn.core.agent.FileDiff
import com.riolu.vpn.core.agent.FileDiffResult
import com.riolu.vpn.core.agent.GitHubSearchPage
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
import com.riolu.vpn.core.agent.MemoryScope
import com.riolu.vpn.core.agent.MemorySql
import com.riolu.vpn.core.agent.MemoryTierPolicy
import com.riolu.vpn.core.agent.SearchFailureClassifier
import com.riolu.vpn.core.agent.SearchProviderConfig
import com.riolu.vpn.core.agent.StructuredDataInspector
import com.riolu.vpn.core.agent.ScratchMemory
import com.riolu.vpn.core.agent.ScratchWorkspace
import com.riolu.vpn.core.agent.ArchiveExtractor
import com.riolu.vpn.core.agent.multimodal.AndroidFrameResult
import com.riolu.vpn.core.agent.multimodal.AndroidVideoSupport
import com.riolu.vpn.core.agent.video.FramePlanResult
import com.riolu.vpn.core.agent.video.SubtitleExtraction
import com.riolu.vpn.core.agent.video.VideoFramePlan
import com.riolu.vpn.core.agent.video.VideoFrameRecord
import com.riolu.vpn.core.agent.video.VideoFrameStore
import com.riolu.vpn.core.agent.video.VideoMetadata
import com.riolu.vpn.core.agent.video.VideoProbe
import com.riolu.vpn.core.agent.video.VideoView
import com.riolu.vpn.core.agent.AttachmentCompleteness
import com.riolu.vpn.core.agent.ConversationFiles
import com.riolu.vpn.core.agent.DocumentBodyExtractor
import com.riolu.vpn.core.agent.DocumentExtractResult
import com.riolu.vpn.core.agent.DocumentExtractView
import com.riolu.vpn.core.agent.AttachmentExtractor
import com.riolu.vpn.core.agent.AttachmentFiles
import com.riolu.vpn.core.agent.grounding.FetchError
import com.riolu.vpn.core.agent.grounding.FetchErrorClassifier
import com.riolu.vpn.core.agent.grounding.FetchedPage
import com.riolu.vpn.core.agent.grounding.FileKind
import com.riolu.vpn.core.agent.grounding.FileKindDetector
import com.riolu.vpn.core.agent.grounding.WebPageParser
import com.riolu.vpn.core.agent.AttachmentInbox
import com.riolu.vpn.core.agent.AttachmentResolver
import com.riolu.vpn.core.agent.ResolvedAttachment
import com.riolu.vpn.core.agent.AttachmentRecord
import com.riolu.vpn.core.agent.AttachmentStatus
import com.riolu.vpn.core.agent.AttachmentType
import com.riolu.vpn.core.agent.ShadowRef
import com.riolu.vpn.core.agent.SliceRecord
import com.riolu.vpn.core.agent.SliceStore
import com.riolu.vpn.core.agent.TurnRefs
import com.riolu.vpn.core.agent.asAttachmentRecord
import com.riolu.vpn.linux.ocr.OcrAdapterFactory
import com.riolu.vpn.linux.ocr.OcrStatus
import com.riolu.vpn.core.agent.MemoryRecord
import com.riolu.vpn.core.agent.multimodal.AndroidImageEncoder
import com.riolu.vpn.core.agent.multimodal.EncodedMedia
import com.riolu.vpn.core.agent.multimodal.ImageEncodingPolicy
import com.riolu.vpn.core.agent.multimodal.ImageSourceInfo
import com.riolu.vpn.core.agent.multimodal.MediaKind
import com.riolu.vpn.core.agent.multimodal.MediaMapping
import com.riolu.vpn.core.agent.multimodal.MediaTier
import com.riolu.vpn.core.agent.multimodal.PixelRect
import com.riolu.vpn.core.agent.multimodal.RegionEncodeResult
import com.riolu.vpn.core.agent.multimodal.SliceLedger
import com.riolu.vpn.core.agent.multimodal.SlicePlan
import com.riolu.vpn.core.agent.text.TextNormalizer
import com.riolu.vpn.core.agent.MemorySchemaReport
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
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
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
    private val appContext: Context,
    /** 历史消息中的附件引用；收件箱记录缺失时用于形成影子占位项 */
    private val shadowRefs: suspend (conversationId: String) -> List<ShadowRef> = { emptyList() },
) : ToolHost {

    /**
     * 当前轮尚未持久化的内存消息附件引用。
     *
     * 消息落盘发生在整轮结束之后，运行期间收件箱与历史消息都看不到本轮引用；这里按会话
     * 暂存本轮引用供工具链路解析。键为会话标识，只对绑定会话生效，避免跨会话串读。
     */
    @Volatile
    private var turnRefs: TurnRefs = TurnRefs("", emptyList())

    /** 绑定当前轮内存消息里的附件引用；会话标识为空时不写入，防止落到无归属上下文 */
    fun bindTurnRefs(conversationId: String, refs: List<ShadowRef>) {
        if (conversationId.isBlank()) return
        turnRefs = TurnRefs(conversationId, refs)
    }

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

    /** 网页搜索业务单独拆出，宿主只负责注入容器与 HTTP 能力 */
    private val webSearchHost = WebSearchHost(
        linux = linux,
        mobileUserAgent = mobileUserAgent,
        workspaceId = { currentWorkspaceId() },
        taskId = { currentTaskId() },
        resolvePins = { raw -> resolveCurlPins(raw) },
        fetchTextRetry = { url, headers, method, body, attempts ->
            fetchPublicTextRetry(url, headers, method, body, attempts)
        },
    )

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
        val isTruncated = result.truncated || body.length > outputLimit
        val spillFile = if (isTruncated) spillToolOutput("shell", body) else null
        val spillPath = spillFile?.let { scratchContainerLogPath(it) }
        val clipped = clipToolBody(
            body = body,
            limit = outputLimit,
            captureTruncated = result.truncated,
            hint = if (spillPath != null) {
                "捕获到的内容已自动保存到临时目录 $spillPath；请用 read_file、search_files 或 extract_data 分页/按字段查看，" +
                    "不要再次直接打印整段 HTML、JSON 或日志"
            } else {
                "请把完整输出重定向到临时目录 logs/ 下的文件，再用 extract_data、search_files、grep 或 read_file 分页读取"
            },
        )
        return ToolOutcome(
            output = prefix + clipped,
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

    override suspend fun extractDataTool(
        path: String,
        action: String,
        key: String,
        script: String,
        offset: Int,
        limit: Int,
    ): ToolOutcome = withContext(Dispatchers.IO) {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return@withContext ToolOutcome("path 不能为空，请传工作区内文件路径。", true)
        val relative = when {
            cleaned == "/root" || cleaned == "/root/" -> return@withContext ToolOutcome("path 需要指向具体文件，不能是工作区根目录。", true)
            cleaned.startsWith("/root/") -> cleaned.removePrefix("/root/")
            cleaned.startsWith("/") -> return@withContext ToolOutcome(
                "extract_data 只读取工作区内的文件（相对 /root）；系统文件请用 read_file。",
                true,
            )
            else -> cleaned
        }
        val workDir = linux.workDir(currentWorkspaceId())
        val rootPath = workDir.canonicalFile.toPath()
        val file = runCatching { File(workDir, relative).canonicalFile }.getOrNull()
            ?: return@withContext ToolOutcome("路径不合法：$cleaned", true)
        if (file.toPath() == rootPath || !file.toPath().startsWith(rootPath)) {
            return@withContext ToolOutcome("路径不合法：$cleaned 超出当前工作区范围。", true)
        }
        if (!file.isFile) return@withContext ToolOutcome("文件不存在：$cleaned。请确认路径，或先用 list_dir / download_file 保存文件。", true)
        if (file.length() > StructuredDataInspector.MAX_FILE_BYTES) {
            val mb = String.format(Locale.US, "%.1f", file.length() / (1024.0 * 1024.0))
            return@withContext ToolOutcome(
                "文件过大（$mb MB），extract_data 最多读取 ${StructuredDataInspector.MAX_FILE_BYTES / (1024 * 1024)}MB；" +
                    "请用 shell 的 grep/python3 只在文件内提取需要的少量字段，并把结果写入小文件后再查看。",
                true,
            )
        }
        try {
            val bytes = file.readBytes()
            if (bytes.any { it == 0.toByte() }) {
                return@withContext ToolOutcome("文件是二进制内容，不能按 JSON/HTML 解析：$cleaned", true)
            }
            val text = String(bytes, Charsets.UTF_8)
            val (output, isError) = StructuredDataInspector.inspect(
                fileName = relative,
                content = text,
                action = action,
                key = key,
                script = script,
                offset = offset,
                limit = limit,
            )
            ToolOutcome(output, isError)
        } catch (error: Throwable) {
            error.rethrowIfCancellation()
            ToolOutcome("读取或解析文件失败：" + (error.message ?: "未知原因"), true)
        }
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
                val addresses = try {
                    resolvePublicAddresses(current)
                } catch (error: Throwable) {
                    error.rethrowIfCancellation()
                    return ToolOutcome("下载失败：" + (error.message ?: "目标地址不在允许范围"), true)
                }
                val resolveArg = UrlGuard.curlResolveArg(current, addresses)
                val resolvePart = if (resolveArg == null) "" else "--resolve " + ContainerFiles.quote(resolveArg) + " "
                val command = "code=\$(/usr/bin/curl -sS --max-time 60 --proto '=http,https' --max-redirs 0 --max-filesize " + ContainerFiles.DOWNLOAD_MAX_BYTES +
                    " " + resolvePart +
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
            val addresses = try {
                resolvePublicAddresses(current)
            } catch (error: Throwable) {
                error.rethrowIfCancellation()
                return ToolOutcome("请求失败：" + (error.message ?: "目标地址不在允许范围"), true)
            }
            val (response, error) = containerHttpOnce(current.toString(), currentMethod, currentBody, headers, addresses)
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
            val httpBody = response.body
            val httpSpill = if (httpBody.length > outputLimit) spillToolOutput("http", httpBody) else null
            val httpHint = if (httpSpill != null) {
                "响应内容已自动保存到临时目录 " + scratchContainerLogPath(httpSpill) +
                    "；请用 extract_data 按字段提取或 search_files/read_file 分页查看"
            } else {
                "HTTP 响应过大；请用 download_file 或 shell 的 curl -o 保存到临时目录文件，再用 extract_data 按字段提取"
            }
            return ToolOutcome(
                "HTTP " + response.status + "\n" + clipToolBody(
                    body = httpBody,
                    limit = outputLimit,
                    hint = httpHint,
                ),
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
        pinnedAddresses: List<InetAddress>,
    ): Pair<ContainerHttpResponse?, String> {
        if (!linux.ensureCurl()) return null to "容器内缺少 curl 且安装失败，无法校验目标地址"
        val script = runCatching { ContainerHttp.buildCommand(url, method, body, headers, pinnedAddresses) }
            .getOrElse { error -> return null to (error.message ?: "请求命令构造失败") }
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

    /**
     * 解析并校验目标地址：IP 字面量直接判定；域名走容器内 DoH（按 IP 固定解析服务），
     * 再要求全部解析结果都是公网单播地址。解析失败或结果含内网地址时抛出异常。
     */
    private suspend fun resolvePublicAddresses(uri: URI): List<InetAddress> {
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") throw IllegalArgumentException("地址不合法")
        val host = uri.host ?: throw IllegalArgumentException("地址不合法")
        if (UrlGuard.isBlockedHostName(host)) {
            throw IllegalArgumentException("不允许访问本机或内网地址：" + host)
        }
        val normalized = host.trim().trimEnd('.').removeSurrounding("[", "]")
        val literal = UrlGuard.parseLiteralHost(normalized)
        if (literal != null) {
            if (!UrlGuard.isPublicAddress(literal)) {
                throw IllegalArgumentException("不允许访问本机或内网地址：" + host)
            }
            return listOf(literal)
        }
        if (normalized.isEmpty() || normalized.contains(':') || normalized.length > 253 ||
            normalized.any { it.code > 127 || it.isWhitespace() }
        ) {
            throw IllegalArgumentException("域名不合法：" + host)
        }
        val addresses = resolveHostViaDoH(normalized)
        if (UrlGuard.isBlockedResolved(addresses)) {
            throw IllegalArgumentException("域名解析到本机、内网或保留地址：" + host)
        }
        return addresses
    }

    /**
     * 在容器里通过固定 IP 的 DoH 服务解析域名，绕开 VPN fake-ip，避免解析结果被误判或绕过。
     * A 记录为空时再查 AAAA；所有线路都失败时失败关闭，绝不退回系统解析。
     */
    private suspend fun resolveHostViaDoH(host: String): List<InetAddress> {
        if (!linux.ensureCurl()) throw IllegalStateException("容器内缺少 curl，无法校验域名解析结果")
        val encoded = runCatching { URLEncoder.encode(host, "UTF-8") }
            .getOrElse { throw IllegalArgumentException("域名不合法：" + host) }
        val endpoints = listOf(
            Triple("dns.alidns.com", "223.5.5.5", "https://dns.alidns.com/dns-query"),
            Triple("dns.alidns.com", "223.6.6.6", "https://dns.alidns.com/dns-query"),
            Triple("doh.pub", "1.12.12.12", "https://doh.pub/dns-query"),
            Triple("doh.pub", "120.53.53.53", "https://doh.pub/dns-query"),
        )
        var lastReason = "无解析结果"
        for (recordType in listOf(1, 28)) {
            for ((endpointHost, endpointIp, endpointUrl) in endpoints) {
                val query = endpointUrl + "?name=" + encoded + "&type=" + if (recordType == 1) "A" else "AAAA"
                val command = "/usr/bin/curl -sS --connect-timeout 6 --max-time 12 --proto '=https' --resolve " +
                    ContainerFiles.quote("$endpointHost:443:$endpointIp") +
                    " -H 'accept: application/dns-json' " + ContainerFiles.quote(query)
                val result = linux.run(command, 20_000L)
                if (result.exitCode != 0) {
                    lastReason = result.output.trim().take(160).ifEmpty { "curl 退出码 " + result.exitCode }
                    continue
                }
                val parsed = UrlGuard.parseDoHJson(result.output, recordType) ?: continue
                if (parsed.status != 0) {
                    lastReason = "DNS 状态 " + parsed.status
                    if (parsed.status == 3) throw IllegalArgumentException("域名不存在：" + host)
                    continue
                }
                if (parsed.addresses.isNotEmpty()) return parsed.addresses
                // 该线路返回成功但没有对应类型记录，换 AAAA 类型继续查
                break
            }
        }
        throw IllegalStateException("无法解析目标域名：" + host + "（" + lastReason + "）")
    }

    /** 校验目标 URL 并返回 curl --resolve 参数片段；IP 字面量无需固定解析结果 */
    private suspend fun resolveCurlPins(raw: String): List<String> {
        val uri = parseHttpUri(raw) ?: throw IllegalArgumentException("地址不合法")
        val addresses = resolvePublicAddresses(uri)
        val arg = UrlGuard.curlResolveArg(uri, addresses) ?: return emptyList()
        return listOf("--resolve", ContainerFiles.quote(arg))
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
            output = prefix + "退出码 " + result.exitCode + "\n" + clipToolBody(
                body = body,
                limit = outputLimit,
                captureTruncated = result.truncated,
                hint = "请查看任务日志或缩小命令输出范围",
            ),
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
        scope: String,
    ): ToolOutcome {
        val verb = action.trim().lowercase()
        if (!linux.isReady()) {
            return ToolOutcome("本地 Linux 环境还没装好，请先在「我的 → Linux 环境」里下载安装。", true)
        }
        if (!linux.ensureProvisioned()) {
            return ToolOutcome(
                "内置记忆库还没准备好：" + (linux.provisionError() ?: "请到「我的 → Linux 环境」查看状态并重试。"),
                true,
            )
        }
        val count = limit.coerceIn(1, 20)
        val workspaceId = currentWorkspaceId()
        val taskId = currentTaskId()
        val conversationId = if (taskId == "default") "" else taskId

        suspend fun exec(sqlText: String, timeoutMs: Long = 60_000L): Pair<Int, List<String>> {
            val result = memoryDbMutex.withLock {
                linux.runUnprivileged(ContainerProvision.queryScript(sqlText, true), timeoutMs)
            }
            if (result.exitCode != 0) return result.exitCode to listOf(result.output.trim())
            return 0 to result.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        }

        suspend fun fail(prefix: String, code: Int, lines: List<String>): ToolOutcome {
            val detail = lines.firstOrNull()?.takeIf { it.isNotBlank() } ?: "退出码 $code"
            return ToolOutcome(prefix + detail.take(1200), true)
        }

        return when (verb) {
            "store" -> {
                val text = MemoryRanking.normalizeContent(content)
                if (text.isEmpty()) return ToolOutcome("memory_save 需要提供 content（要记住的内容）", true)
                if (text.length > 4000) return ToolOutcome("记忆内容过长（${text.length} 字），请压缩到 4000 字以内。", true)
                val scopeRaw = scope.trim()
                val requested = when {
                    scopeRaw.isEmpty() -> MemoryScope.WORKSPACE
                    else -> MemoryScope.parseOrNull(scopeRaw) ?: return ToolOutcome(
                        "scope 取值非法：$scopeRaw。合法作用域为 global（全局）、workspace（工作区）、conversation（对话）。",
                        true,
                    )
                }
                if (requested == MemoryScope.CONVERSATION && conversationId.isEmpty()) {
                    return ToolOutcome("当前没有对话上下文，不能写入对话级记忆；请改用 workspace 或 global（全局需审批）。", true)
                }
                val kindRaw = kind.trim()
                if (kindRaw.isNotEmpty() && !MemoryRanking.isAllowedKind(kindRaw)) {
                    return ToolOutcome(
                        "kind 取值非法：$kindRaw。合法类型为 preference、fact、task、conclusion、general。",
                        true,
                    )
                }
                val storedKind = MemoryRanking.normalizeKind(kind, text)
                val storedImportance = MemoryRanking.inferImportance(text, storedKind)
                val scopeKey = MemoryTierPolicy.scopeKey(requested, workspaceId, conversationId)
                val parent = MemoryTierPolicy.parentWorkspaceId(requested, workspaceId)
                val storageWorkspace = MemoryTierPolicy.storageWorkspaceId(requested, workspaceId)
                val sqlText = MemorySql.store(
                    text = text,
                    kind = storedKind,
                    importance = storedImportance,
                    workspaceId = storageWorkspace,
                    scope = requested,
                    scopeKey = scopeKey,
                    parentWorkspaceId = parent,
                )
                val (code, rows) = exec(sqlText)
                if (code != 0) return fail("记忆库操作失败：", code, rows)
                val row = rows.lastOrNull() ?: return ToolOutcome("写入成功，但没有返回记忆编号", false)
                val parts = row.split('\t', limit = 2)
                val newId = parts[0]
                val merged = parts.getOrNull(1) == "merged"
                val actionText = if (merged) {
                    "已与已有${requested.displayLabel}记忆 #$newId 合并强化"
                } else {
                    "已存入${requested.displayLabel}记忆 #$newId"
                }
                val hint = if (requested == MemoryScope.GLOBAL) "（已经用户批准）" else ""
                ToolOutcome(
                    "$actionText$hint（类型 $storedKind，重要度 ${String.format(Locale.US, "%.2f", storedImportance)}，PostgreSQL 向量库已保存）",
                )
            }

            "search" -> {
                val text = query.trim()
                if (text.isEmpty()) return ToolOutcome("memory_search(action=search) 需要提供 query（要检索的问题或关键词）", true)
                val kindFilter = MemoryRanking.normalizeKindFilter(kind)
                val vec = MemoryVector.literal(text)
                val sqlText = MemorySql.search(vec, kindFilter, workspaceId, conversationId)
                val (code, rows) = exec(sqlText, 90_000L)
                if (code != 0) return fail("记忆检索失败：", code, rows)
                val records = rows.mapNotNull { line ->
                    val parts = line.split('\t', limit = 9)
                    if (parts.size < 9) return@mapNotNull null
                    val recordId = parts[1].toLongOrNull() ?: return@mapNotNull null
                    val scopeWire = MemoryScope.parseOrNull(parts[0]) ?: MemoryScope.WORKSPACE
                    MemoryRecord(
                        id = recordId,
                        content = parts[8],
                        vectorScore = parts[2].toDoubleOrNull() ?: 0.0,
                        kind = parts[3].ifBlank { "fact" },
                        importance = parts[4].toDoubleOrNull() ?: 0.5,
                        createdAtMillis = parts[5].toLongOrNull() ?: 0L,
                        accessCount = parts[7].toIntOrNull() ?: 0,
                        lastAccessedMillis = parts[6].toLongOrNull() ?: 0L,
                        scope = scopeWire.wire,
                        scopeKey = when (scopeWire) {
                            MemoryScope.GLOBAL -> MemoryScope.GLOBAL_KEY
                            MemoryScope.WORKSPACE -> workspaceId
                            MemoryScope.CONVERSATION -> conversationId
                        },
                        parentWorkspaceId = if (scopeWire == MemoryScope.CONVERSATION) workspaceId else "",
                    )
                }
                val nowMillis = System.currentTimeMillis()
                val floor = minScore.coerceIn(0.0, 1.0)
                val retrieval = MemoryRanking.retrieve(
                    query = text,
                    candidates = records,
                    workspaceId = workspaceId,
                    conversationId = conversationId,
                    limit = count,
                    nowMillis = nowMillis,
                    minScore = floor,
                )
                RioluLogger.i("MemorySearch", retrieval.trace)
                if (retrieval.hits.isEmpty()) {
                    return ToolOutcome(
                        "没有找到相关记忆；可以降低 min_score 或换个关键词。\n" + retrieval.trace,
                    )
                }
                val body = retrieval.hits.joinToString("\n") { hit ->
                    val finalScore = String.format(Locale.US, "%.3f", hit.finalScore)
                    val vectorScore = String.format(Locale.US, "%.3f", hit.record.vectorScore)
                    "• [${hit.scope.displayLabel} · #${hit.record.id} · 综合 $finalScore · 向量 $vectorScore" +
                        " · ${hit.record.kind}] ${hit.record.content}"
                }
                ToolOutcome(
                    ("找到 ${retrieval.hits.size} 条相关记忆（按作用域配额与相关度排序）：\n" +
                        body + "\n" + retrieval.trace).take(outputLimit),
                )
            }

            "recent" -> {
                val sqlText = MemorySql.recent(workspaceId, conversationId, count)
                val (code, rows) = exec(sqlText)
                if (code != 0) return fail("记忆查询失败：", code, rows)
                if (rows.isEmpty()) return ToolOutcome("记忆库还是空的，可以先调用 memory_save 保存内容。")
                val nowSec = System.currentTimeMillis() / 1000L
                val text = rows.map { line ->
                    val parts = line.split('\t', limit = 6)
                    if (parts.size >= 6) {
                        val scopeLabel = MemoryScope.normalize(parts[0]).label
                        val minutes = ((nowSec - (parts[2].toLongOrNull() ?: nowSec)).coerceAtLeast(0L)) / 60L
                        "[$scopeLabel · #${parts[1]} · ${parts[3]} · ${minutes} 分钟前] ${parts[5]}"
                    } else {
                        line
                    }
                }.joinToString("\n")
                ToolOutcome("最近 ${rows.size} 条记忆：\n" + text.take(outputLimit))
            }

            "delete" -> {
                if (id <= 0L) return ToolOutcome("memory_review(action=delete) 需要提供有效的记忆编号 id", true)
                val sqlText = MemorySql.delete(id, workspaceId, conversationId)
                val (code, rows) = exec(sqlText)
                if (code != 0) return fail("删除记忆失败：", code, rows)
                if (rows.isEmpty()) ToolOutcome("没有找到编号为 $id 的记忆，或它不属于当前工作区。", true)
                else ToolOutcome("已删除记忆 #$id")
            }

            "status" -> {
                val sqlText = MemorySql.status(workspaceId, conversationId)
                val (code, rows) = exec(sqlText)
                if (code != 0) return fail("读取记忆状态失败：", code, rows)
                val parts = rows.lastOrNull()?.split('\t') ?: emptyList()
                val convCount = parts.getOrNull(0)?.toLongOrNull() ?: 0L
                val wsCount = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                val globalCount = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                val pendingCount = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                val visibleCount = parts.getOrNull(4)?.toLongOrNull() ?: (convCount + wsCount + globalCount)
                val connectLine = "容器内连接：psql -h ${ContainerProvision.SOCKET_DIR} -p ${ContainerProvision.PGPORT} " +
                    "-U ${ContainerProvision.DB_USER} -d ${ContainerProvision.DATABASE}" +
                    "（仅本机 Unix socket 可用，外部不可连；本机受信任连接，未配置密码，不要在记忆或日志里记录口令）"
                ToolOutcome(
                    "容器记忆库已连接：PostgreSQL + pgvector。对话级 $convCount 条，工作区级 $wsCount 条，" +
                        "全局级 $globalCount 条；当前上下文可用 $visibleCount 条，待审批全局提升 $pendingCount 条。\n" +
                        connectLine,
                )
            }

            "pending" -> {
                val (code, rows) = exec(MemorySql.pendingPromotions(count))
                if (code != 0) return fail("读取待审批提升失败：", code, rows)
                if (rows.isEmpty()) return ToolOutcome("没有待审批的全局记忆提升。")
                val nowSec = System.currentTimeMillis() / 1000L
                val lines = rows.map { line ->
                    val parts = line.split('\t', limit = 5)
                    if (parts.size >= 5) {
                        val minutes = ((nowSec - (parts[3].toLongOrNull() ?: nowSec)).coerceAtLeast(0L)) / 60L
                        "• [#${parts[0]} · ${parts[1]} · 重要度 ${parts[2]} · ${minutes} 分钟前] ${parts[4]}"
                    } else {
                        line
                    }
                }.joinToString("\n")
                ToolOutcome(
                    "待审批的全局记忆提升（请让用户选择：批准写入全局 / 留在工作区 / 丢弃）：\n" +
                        lines + "\n处理时调用 memory_review 的 approve、keep_local 或 reject，并带上对应 id。",
                )
            }

            "approve", "keep_local" -> {
                if (id <= 0L) return ToolOutcome("memory_review(action=$verb) 需要提供待审批提升的编号 id", true)
                val (readCode, readRows) = exec(MemorySql.promotionRow(id), 30_000L)
                if (readCode != 0) return fail("读取待审批提升失败：", readCode, readRows)
                val parts = readRows.lastOrNull()?.split('\t', limit = 6) ?: emptyList()
                if (parts.size < 6) return ToolOutcome("没有找到编号为 $id 的待审批提升，可能已经处理。", true)
                val promotedKind = parts[1].ifBlank { "fact" }
                val promotedImportance = parts[2].toDoubleOrNull() ?: 0.5
                val promotedFrom = parts[4]
                val promotedContent = parts[5]
                val targetScope = if (verb == "approve") MemoryScope.GLOBAL else MemoryScope.WORKSPACE
                val scopeKey = if (targetScope == MemoryScope.GLOBAL) MemoryScope.GLOBAL_KEY else workspaceId
                val storageWorkspace = MemoryTierPolicy.storageWorkspaceId(targetScope, workspaceId)
                val storeText = MemorySql.store(
                    text = promotedContent,
                    kind = promotedKind,
                    importance = promotedImportance,
                    workspaceId = storageWorkspace,
                    scope = targetScope,
                    scopeKey = scopeKey,
                    promotedFrom = promotedFrom,
                )
                val (writeCode, writeRows) = exec(storeText)
                if (writeCode != 0) return fail("写入记忆失败：", writeCode, writeRows)
                val status = if (verb == "approve") "approved" else "local"
                val (updCode, updRows) = exec(MemorySql.updatePromotionStatus(id, status), 30_000L)
                if (updCode != 0) return fail("更新待审批状态失败：", updCode, updRows)
                val storedRow = writeRows.lastOrNull().orEmpty().split('\t', limit = 2)
                val newId = storedRow.firstOrNull().orEmpty().ifBlank { "?" }
                val merged = storedRow.getOrNull(1) == "merged"
                val actionText = if (merged) "已合并到${targetScope.displayLabel}记忆 #$newId" else "已写入${targetScope.displayLabel}记忆 #$newId"
                ToolOutcome("已处理待审批提升 #$id：$actionText。")
            }

            "reject" -> {
                if (id <= 0L) return ToolOutcome("memory_review(action=reject) 需要提供待审批提升的编号 id", true)
                val (code, rows) = exec(MemorySql.updatePromotionStatus(id, "rejected"), 30_000L)
                if (code != 0) return fail("丢弃待审批提升失败：", code, rows)
                if (rows.isEmpty()) ToolOutcome("没有找到编号为 $id 的待审批提升，可能已经处理。", true)
                else ToolOutcome("已丢弃待审批提升 #$id。")
            }

            else -> ToolOutcome(
                "不支持的 action：$action，可用 store / search / recent / status / pending / approve / keep_local / reject / delete；" +
                    "请按用途分别使用 memory_search、memory_save 或 memory_review",
                true,
            )
        }
    }

    override suspend fun memorySchemaTool(): ToolOutcome {
        if (!linux.isReady()) {
            return ToolOutcome("本地 Linux 环境还没装好，请先在「我的 → Linux 环境」里下载安装。", true)
        }
        if (!linux.ensureProvisioned()) {
            return ToolOutcome(
                "内置记忆库还没准备好：" + (linux.provisionError() ?: "请到「我的 → Linux 环境」查看状态并重试。"),
                true,
            )
        }

        suspend fun execSchema(sqlText: String, timeoutMs: Long = 60_000L): Pair<Int, List<String>> {
            val result = memoryDbMutex.withLock {
                linux.runUnprivileged(ContainerProvision.queryScript(sqlText, true), timeoutMs)
            }
            if (result.exitCode != 0) return result.exitCode to listOf(result.output.trim())
            return 0 to result.output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        }

        val (colCode, colRows) = execSchema(MemorySql.schemaColumns())
        if (colCode != 0) {
            val detail = colRows.firstOrNull()?.ifBlank { "退出码 $colCode" } ?: "退出码 $colCode"
            return ToolOutcome("读取记忆表结构失败：" + detail.take(1200), true)
        }
        val (idxCode, idxRows) = execSchema(MemorySql.schemaIndexes())
        if (idxCode != 0) {
            val detail = idxRows.firstOrNull()?.ifBlank { "退出码 $idxCode" } ?: "退出码 $idxCode"
            return ToolOutcome("读取记忆表索引失败：" + detail.take(1200), true)
        }
        val (extCode, extRows) = execSchema(MemorySql.schemaExtensions())
        if (extCode != 0) {
            val detail = extRows.firstOrNull()?.ifBlank { "退出码 $extCode" } ?: "退出码 $extCode"
            return ToolOutcome("读取数据库扩展失败：" + detail.take(1200), true)
        }
        val (vecCode, vecRows) = execSchema(MemorySql.schemaVectorColumns())
        if (vecCode != 0) {
            val detail = vecRows.firstOrNull()?.ifBlank { "退出码 $vecCode" } ?: "退出码 $vecCode"
            return ToolOutcome("读取向量列信息失败：" + detail.take(1200), true)
        }

        val columns = colRows.mapNotNull(MemorySchemaReport::parseColumn)
        val indexes = idxRows.mapNotNull(MemorySchemaReport::parseIndex)
        val extensions = extRows.mapNotNull(MemorySchemaReport::parseExtension)
        val vectors = vecRows.mapNotNull(MemorySchemaReport::parseVector)
        if (columns.isEmpty()) {
            return ToolOutcome("查询成功，但没有读取到记忆表的列定义；请确认记忆库已完成初始化。", true)
        }
        return ToolOutcome(MemorySchemaReport.format(columns, indexes, extensions, vectors))
    }

    private fun inbox() = AttachmentInbox(File(appContext.filesDir, "attachments"))

    /** 会话标识只取末尾片段用于诊断输出；不展示完整标识，避免泄露会话编号 */
    private fun sessionTag(conv: String): String =
        if (conv.isBlank() || conv == "default") "default" else conv.takeLast(8)

    private val imageEncoder = AndroidImageEncoder()

    private val videoSupport = AndroidVideoSupport()

    /** 取当前会话收件箱里的指定附件；找不到返回 null */
    suspend fun attachmentRecord(id: String): AttachmentRecord? = inbox().get(currentTaskId(), id)

    /** 收件箱记录缺失时，按历史消息引用构建影子占位记录；都查不到返回 null */
    suspend fun resolveRecord(id: String): AttachmentRecord? = resolveResolved(id)?.record

    /** 解析记录并标注命中来源：收件箱、本轮引用、历史影子或切片产物；同时标注原件是否存在 */
    private suspend fun resolveResolved(id: String): ResolvedAttachment? {
        val conv = currentTaskId()
        return AttachmentResolver(inbox()).resolve(id, conv, turnRefs.visibleTo(conv), shadowRefs(conv))
    }

    /** 列出当前会话收件箱记录，并补上本轮内存引用与历史消息影子项 */
    suspend fun listRecords(): List<AttachmentRecord> = listResolved().map { it.record }

    /** 列出记录并标注命中来源与原件存在性，供列表/详情诊断输出 */
    private suspend fun listResolved(): List<ResolvedAttachment> {
        val conv = currentTaskId()
        return AttachmentResolver(inbox()).list(conv, turnRefs.visibleTo(conv), shadowRefs(conv))
    }

    /** 取当前会话收件箱里的切片记录；查不到返回 null */
    suspend fun sliceRecord(id: String): SliceRecord? =
        SliceStore(inbox().inboxRoot(currentTaskId())).get(id)

    /**
     * 按编号取可编码记录：先查收件箱原件，再查本会话已生成的切片产物。
     * 切片记录合成为图像附件记录，供多模态编码链路按切片 id 读取派生图。
     */
    suspend fun recordFor(id: String): AttachmentRecord? {
        inbox().get(currentTaskId(), id)?.let { return it }
        val slice = sliceRecord(id) ?: return null
        return slice.asAttachmentRecord(currentTaskId())
    }

    /**
     * 把给定附件中的图像解码编码为初始上下文媒体：普通图给整图概览，长图给可读首屏预览；
     * 切片 id 读取对应派生图，非图像或损坏项跳过。
     */
    suspend fun encodeImages(records: List<AttachmentRecord>): List<EncodedMedia> {
        val conv = currentTaskId()
        val root = inbox().inboxRoot(conv)
        val store = SliceStore(root)
        return records.mapNotNull { record ->
            if (record.mainType != AttachmentType.IMAGE) return@mapNotNull null
            val slice = store.get(record.id)
            if (slice != null) {
                encodeSliceFile(slice, root, MediaTier.SLICE)
            } else {
                imageEncoder.encodeInitial(record, root)
            }
        }
    }

    /** 按切片记录读取派生图并编码，补齐源图坐标与缩放映射；文件缺失或损坏返回 null */
    private fun encodeSliceFile(slice: SliceRecord, root: File, tier: MediaTier): EncodedMedia? {
        val source = File(root, slice.relativePath)
        if (!source.isFile) return null
        val media = imageEncoder.encodeStoredFile(source, slice.id, slice.sourceOriginalName, tier) ?: return null
        return media.copy(
            width = slice.effectiveOutputWidth,
            height = slice.effectiveOutputHeight,
            tier = tier,
            mapping = slice.mapping(),
            sourceAttachmentId = slice.sourceAttachmentId,
            sliceIndex = slice.index,
            totalBlocks = slice.totalBlocks,
            planTag = slice.planTag,
        )
    }

    /**
     * 为图片附件挂 OCR 产物。
     *
     * 引擎或模型未就绪时只记录失败状态与原因，不生成占位文本；识别结果写文本副本与
     * 结构化块 JSON 两份 sidecar，留在附件缓存，不写入工作区。
     */
    private suspend fun attachOcrProduct(
        record: AttachmentRecord,
        root: File,
        products: MutableMap<String, String>,
        meta: JSONObject,
    ) {
        val adapter = OcrAdapterFactory.create(linux, linux.ocrArtifact())
        val source = File(root, record.relativePath)
        if (!adapter.ready()) {
            val reason = adapter.unavailableReason().ifBlank { "OCR 为可选组件，当前运行时与模型产物未就绪" }
            meta.put("ocr.status", OcrStatus.Failed.name)
            meta.put("ocr.failures", JSONArray(listOf(reason + "；读图不依赖 OCR，可直接查看多模态图像")))
            meta.put("ocr.note", "OCR 是可选文字通道；原图与切片已作为多模态图像直接发送，长图看不清时用 image_slice 切分或 ROI 裁剪后直接查看切片图像。可在「我的 → Linux 环境 → 可选组件」安装 OCR 模块。")
            return
        }
        if (!source.isFile) {
            meta.put("ocr.status", OcrStatus.Failed.name)
            meta.put("ocr.failures", JSONArray(listOf("图片原件不存在，无法 OCR")))
            return
        }
        val ocr = adapter.recognize(source, "")
        meta.put("ocr.status", ocr.status.name)
        meta.put("ocr.engine", ocr.engine)
        meta.put("ocr.modelVersion", ocr.modelVersion)
        meta.put("ocr.language", ocr.language)
        meta.put("ocr.blockCount", ocr.blocks.size)
        meta.put("ocr.avgConfidence", ocr.averageConfidence())
        if (ocr.failures.isNotEmpty()) meta.put("ocr.failures", JSONArray(ocr.failures))
        if (ocr.status != OcrStatus.Failed && ocr.blocks.isNotEmpty()) {
            val textSidecar = File(root, record.id + "-ocr.txt")
            textSidecar.writeText(ocr.fullText())
            products["ocr_text"] = textSidecar.relativeTo(root).path
            val blocksSidecar = File(root, record.id + "-ocr.json")
            blocksSidecar.writeText(ocr.toJson().toString())
            products["ocr_blocks"] = blocksSidecar.relativeTo(root).path
        }
    }

    private sealed class RectPlanResult {
        data class Ok(
            val output: ImageEncodingPolicy.OutputPlan,
            val warning: String?,
        ) : RectPlanResult()

        data class Failure(val message: String) : RectPlanResult()
    }

    private data class SliceBuildSpec(
        val index: Int,
        val globalIndex: Int,
        val rect: PixelRect,
        val overlapTop: Int,
        val overlapBottom: Int,
        val sliceId: String,
        val output: ImageEncodingPolicy.OutputPlan,
        val warning: String?,
    )

    /** 校验单块像素与可读性并生成输出计划；不可读或超限时返回可读失败原因 */
    private fun planForRect(
        rect: PixelRect,
        label: String,
        sourceWidth: Int,
        sourceHeight: Int,
    ): RectPlanResult {
        if (!SlicePlan.withinPixelLimit(rect)) {
            return RectPlanResult.Failure(
                "$label ${rect.width}x${rect.height} 超出单块像素上限 ${SlicePlan.MAX_SLICE_PIXELS}；" +
                    "请缩小区域，或改用 block_height 自动分块查看（当前原图 ${sourceWidth}x${sourceHeight}）。",
            )
        }
        val out = ImageEncodingPolicy.planOutput(rect.width, rect.height, ImageEncodingPolicy.MAX_LONG_EDGE)
        val check = ImageEncodingPolicy.readabilityCheck(rect.width, rect.height, out)
        if (!check.ok) {
            return RectPlanResult.Failure(
                "$label（原图坐标 (${rect.x}, ${rect.y}) ${rect.width}x${rect.height}，原图 ${sourceWidth}x${sourceHeight}）" +
                    "可读性校验未通过：${check.issue}",
            )
        }
        return RectPlanResult.Ok(out, check.warning)
    }

    /** 视频/音频元数据探测：先应用内解析 MP4/MKV，失败时用 Android 媒体探测兜底；都失败保留原因 */
    private fun probeMedia(source: File): VideoMetadata {
        val pure = VideoProbe.inspect(source)
        if (pure.parsed) return pure
        val platform = runCatching { videoSupport.probe(source) }.getOrNull()
        if (platform != null && platform.parsed) {
            val reason = pure.error.ifBlank { "应用内解析未识别该容器" }.replace("\n", " ").take(160)
            return platform.copy(
                note = "应用内解析未成功（" + reason + "），已改用 Android 媒体探测兜底。",
                errorCode = "",
                error = "",
            )
        }
        return if (pure.errorCode.isNotBlank() || pure.error.isNotBlank()) {
            pure
        } else {
            VideoMetadata(
                errorCode = "ERR_CORRUPT",
                error = "未读取到时长、分辨率或轨道信息（文件可能损坏或格式不受支持）",
            )
        }
    }

    /** 音频元数据与 ASR 状态说明；未解析时明确标注，不声称已转写 */
    private fun audioMetadataLines(meta: VideoMetadata): List<String> {
        if (!meta.parsed) {
            return listOf(
                "音频元数据：未解析（" + meta.error.ifBlank { "未读取到时长或编码信息" } + "）",
                "音频转写（ASR）：依赖未就绪，当前未提供；不会生成虚假转写。",
            )
        }
        val parser = when (meta.source) {
            "pure" -> "应用内解析"
            "android" -> "Android 媒体探测"
            else -> meta.source.ifBlank { "未知" }
        }
        val codec = meta.audioTracks.firstOrNull()?.codec?.ifBlank { null } ?: meta.videoCodec.ifBlank { "未知" }
        val lines = mutableListOf<String>()
        lines += "音频元数据：容器 " + meta.container.ifBlank { "未知" } +
            " · 时长 " + VideoView.formatDurationWithSeconds(meta.durationMs) +
            " · 编码 " + codec +
            " · 音轨 " + meta.audioTracks.size + " 条" +
            " · 解析方式 " + parser
        if (meta.note.isNotBlank()) lines += "元数据说明：" + meta.note
        lines += "音频转写（ASR）：依赖未就绪，当前未提供；不会生成虚假转写。"
        return lines
    }

    /** 字幕状态说明；只有真正提取到文本才说已提取，图形字幕/无字幕明确标注 */
    private fun subtitleStatusLine(meta: VideoMetadata, extraction: SubtitleExtraction?, persisted: Boolean): String {
        if (extraction == null) {
            return if (meta.subtitleTracks.isEmpty()) {
                "软字幕：无软字幕轨（外挂 srt 请作为文本附件发送；音频转写依赖 ASR，未就绪）"
            } else {
                "软字幕：检测到 " + meta.subtitleTracks.size + " 条字幕轨，尚未提取；可用 attachment_extract 提取文本。"
            }
        }
        if (!extraction.text.isNullOrBlank()) {
            val where = if (persisted) "已保存为 subtitle_text 产物" else "尚未保存为 subtitle_text 产物，可用 attachment_extract 生成"
            return "软字幕文本：已提取 " + extraction.lineCount + " 行（轨道 " + extraction.trackCodec +
                "，共 " + extraction.tracksFound + " 条字幕轨）；" + where + "。"
        }
        return "软字幕：" + extraction.note.ifBlank { "未提取到字幕文本" }
    }

    private fun subtitleChannelState(meta: VideoMetadata, extraction: SubtitleExtraction?): String = when {
        !extraction?.text.isNullOrBlank() -> "✔（已提取 " + extraction.lineCount + " 行文字）"
        meta.subtitleTracks.isEmpty() -> "✘（无软字幕轨）"
        extraction != null && !extraction.supported -> "✘（图形或不支持格式）"
        else -> "✘（尚未提取，用 attachment_extract）"
    }

    private fun subtitleAvailable(extraction: SubtitleExtraction?): Boolean = !extraction?.text.isNullOrBlank()

    /** 抽帧台账：单位为帧数，缺口提示按 cursor 重取；冻结不依赖固定视频时长 */
    private fun frameLedgerLines(store: VideoFrameStore, sourceId: String): List<String> {
        val frames = store.bySource(sourceId)
        if (frames.isEmpty()) {
            return listOf("抽帧台账：尚未抽帧（用 video_frames 按时间间隔抽取画面帧；此处单位为帧数）。")
        }
        return frames.groupBy { it.planTag to it.totalFrames }.map { (key, items) ->
            val (tag, total) = key
            val coverage = SliceLedger.coverage(total, items.map { it.index })
            val gap = if (!coverage.complete) "（缺口把 cursor 设为起始帧序号-1 用 video_frames 重取）" else ""
            "抽帧台账（计划 " + tag.ifBlank { "旧记录" } + "）：共 " + total + " 帧 · 已返回 " +
                coverage.deliveredRanges + "（" + coverage.delivered.size + "/" + total + " 帧）· 尚未返回 " +
                coverage.missingRanges + gap
        }
    }

    private fun deliveredFrameCount(store: VideoFrameStore, sourceId: String): Int =
        store.bySource(sourceId).map { it.id }.distinct().size

    override suspend fun imageSlice(
        id: String,
        region: PixelRect?,
        blockHeight: Int,
        overlapY: Int,
        cursor: Int,
        limit: Int,
    ): ToolOutcome {
        val conv = currentTaskId()
        val record = resolveRecord(id)
            ?: return ToolOutcome("未找到附件编号 $id；请先用 attachment_list 查看当前会话的附件。", true)
        if (record.missing) {
            return ToolOutcome("该附件是历史引用，收件箱记录缺失，无法切片：${record.missingReason}。$missingActionHint", true)
        }
        if (record.mainType != AttachmentType.IMAGE) {
            return ToolOutcome("编号 $id 不是图片附件，image_slice 仅支持图片。", true)
        }
        val root = inbox().inboxRoot(conv)
        val store = SliceStore(root)
        val info = imageEncoder.probe(record, root)
            ?: return ToolOutcome(
                "无法读取原图尺寸，原件可能损坏或格式不支持区域解码：${record.originalName}。",
                true,
            )
        val sourceWidth = info.sourceWidth
        val sourceHeight = info.sourceHeight
        val isRegion = region != null
        val planTag: String
        val totalBlocks: Int
        val blockHeightUsed: Int
        val overlapUsed: Int
        val pageSpecs = mutableListOf<SliceBuildSpec>()
        var nextCursor = 0

        if (isRegion) {
            val rect = region
            SlicePlan.validateRegion(rect, sourceWidth, sourceHeight)?.let { error ->
                return ToolOutcome("$error 当前原图尺寸：${sourceWidth}x${sourceHeight}。", true)
            }
            planTag = "roi"
            totalBlocks = 1
            blockHeightUsed = rect.height
            overlapUsed = 0
            when (val plan = planForRect(rect, "ROI", sourceWidth, sourceHeight)) {
                is RectPlanResult.Failure -> return ToolOutcome(plan.message, true)
                is RectPlanResult.Ok -> pageSpecs += SliceBuildSpec(
                    index = 1,
                    globalIndex = 0,
                    rect = rect,
                    overlapTop = 0,
                    overlapBottom = 0,
                    sliceId = "${record.id}-roi-${rect.x}-${rect.y}-${rect.width}x${rect.height}",
                    output = plan.output,
                    warning = plan.warning,
                )
            }
        } else {
            if (cursor < 0) return ToolOutcome("cursor 不能为负数：当前 cursor=$cursor。", true)
            if (limit < 0) {
                return ToolOutcome("limit 不能为负数：当前 limit=$limit；不传或传 0 表示返回全部剩余切片。", true)
            }
            val resolvedBlockHeight = if (blockHeight <= SlicePlan.AUTO_BLOCK_HEIGHT) {
                SlicePlan.recommendedBlockHeight(sourceWidth, sourceHeight, overlapY)
            } else {
                blockHeight
            }
            SlicePlan.validateTileParams(resolvedBlockHeight, overlapY)?.let { error ->
                return ToolOutcome("切分参数非法：$error；当前块高 $resolvedBlockHeight，重叠 $overlapY。", true)
            }
            val rects = SlicePlan.tileRects(sourceWidth, sourceHeight, resolvedBlockHeight, overlapY)
            if (rects.isEmpty()) return ToolOutcome("图片尺寸为 0，无法切片。", true)
            if (rects.size > SlicePlan.MAX_SLICES) {
                return ToolOutcome(
                    "按当前参数会生成 ${rects.size} 块，超过单图上限 ${SlicePlan.MAX_SLICES}；请增大 block_height 或缩小切分范围。",
                    true,
                )
            }
            totalBlocks = rects.size
            blockHeightUsed = resolvedBlockHeight
            overlapUsed = overlapY
            planTag = SlicePlan.planTag(resolvedBlockHeight, overlapY)
            if (cursor >= totalBlocks) {
                val delivered = store.bySource(record.id)
                    .filter { it.planTag == planTag }
                    .map { it.index }
                val coverage = SliceLedger.coverage(totalBlocks, delivered)
                val ledger = "切片台账（计划 $planTag，共 $totalBlocks 块）：累计已返回 ${coverage.deliveredRanges}" +
                    "（${coverage.delivered.size}/$totalBlocks 块）；尚未返回 ${coverage.missingRanges}。"
                val tail = if (coverage.complete) {
                    ""
                } else {
                    "\n尚有 ${coverage.missing.size} 块未返回：第 ${coverage.missingRanges} 块；" +
                        "请把 cursor 设为起始块序号-1 继续取回。"
                }
                return ToolOutcome(
                    "切片已到末尾：原图 ${sourceWidth}x${sourceHeight}，块高 $resolvedBlockHeight，重叠 $overlapY，" +
                        "共 $totalBlocks 块；cursor=$cursor 已到达或越过末尾。\n" + ledger + tail +
                        "\n注意：已返回记录不等于这些块的图像仍在当前上下文（上下文压缩或截断后旧轮次图像可能滑出）；如需复核已读内容，" +
                        "请按 cursor 重新取回对应块后再核对。",
                    false,
                )
            }
            val remainingForPage = totalBlocks - cursor
            val pageSize = if (limit <= 0) remainingForPage else limit
            val end = if (pageSize >= remainingForPage) totalBlocks else cursor + pageSize
            nextCursor = end
            for (globalIndex in cursor until end) {
                val rect = rects[globalIndex]
                when (val plan = planForRect(rect, "第 ${globalIndex + 1} 块", sourceWidth, sourceHeight)) {
                    is RectPlanResult.Failure -> return ToolOutcome(plan.message, true)
                    is RectPlanResult.Ok -> {
                        val (overlapTop, overlapBottom) = SlicePlan.overlapInfo(globalIndex, totalBlocks, overlapY)
                        pageSpecs += SliceBuildSpec(
                            index = globalIndex + 1,
                            globalIndex = globalIndex,
                            rect = rect,
                            overlapTop = overlapTop,
                            overlapBottom = overlapBottom,
                            sliceId = "${record.id}-$planTag-b${globalIndex + 1}",
                            output = plan.output,
                            warning = plan.warning,
                        )
                    }
                }
            }
        }

        val sliceDir = File(root, "slices/${record.id}")
        val mediaForTurn = mutableListOf<EncodedMedia>()
        val recordsToStore = mutableListOf<SliceRecord>()
        val pendingFiles = mutableListOf<Pair<File, ByteArray>>()
        val lines = mutableListOf<String>()
        var totalBytes = 0L

        for (spec in pageSpecs) {
            val file = File(sliceDir, "${spec.sliceId}.jpg")
            val existing = store.get(spec.sliceId)
            val cached = existing != null && file.isFile &&
                existing.x == spec.rect.x && existing.y == spec.rect.y &&
                existing.width == spec.rect.width && existing.height == spec.rect.height &&
                existing.sourceWidth == sourceWidth && existing.sourceHeight == sourceHeight &&
                existing.effectiveOutputWidth == spec.output.width &&
                existing.effectiveOutputHeight == spec.output.height

            val media: EncodedMedia
            val bytes: ByteArray
            if (cached) {
                bytes = file.readBytes()
                media = EncodedMedia(
                    id = spec.sliceId,
                    originalName = record.originalName,
                    mimeType = existing.mime.ifBlank { ImageEncodingPolicy.OUTPUT_MIME },
                    base64 = Base64.getEncoder().encodeToString(bytes),
                    kind = MediaKind.IMAGE,
                    width = existing.effectiveOutputWidth,
                    height = existing.effectiveOutputHeight,
                    tier = MediaTier.SLICE,
                    mapping = existing.mapping(),
                    sourceAttachmentId = record.id,
                    sliceIndex = spec.index,
                    totalBlocks = totalBlocks,
                    planTag = planTag,
                )
                recordsToStore += existing.copy(
                    overlapTop = spec.overlapTop,
                    overlapBottom = spec.overlapBottom,
                    totalBlocks = totalBlocks,
                    planTag = planTag,
                )
            } else {
                when (val result = imageEncoder.encodeRegion(
                    record = record,
                    inboxRoot = root,
                    rect = spec.rect,
                    tier = MediaTier.SLICE,
                    mediaId = spec.sliceId,
                    sourceName = record.originalName,
                    expectedOutput = spec.output,
                    info = info,
                )) {
                    is RegionEncodeResult.Failure -> {
                        return ToolOutcome(
                            "${if (isRegion) "ROI" else "第 ${spec.index} 块"}编码失败：${result.reason}",
                            true,
                        )
                    }
                    is RegionEncodeResult.Success -> {
                        media = result.media.copy(
                            sourceAttachmentId = record.id,
                            sliceIndex = spec.index,
                            totalBlocks = totalBlocks,
                            planTag = planTag,
                        )
                        bytes = result.bytes
                        pendingFiles += file to bytes
                        recordsToStore += SliceRecord(
                            id = media.id,
                            sourceAttachmentId = record.id,
                            sourceMessageId = record.messageId,
                            sourceOriginalName = record.originalName,
                            index = spec.index,
                            x = spec.rect.x,
                            y = spec.rect.y,
                            width = spec.rect.width,
                            height = spec.rect.height,
                            overlapTop = spec.overlapTop,
                            overlapBottom = spec.overlapBottom,
                            sourceWidth = sourceWidth,
                            sourceHeight = sourceHeight,
                            mime = media.mimeType,
                            size = bytes.size.toLong(),
                            relativePath = file.relativeTo(root).path,
                            createdAt = System.currentTimeMillis(),
                            outputWidth = media.width,
                            outputHeight = media.height,
                            scale = spec.output.scale,
                            planTag = planTag,
                            totalBlocks = totalBlocks,
                        )
                    }
                }
            }
            totalBytes += bytes.size
            if (totalBytes > SlicePlan.MAX_TOTAL_BYTES) {
                return ToolOutcome(
                    "本页切片总字节超出上限 ${SlicePlan.MAX_TOTAL_BYTES}，请缩小区域或减少 limit 分批读取。",
                    true,
                )
            }
            mediaForTurn += media
            val warningNote = spec.warning?.let { " · 注意：$it" } ?: ""
            lines += "- [${spec.sliceId}] 第 ${spec.index} 块 · 原图坐标 (${spec.rect.x}, ${spec.rect.y}) " +
                "${spec.rect.width}x${spec.rect.height} → 输出 ${media.width}x${media.height} · " +
                "scale ${ImageEncodingPolicy.formatScale(spec.output.scale)} · " +
                "上重叠 ${spec.overlapTop}px / 下重叠 ${spec.overlapBottom}px · " +
                "${formatBytes(bytes.size.toLong())} · ${media.mimeType}$warningNote"
        }

        if (pendingFiles.isNotEmpty()) sliceDir.mkdirs()
        pendingFiles.forEach { (file, bytes) -> file.writeBytes(bytes) }
        store.upsertAll(recordsToStore)

        val header = if (isRegion) {
            val rect = region
            "ROI 裁剪完成：原图 ${sourceWidth}x${sourceHeight}，请求区域 (${rect.x}, ${rect.y}) ${rect.width}x${rect.height}；" +
                "输出 ${mediaForTurn.firstOrNull()?.width ?: 0}x${mediaForTurn.firstOrNull()?.height ?: 0}，scale " +
                ImageEncodingPolicy.formatScale(pageSpecs.first().output.scale) + "。"
        } else {
            val firstIndex = pageSpecs.first().index
            val lastIndex = pageSpecs.last().index
            val remaining = totalBlocks - nextCursor
            "长图切片完成：原图 ${sourceWidth}x${sourceHeight}，块高 $blockHeightUsed，重叠 $overlapUsed，总 $totalBlocks 块；" +
                "本次取回第 $firstIndex-$lastIndex 块（cursor=$cursor，next_cursor=$nextCursor，剩余 $remaining 块），" +
                "随本次请求附带 ${mediaForTurn.size} 张图像。"
        }
        val notes = mutableListOf<String>()
        notes += "坐标均为原图像素；输出坐标换算回原图：source_x = x / scale + 原图区域 x，source_y = y / scale + 原图区域 y（scale 见各块）。"
        if (isRegion) {
            pageSpecs.firstOrNull()?.warning?.let { notes += "可读性提示：$it" }
        } else {
            val deliveredIndices = store.bySource(record.id)
                .filter { it.planTag == planTag }
                .map { it.index }
            val coverage = SliceLedger.coverage(totalBlocks, deliveredIndices)
            val firstIndex = pageSpecs.first().index
            val lastIndex = pageSpecs.last().index
            notes += "切片台账（计划 $planTag，共 $totalBlocks 块）：累计已返回 ${coverage.deliveredRanges}" +
                "（${coverage.delivered.size}/$totalBlocks 块）；尚未返回 ${coverage.missingRanges}。"
            notes += "本次请求实际附带的切片图像：第 $firstIndex-$lastIndex 块（${mediaForTurn.size} 张）；已取消单轮图片张数限制，" +
                "上下文压缩或截断前这些图像都会随请求发送。台账记录的是“工具" +
                "已返回过哪些块”，不等于“你当前可见或已读”；请以实际附带的图像为准，有缺口的块按 cursor=起始块序号-1 " +
                "重新取回后再阅读，回答前可用 attachment_inspect 核对缺口。"
            if (coverage.complete) {
                notes += "工具已返回全部 $totalBlocks 块；若无法确认早期块已读或已不在当前上下文，请按 cursor=0 等重新取回对应块复核后再作答。"
            }
            notes += "当前未接入文字行边界检测，切片边界可能落在行附近；重叠区用于避免跨片漏字。"
            if (nextCursor < totalBlocks) {
                notes += "还有 ${totalBlocks - nextCursor} 块未返回；继续读取请再次调用 image_slice：id=\"$id\"，" +
                    "block_height=$blockHeightUsed，overlap=$overlapUsed，cursor=$nextCursor。"
            }
        }
        notes += "以上 ${mediaForTurn.size} 张切片图像已直接随本次工具结果发送给你，请直接查看图像内容；读图不需要 OCR，也不要到容器里寻找 OCR 或重复切图。"

        RioluLogger.d(
            "ImageSlice",
            "会话 …${sessionTag(conv)} 附件 ${record.id} 原图 ${sourceWidth}x${sourceHeight} " +
                (if (region != null) "ROI (${region.x},${region.y}) ${region.width}x${region.height}"
                else "tile block=$blockHeightUsed overlap=$overlapUsed cursor=$cursor limit=$limit total=$totalBlocks") +
                " 返回 ${mediaForTurn.size} 张：${mediaForTurn.joinToString(";") { "${it.id}/${it.width}x${it.height}/${it.base64.length}b" }} " +
                (if (region != null) "" else "累计已返回 ${store.bySource(record.id).filter { it.planTag == planTag }.map { it.index }.distinct().sorted()}"),
        )
        return ToolOutcome(
            header + "\n" + lines.joinToString("\n") + "\n" + notes.joinToString("\n"),
            false,
            mediaForTurn,
        )
    }

    override suspend fun videoFrames(
        id: String,
        intervalSeconds: Int,
        startSeconds: Int,
        endSeconds: Int,
        cursor: Int,
        limit: Int,
    ): ToolOutcome {
        val conv = currentTaskId()
        val record = resolveRecord(id)
            ?: return ToolOutcome("未找到附件编号 $id；请先用 attachment_list 查看当前会话的附件。", true)
        if (record.missing) {
            return ToolOutcome("该附件是历史引用，收件箱记录缺失，无法抽帧：${record.missingReason}。$missingActionHint", true)
        }
        if (record.mainType != AttachmentType.VIDEO) {
            return ToolOutcome("编号 $id 不是视频附件，video_frames 仅支持视频；图片请用 image_slice。", true)
        }
        val root = inbox().inboxRoot(conv)
        val source = File(root, record.relativePath)
        if (!source.isFile) return ToolOutcome("视频原件不存在，无法抽帧：${record.originalName}。", true)
        val mediaMeta = probeMedia(source)
        if (!mediaMeta.parsed) {
            return ToolOutcome(
                "视频元数据未解析成功（" + mediaMeta.errorCode.ifBlank { "ERR_CORRUPT" } + "）：" +
                    mediaMeta.error.ifBlank { "未读取到时长或分辨率" } + "\n" +
                    "建议：先用 attachment_inspect 查看元数据与失败原因；若为应用内不支持的容器，确认 Android 媒体探测是否可用；仍失败请转为 MP4 后重试。",
                true,
            )
        }
        if (cursor < 0) return ToolOutcome("cursor 不能为负数：当前 cursor=$cursor。", true)
        if (limit < 0) {
            return ToolOutcome("limit 不能为负数：当前 limit=$limit；不传或传 0 表示返回全部剩余帧。", true)
        }
        val planned = when (val result = VideoFramePlan.plan(mediaMeta.durationMs, intervalSeconds, startSeconds, endSeconds)) {
            is FramePlanResult.Error -> return ToolOutcome(result.message, true)
            is FramePlanResult.Ok -> result.plan
        }
        val totalFrames = planned.totalFrames
        val store = VideoFrameStore(root)
        if (cursor >= totalFrames) {
            val delivered = store.bySource(record.id).filter { it.planTag == planned.planTag }.map { it.index }
            val coverage = SliceLedger.coverage(totalFrames, delivered)
            val tail = if (coverage.complete) {
                ""
            } else {
                "\n尚有 ${coverage.missing.size} 帧未返回：第 ${coverage.missingRanges} 帧；请把 cursor 设为起始帧序号-1 继续取回。"
            }
            return ToolOutcome(
                "抽帧已到末尾：视频时长 " + VideoView.formatDuration(mediaMeta.durationMs) + "，计划 " + planned.label() +
                    "（" + planned.planTag + "），共 $totalFrames 帧；cursor=$cursor 已到达或越过末尾。\n" +
                    "帧台账（计划 " + planned.planTag + "，共 $totalFrames 帧）：累计已返回 " + coverage.deliveredRanges +
                    "（" + coverage.delivered.size + "/$totalFrames 帧）；尚未返回 " + coverage.missingRanges + "。" + tail +
                    "\n注意：已返回记录不等于这些帧仍在当前上下文；需要复核时按 cursor 重新取回。",
                false,
            )
        }
        val remainingForPage = totalFrames - cursor
        val pageSize = if (limit <= 0) remainingForPage else limit
        val requestedEnd = if (pageSize >= remainingForPage) totalFrames else cursor + pageSize
        val frameDir = File(root, "frames/${record.id}")
        val mediaForTurn = mutableListOf<EncodedMedia>()
        val recordsToStore = mutableListOf<VideoFrameRecord>()
        val pendingFiles = mutableListOf<Pair<File, ByteArray>>()
        val lines = mutableListOf<String>()
        var totalBytes = 0L
        var nextCursor = cursor
        for (slot in planned.slots) {
            if (slot.index <= cursor || slot.index > requestedEnd) continue
            val frameId = record.id + "-vf-" + planned.planTag + "-f" + slot.index
            val frameFile = File(frameDir, frameId + ".jpg")
            val existing = store.get(frameId)
            val cached = existing != null && frameFile.isFile &&
                existing.timestampMs == slot.timestampMs &&
                existing.totalFrames == totalFrames &&
                existing.planTag == planned.planTag
            val bytes: ByteArray
            val width: Int
            val height: Int
            val media: EncodedMedia
            if (cached && existing != null) {
                bytes = frameFile.readBytes()
                if (totalBytes + bytes.size > SlicePlan.MAX_TOTAL_BYTES && mediaForTurn.isNotEmpty()) break
                width = existing.width
                height = existing.height
                media = EncodedMedia(
                    id = frameId,
                    originalName = record.originalName,
                    mimeType = existing.mime.ifBlank { "image/jpeg" },
                    base64 = Base64.getEncoder().encodeToString(bytes),
                    kind = MediaKind.IMAGE,
                    width = width,
                    height = height,
                    tier = MediaTier.SLICE,
                    sourceAttachmentId = record.id,
                    planTag = planned.planTag,
                    frameIndex = slot.index,
                    totalFrames = totalFrames,
                    videoTimestampMs = slot.timestampMs,
                )
                recordsToStore += existing.copy(width = width, height = height)
            } else {
                when (val result = videoSupport.extractFrame(source, slot.timestampMs, ImageEncodingPolicy.MAX_LONG_EDGE)) {
                    is AndroidFrameResult.Failure -> {
                        val done = mediaForTurn.size
                        return ToolOutcome(
                            "第 " + slot.index + "/$totalFrames 帧（时间戳 " + VideoView.formatTimestamp(slot.timestampMs) +
                                "）抽帧失败：" + result.reason + "。" +
                                (if (done > 0) {
                                    "本页已成功抽取的 " + done + " 帧不会落盘，请调整范围或转换编码后重试。"
                                } else {
                                    "请确认视频编码受 Android 平台支持，或转为 H.264 MP4 后重试。"
                                }),
                            true,
                        )
                    }
                    is AndroidFrameResult.Success -> {
                        bytes = result.bytes
                        if (totalBytes + bytes.size > SlicePlan.MAX_TOTAL_BYTES && mediaForTurn.isNotEmpty()) break
                        width = result.width
                        height = result.height
                        media = EncodedMedia(
                            id = frameId,
                            originalName = record.originalName,
                            mimeType = "image/jpeg",
                            base64 = Base64.getEncoder().encodeToString(bytes),
                            kind = MediaKind.IMAGE,
                            width = width,
                            height = height,
                            tier = MediaTier.SLICE,
                            sourceAttachmentId = record.id,
                            planTag = planned.planTag,
                            frameIndex = slot.index,
                            totalFrames = totalFrames,
                            videoTimestampMs = slot.timestampMs,
                        )
                        pendingFiles += frameFile to bytes
                        recordsToStore += VideoFrameRecord(
                            id = frameId,
                            sourceAttachmentId = record.id,
                            sourceMessageId = record.messageId,
                            sourceOriginalName = record.originalName,
                            index = slot.index,
                            timestampMs = slot.timestampMs,
                            totalFrames = totalFrames,
                            intervalMs = planned.intervalMs,
                            planTag = planned.planTag,
                            width = width,
                            height = height,
                            mime = "image/jpeg",
                            size = bytes.size.toLong(),
                            relativePath = frameFile.relativeTo(root).path,
                            createdAt = System.currentTimeMillis(),
                        )
                    }
                }
            }
            totalBytes += bytes.size
            mediaForTurn += media
            nextCursor = slot.index
            lines += "- [" + frameId + "] 第 " + slot.index + "/$totalFrames 帧 · 时间戳 " +
                VideoView.formatTimestamp(slot.timestampMs) + "（第 " + String.format(Locale.ROOT, "%.1f", slot.timestampMs / 1000.0) +
                " 秒） · 输出 " + width + "x" + height + " · " + formatBytes(bytes.size.toLong()) + " · image/jpeg"
        }
        if (mediaForTurn.isEmpty()) {
            return ToolOutcome("计划范围内没有可抽取的帧（cursor=$cursor，计划总帧数 $totalFrames）。", true)
        }
        if (pendingFiles.isNotEmpty()) frameDir.mkdirs()
        pendingFiles.forEach { (file, bytes) -> file.writeBytes(bytes) }
        store.upsertAll(recordsToStore)
        val firstIndex = mediaForTurn.first().frameIndex
        val lastIndex = mediaForTurn.last().frameIndex
        val remaining = totalFrames - nextCursor
        val header = "视频抽帧完成：视频「" + record.originalName + "」，容器 " + mediaMeta.container.ifBlank { "未知" } +
            "，时长 " + VideoView.formatDuration(mediaMeta.durationMs) + "；计划 " + planned.label() +
            "（" + planned.planTag + "），共 $totalFrames 帧；本次取回第 $firstIndex-$lastIndex 帧" +
            "（cursor=$cursor，next_cursor=$nextCursor，剩余 $remaining 帧），随本次请求附带 " + mediaForTurn.size + " 张图像。"
        val deliveredIndices = store.bySource(record.id).filter { it.planTag == planned.planTag }.map { it.index }
        val coverage = SliceLedger.coverage(totalFrames, deliveredIndices)
        val notes = mutableListOf<String>()
        notes += "帧时间戳均为源视频时间轴（毫秒精度）；抽帧图像已按长边上限缩放编码为 JPEG，不包含字幕烧录。"
        notes += "帧台账（计划 " + planned.planTag + "，共 $totalFrames 帧）：累计已返回 " + coverage.deliveredRanges +
            "（" + coverage.delivered.size + "/$totalFrames 帧）；尚未返回 " + coverage.missingRanges + "。" +
            "此处的“帧”是时间采样帧数，不是图片张数或文本行数。"
        notes += "本次请求实际附带的抽帧图像：第 $firstIndex-$lastIndex 帧（" + mediaForTurn.size + " 张）；已取消单轮图片张数限制，" +
            "上下文压缩或截断前这些图像都会随请求发送。台账只表示“工具已返回过哪些帧”，不等于“当前可见或已读”；" +
            "若旧帧滑出或存在缺口，按 cursor=起始帧序号-1 重新取回后再阅读。"
        if (nextCursor < totalFrames) {
            notes += "还有 " + (totalFrames - nextCursor) + " 帧未返回；继续读取请再次调用 video_frames：id=\"" + id + "\"，" +
                "interval_seconds=" + intervalSeconds + "，start_seconds=" + startSeconds +
                "，end_seconds=" + endSeconds + "，cursor=$nextCursor。"
        }
        val subtitleState = if (mediaMeta.subtitleTracks.isEmpty()) {
            "✘（无软字幕轨）"
        } else if (mediaMeta.subtitleTracks.any { VideoProbe.isSubtitleTrackSupported(mediaMeta.container, it.codec) }) {
            "✘（尚未提取，用 attachment_extract 提取软字幕）"
        } else {
            "✘（图形或不支持格式，需 OCR/ASR 未就绪）"
        }
        notes += VideoView.contentChannels(mediaMeta, deliveredIndices.distinct().size, subtitleState, subtitleAvailable = false)
        notes += "音频转写（ASR）：依赖未就绪，当前未提供；本工具只抽取画面帧，不声称已理解音频内容。"
        notes += "以上 " + mediaForTurn.size + " 张视频帧图像已直接随本次工具结果发送给你，请结合时间戳查看画面内容。"
        RioluLogger.d(
            "VideoFrames",
            "会话 …" + sessionTag(conv) + " 附件 " + record.id + " 计划 " + planned.planTag +
                " cursor=$cursor limit=$limit 返回 " + mediaForTurn.size + " 帧，累计已返回 " + deliveredIndices.distinct().sorted(),
        )
        return ToolOutcome(
            header + "\n" + lines.joinToString("\n") + "\n" + notes.joinToString("\n"),
            false,
            mediaForTurn,
        )
    }

    private fun statusLabel(status: String): String = when (status) {
        AttachmentStatus.RECEIVING -> "接收中"
        AttachmentStatus.SAVED -> "已落盘"
        AttachmentStatus.IDENTIFIED -> "识别完成"
        AttachmentStatus.PREPROCESSING -> "预处理中"
        AttachmentStatus.UNDERSTANDABLE -> "可理解"
        AttachmentStatus.PARTIAL -> "部分可理解"
        AttachmentStatus.FAILED -> "失败"
        AttachmentStatus.CANCELLED -> "已取消"
        else -> status
    }

    /** 影子项被拒绝操作时给出的可行动指引；模型不应停留在“找不到编号” */
    private val missingActionHint =
        "可操作步骤：①回到输入栏重新选择该文件发送；②若附件卡片仍提供重试入口，先点重试；" +
            "③用 attachment_list 查看本会话已落盘附件及已生成的切片/OCR 产物。"

    override suspend fun attachmentList(): ToolOutcome {
        val records = listResolved()
        val conv = currentTaskId()
        if (records.isEmpty()) return ToolOutcome("当前会话（…${sessionTag(conv)}）收件箱还没有附件。")
        val lines = records.map { item ->
            val record = item.record
            val tags = if (record.tags.isEmpty()) "" else "（标签：${record.tags.joinToString("/")}）"
            val product = if (record.products.isEmpty()) "" else "；产物：${record.products.keys.joinToString(", ")}"
            val missing = if (record.missing) "；历史引用·记录缺失，无法提取/读取/导入/切片" else ""
            val fileState = if (item.fileExists) "原件：存在" else "原件：缺失"
            "- [${record.id}] ${record.originalName} · ${record.mainType}${tags} · ${formatBytes(record.size)} · ${statusLabel(record.status)}${product}${missing} · 来源：${item.source} · $fileState"
        }
        val hint = if (records.any { it.record.missing }) {
            "\n影子项提示：存在记录缺失的历史引用。$missingActionHint"
        } else {
            ""
        }
        return ToolOutcome("当前会话（…${sessionTag(conv)}）附件共 ${records.size} 个：\n" + lines.joinToString("\n") + hint)
    }

    override suspend fun attachmentInspect(id: String): ToolOutcome {
        val item = resolveResolved(id)
            ?: return ToolOutcome("未找到附件编号 $id；请先用 attachment_list 查看当前会话的附件。", true)
        val record = item.record
        val conv = currentTaskId()
        val root = inbox().inboxRoot(conv)
        val slice = sliceRecord(id)
        val metaLines = record.meta.keys().asSequence().mapNotNull { key ->
            val value = record.meta.optString(key)
            if (value.isBlank()) null else "- $key: $value"
        }.toList()
        val productLines = record.products.map { (kind, path) -> "- $kind: $path" }
        val fileState = if (item.fileExists) "存在" else "缺失"

        val imageLines = mutableListOf<String>()
        if (slice != null) {
            imageLines += "切片信息：源附件 ${slice.sourceAttachmentId} · 原图 ${slice.sourceWidth}x${slice.sourceHeight} · " +
                "本块第 ${slice.index} 块" + (if (slice.totalBlocks > 0) " / 共 ${slice.totalBlocks} 块" else "") +
                (if (slice.planTag.isNotBlank()) " · 计划 ${slice.planTag}" else "")
            imageLines += "切片坐标：原图 (${slice.x}, ${slice.y}) ${slice.width}x${slice.height} → 输出 " +
                "${slice.effectiveOutputWidth}x${slice.effectiveOutputHeight} · scale " +
                ImageEncodingPolicy.formatScale(if (slice.scale > 0f) slice.scale else 1f) +
                " · 上重叠 ${slice.overlapTop}px / 下重叠 ${slice.overlapBottom}px"
            imageLines += "坐标映射：${slice.mapping().formula()}（坐标为原图像素）"
        } else if (record.mainType == AttachmentType.IMAGE && !record.missing) {
            val info = if (item.fileExists) imageEncoder.probe(record, root) else null
            val sourceWidth = info?.sourceWidth ?: record.meta.optInt("width", 0)
            val sourceHeight = info?.sourceHeight ?: record.meta.optInt("height", 0)
            if (sourceWidth > 0 && sourceHeight > 0) {
                val aspect = maxOf(sourceWidth, sourceHeight).toDouble() /
                    minOf(sourceWidth, sourceHeight).coerceAtLeast(1)
                imageLines += "图像尺寸：${sourceWidth}x${sourceHeight}（长宽比 " +
                    String.format(Locale.US, "%.1f", aspect) + ":1）"
                val preview = ImageEncodingPolicy.initialPreviewPlan(sourceWidth, sourceHeight)
                if (preview != null) {
                    if (preview.partial) {
                        imageLines += "初始预览：长图首屏 ${preview.output.width}x${preview.output.height}，覆盖原图 " +
                            "(${preview.sourceRect.x}, ${preview.sourceRect.y}) ${preview.sourceRect.width}x${preview.sourceRect.height}；" +
                            "这是部分预览而不是完整原图，其余部分用 image_slice 分页续取。"
                    } else {
                        imageLines += "初始预览：整图概览 ${preview.output.width}x${preview.output.height}（完整原图，长边 " +
                            "${ImageEncodingPolicy.OVERVIEW_LONG_EDGE}）。"
                    }
                }
                val needsSlice = preview?.partial == true ||
                    sourceWidth > ImageEncodingPolicy.MAX_LONG_EDGE ||
                    sourceHeight > ImageEncodingPolicy.MAX_LONG_EDGE
                if (needsSlice) {
                    val overlap = SlicePlan.DEFAULT_OVERLAP
                    val blockHeight = SlicePlan.recommendedBlockHeight(sourceWidth, sourceHeight, overlap)
                    val blocks = SlicePlan.tileRects(sourceWidth, sourceHeight, blockHeight, overlap).size
                    imageLines += "推荐切片：block_height=$blockHeight，overlap=$overlap，总块数=$blocks；" +
                        "首轮 cursor=0（默认返回全部剩余块，不设张数上限；也可用 limit 分段），后续把返回的 next_cursor 原样传入。" +
                        "每次返回会附切片台账（累计已返回/尚未返回区间）；若上下文压缩或截断导致图像滑出，按台账缺口重取。"
                } else {
                    imageLines += "读图建议：图片较短，初始概览可直接阅读；需要局部细节时用 image_slice 的 region 按原图像素坐标裁剪。"
                }
                if (sourceWidth < ImageEncodingPolicy.MIN_READABLE_WIDTH) {
                    imageLines += "可读性提示：源图宽仅 ${sourceWidth}px，低于可读宽度阈值 ${ImageEncodingPolicy.MIN_READABLE_WIDTH}px，文字可能不可读。"
                }
            } else {
                imageLines += "图像尺寸：无法读取原图边界（原件缺失或解码失败）。"
            }
            val ocrAdapter = runCatching { OcrAdapterFactory.create(linux, linux.ocrArtifact()) }.getOrNull()
            val ocrReady = ocrAdapter?.ready() == true
            if (ocrReady) {
                imageLines += "OCR 文字兜底：已就绪；可用 attachment_extract 生成文字产物。"
            } else {
                val reason = ocrAdapter?.unavailableReason().orEmpty().ifBlank { "运行时与模型产物未就绪" }
                imageLines += "OCR 文字兜底：未就绪（" + reason + "）；当前图片通道是唯一读图路径，不要到容器里寻找或安装 OCR。"
            }
        }

        val mediaLines = mutableListOf<String>()
        if ((record.mainType == AttachmentType.VIDEO || record.mainType == AttachmentType.AUDIO) &&
            !record.missing && item.fileExists
        ) {
            val mediaSource = File(root, record.relativePath)
            val mediaMeta = probeMedia(mediaSource)
            if (record.mainType == AttachmentType.VIDEO) {
                mediaLines += VideoView.metadataLines(mediaMeta, "视频元数据")
                if (mediaMeta.parsed) {
                    val extraction = if (mediaMeta.subtitleTracks.isNotEmpty()) {
                        runCatching { VideoProbe.extractSubtitles(mediaSource, mediaMeta) }.getOrNull()
                    } else {
                        null
                    }
                    val persisted = File(root, record.id + "-subtitle.txt").isFile
                    mediaLines += subtitleStatusLine(mediaMeta, extraction, persisted)
                    val frameStore = VideoFrameStore(root)
                    mediaLines += frameLedgerLines(frameStore, record.id)
                    mediaLines += VideoView.contentChannels(
                        meta = mediaMeta,
                        framesDelivered = deliveredFrameCount(frameStore, record.id),
                        subtitleState = subtitleChannelState(mediaMeta, extraction),
                        subtitleAvailable = subtitleAvailable(extraction),
                    )
                    mediaLines += "抽帧提示：用 video_frames(id=\"" + record.id + "\") 按默认 30 秒间隔均匀抽帧" +
                        "（可用 interval_seconds/start_seconds/end_seconds/cursor/limit 调整）；帧图像直接随请求发送（不限制张数）；" +
                        "音频转写（ASR）依赖未就绪，不会生成转写文本。"
                } else {
                    mediaLines += "视频元数据未解析成功（" + mediaMeta.errorCode.ifBlank { "ERR_CORRUPT" } + "）：" +
                        mediaMeta.error.ifBlank { "未读取到时长或分辨率" }
                    mediaLines += VideoView.contentChannels(mediaMeta, 0, "✘（元数据未解析，无法定位字幕轨）", false)
                }
            } else {
                mediaLines += audioMetadataLines(mediaMeta)
            }
        } else if ((record.mainType == AttachmentType.VIDEO || record.mainType == AttachmentType.AUDIO) &&
            (record.missing || !item.fileExists)
        ) {
            mediaLines += if (record.mainType == AttachmentType.VIDEO) {
                "视频元数据：原件缺失，未解析；内容可读性：0%（未提供画面帧、音频转写或字幕文本）。"
            } else {
                "音频元数据：原件缺失，未解析；音频转写（ASR）：依赖未就绪，当前未提供。"
            }
        }

        if (record.mainType == AttachmentType.IMAGE || slice != null) {
            val ledgerSourceId = slice?.sourceAttachmentId ?: record.id
            val planSlices = SliceStore(root).bySource(ledgerSourceId)
            val plans = planSlices
                .filter { it.totalBlocks > 0 && it.planTag != "roi" }
                .groupBy { it.planTag to it.totalBlocks }
            plans.forEach { (key, items) ->
                val (tag, total) = key
                val coverage = SliceLedger.coverage(total, items.map { it.index })
                imageLines += "切片台账（计划 ${tag.ifBlank { "旧记录" }}）：共 $total 块 · 已返回 ${coverage.deliveredRanges}" +
                    "（${coverage.delivered.size}/$total）· 尚未返回 ${coverage.missingRanges}" +
                    (if (!coverage.complete) "（缺口把 cursor 设为起始块序号-1 重取）" else "")
            }
            if (planSlices.isNotEmpty()) {
                imageLines += "上下文说明：已取消单轮图片张数限制，所有已返回切片都会随请求发送；若上下文压缩或截断导致图像滑出，" +
                    "台账只表示工具返回过哪些块，不代表当前可见或已读。请以本次请求实际附带的切片图像清单为准，" +
                    "缺口或已滑出的块按 cursor 重新取回后再阅读。"
            }
        }

        val completenessLines = mutableListOf<String>()
        if (record.mainType == AttachmentType.TEXT && record.meta.has("lineCount")) {
            val lineCount = record.meta.optInt("lineCount", 0)
            val totalLines = record.meta.optInt("totalLines", 0)
            val truncated = record.meta.optBoolean("truncated", false)
            completenessLines += "文本完整性：" + AttachmentCompleteness.text(lineCount, totalLines, truncated)
        }
        val docFormatName = DocumentBodyExtractor.documentFormat(record.originalName)
        val supportedDoc = docFormatName in setOf("docx", "xlsx", "pptx", "odt", "ods", "odp", "pdf")
        if (record.mainType == AttachmentType.DOCUMENT || record.products.containsKey("doc_copy") ||
            (record.mainType == AttachmentType.ARCHIVE && DocumentBodyExtractor.isKnownDocument(record.originalName))
        ) {
            val copyRel = record.products["doc_copy"]
            val copyLines = record.meta.optInt("docLines", 0).takeIf { it > 0 } ?: copyRel?.let { rel ->
                val copyFile = File(root, rel)
                if (copyFile.isFile) runCatching { copyFile.readText().lineSequence().toList().size }.getOrDefault(0) else 0
            } ?: 0
            if (copyRel != null && copyLines > 0) {
                completenessLines += "文档正文完整性：" +
                    AttachmentCompleteness.document(
                        copyLines,
                        record.meta.optInt("docTotalLines", 0),
                        record.meta.optBoolean("truncated", false),
                    )
            }
        }
        if (supportedDoc) {
            completenessLines += "文档类型：office." + docFormatName +
                "（正文用 document_extract(id=" + record.id + ") 直接读取，支持 offset/limit 分页；也可用 attachment_extract 生成正文副本）"
        }
        if (record.meta.has("structureNote")) {
            completenessLines += "文档结构：" + record.meta.optString("structureNote")
        }

        val archiveLines = mutableListOf<String>()
        if (record.mainType == AttachmentType.ARCHIVE && !supportedDoc && item.fileExists) {
            val manifest = AttachmentExtractor.archiveManifest(record, root)
            if (manifest != null) {
                if (manifest.errorCode.isNotBlank()) {
                    archiveLines += "压缩包清单：" + manifest.error.replace("\n", " ")
                } else {
                    val textLines = manifest.entries.filter { it.kind == "text" }.sumOf { it.lines }
                    archiveLines += "压缩包清单：共 " + manifest.totalCount + " 个条目（文本 " + manifest.textCount +
                        "（合计 " + textLines + " 行）· 二进制 " + manifest.binaryCount + " · 目录 " + manifest.dirCount +
                        (if (manifest.otherCount > 0) " · 未判定 " + manifest.otherCount else "") +
                        "）；解压总大小约 " + formatBytes(manifest.totalUncompressed)
                    archiveLines += "压缩包完整性：" + AttachmentCompleteness.archive(
                        manifest.entries.size, manifest.totalCount, manifest.textCount, manifest.binaryCount,
                        manifest.dirCount, manifest.otherCount,
                    )
                    if (manifest.officeFormat.isNotBlank()) {
                        archiveLines += "提示：检测到这是 Office 包（office." + manifest.officeFormat +
                            "），用 document_extract(id=" + record.id + ") 按文档读取。"
                    }
                    val preview = manifest.entries.take(60)
                    archiveLines += "逐文件清单（前 " + preview.size + " 个）："
                    preview.forEach { archiveLines += "  " + ArchiveExtractor.entryLine(it) }
                    if (manifest.entries.size > preview.size) {
                        archiveLines += "  …其余 " + (manifest.entries.size - preview.size) + " 个条目用 document_extract(id=" +
                            record.id + ", offset=" + (preview.size + 1) + ") 分页查看；单文件用 document_extract(id=" +
                            record.id + ", file=\"相对路径\") 读取。"
                    } else {
                        archiveLines += "单文件用 document_extract(id=" + record.id +
                            ", file=\"相对路径\", offset=1, limit=200) 分页读取；二进制条目传 file= 只返回元信息。"
                    }
                }
            }
        }

        val lines = listOf(
            "编号：${record.id}",
            "原始名：${record.originalName}",
            "存储名：${record.storageName.ifBlank { "无（记录缺失）" }}",
            "MIME：${record.mime}",
            "主类型：${record.mainType}",
            "标签：${record.tags.joinToString("/").ifBlank { "无" }}",
            "大小：${formatBytes(record.size)}",
            "SHA-256：${record.sha256.ifBlank { "未计算" }}",
            "状态：${statusLabel(record.status)}",
            "关联消息：${record.messageId.ifBlank { "无" }}",
            "来源：${item.source}",
            "原件：$fileState",
            "会话：…${sessionTag(conv)}",
        ) + metaLines + productLines + imageLines + mediaLines + completenessLines + archiveLines + listOf(
            "说明：" + AttachmentExtractor.capabilityNote(record),
        )
        val full = when {
            record.missing -> lines + listOf(
                "记录状态：历史引用，但收件箱记录缺失。${record.missingReason}",
                "可提取：否。$missingActionHint",
            )
            record.error.isNotBlank() -> lines + "错误：${record.error}"
            else -> lines
        }
        return ToolOutcome(full.joinToString("\n"))
    }

    override suspend fun attachmentExtract(id: String): ToolOutcome {
        val conv = currentTaskId()
        val box = inbox()
        val record = resolveRecord(id)
            ?: return ToolOutcome("未找到附件编号 $id；请先用 attachment_list 查看当前会话的附件。", true)
        if (record.missing) {
            return ToolOutcome("该附件是历史引用，收件箱记录缺失，无法提取：${record.missingReason}。$missingActionHint", true)
        }
        if (record.status == AttachmentStatus.FAILED) {
            return ToolOutcome("附件已处于失败状态：${record.error.ifBlank { "原因未记录" }}。", true)
        }
        val root = box.inboxRoot(conv)
        val workDir = linux.workDir(currentWorkspaceId())
        val products = record.products.toMutableMap()
        val meta = JSONObject(record.meta.toString())
        val completenessLines = mutableListOf<String>()

        val source = File(root, record.relativePath)
        if (record.mainType == AttachmentType.TEXT && source.isFile) {
            val normalized = TextNormalizer.normalize(source.readBytes(), record.originalName)
            if (normalized.text.isNotEmpty()) {
                val sidecar = File(root, record.id + "-text.txt")
                sidecar.writeText(normalized.text)
                products["text_copy"] = sidecar.relativeTo(root).path
                runCatching {
                    val chatDir = ConversationFiles.ensure(workDir, conv)
                    val chatFile = File(chatDir, ConversationFiles.textCopyName(record.originalName))
                    chatFile.writeText(normalized.text)
                    val chatGuest = ConversationFiles.containerDir(conv) + "/" + chatFile.name
                    products["chat_copy"] = chatGuest
                    meta.put("chatCopy", chatGuest)
                }
                meta.put("language", normalized.language)
                meta.put("charset", normalized.charset)
                meta.put("lineCount", normalized.lineCount)
                meta.put("totalLines", normalized.totalLines)
                meta.put("truncated", normalized.truncated)
                completenessLines += AttachmentCompleteness.text(
                    normalized.lineCount,
                    normalized.totalLines,
                    normalized.truncated,
                )
                normalized.table?.let { table ->
                    meta.put("tableColumns", table.columnCount)
                    meta.put("tableRows", table.rowCount)
                    meta.put("tableOddRows", table.oddRows)
                }
            }
            val notesArray = meta.optJSONArray("notes") ?: JSONArray()
            normalized.notes.forEach { notesArray.put(it) }
            meta.put("notes", notesArray)
        }
        val imageMeta = AttachmentExtractor.imageMeta(record, root)
        imageMeta.keys().asSequence().forEach { key ->
            meta.put(key, imageMeta.optInt(key))
        }
        if (record.mainType == AttachmentType.IMAGE) {
            attachOcrProduct(record, root, products, meta)
        }
        var archiveBlock: String? = null
        var archiveError = ""
        val archiveManifest = AttachmentExtractor.archiveManifest(record, root)
        if (archiveManifest != null) {
            if (archiveManifest.errorCode.isNotBlank()) {
                archiveError = archiveManifest.error
                meta.put("documentNote", archiveManifest.error)
            } else {
                val sidecar = File(root, record.id + "-listing.txt")
                sidecar.parentFile?.mkdirs()
                sidecar.writeText(ArchiveExtractor.renderFullManifest(archiveManifest, record.originalName, record.size))
                products["archive_listing"] = sidecar.relativeTo(root).path
                meta.put("entry_count", archiveManifest.totalCount)
                meta.put("archiveTextCount", archiveManifest.textCount)
                meta.put("archiveBinaryCount", archiveManifest.binaryCount)
                meta.put("archiveDirCount", archiveManifest.dirCount)
                if (archiveManifest.officeFormat.isNotBlank()) meta.put("officeFormat", archiveManifest.officeFormat)
                archiveBlock = ArchiveExtractor.renderManifestPage(archiveManifest, record.originalName, record.size)
            }
        }

        var docStatus: String? = null
        var docError = ""
        var docBodyBlock: String? = null
        AttachmentExtractor.documentCopy(record, root, archiveManifest?.officeFormat.orEmpty()).let { (result, copy) ->
            if (copy != null) {
                products["doc_copy"] = copy
                meta.put("docFormat", result.format)
                meta.put("structureCount", result.structureCount)
                meta.put("truncated", result.truncated)
                meta.put("docTotalLines", result.totalLines)
                if (result.structureNote.isNotBlank()) meta.put("structureNote", result.structureNote)
                if (result.format == "xlsx") {
                    meta.put("formulaCells", result.formulaCells)
                    meta.put("formulaCached", result.formulaCached)
                    meta.put("formulaUncached", result.formulaUncached)
                }
                val copyFile = File(root, copy)
                val copyLines = if (copyFile.isFile) {
                    runCatching { copyFile.readText().lineSequence().toList().size }.getOrDefault(0)
                } else {
                    0
                }
                meta.put("docLines", copyLines)
                completenessLines += AttachmentCompleteness.document(copyLines, result.totalLines, result.truncated)
                var chatGuest: String? = null
                if (copyFile.isFile) {
                    runCatching {
                        val chatDir = ConversationFiles.ensure(workDir, conv)
                        val chatFile = File(chatDir, ConversationFiles.documentCopyName(record.originalName))
                        copyFile.copyTo(chatFile, overwrite = true)
                        val guest = ConversationFiles.containerDir(conv) + "/" + chatFile.name
                        chatGuest = guest
                        products["chat_copy"] = guest
                        meta.put("chatCopy", guest)
                    }
                }
                val fullText = result.text
                if (!fullText.isNullOrEmpty()) {
                    val page = DocumentExtractView.page(
                        text = fullText,
                        totalLines = result.totalLines,
                        offset = 1,
                        limit = DocumentExtractView.DEFAULT_LINE_LIMIT,
                    )
                    docBodyBlock = DocumentExtractView.render(
                        page = page,
                        sourceLabel = "附件 " + record.originalName + "（id " + record.id + "）",
                        format = result.format,
                        sizeBytes = record.size,
                        detail = result.detail,
                        copyGuestPath = chatGuest,
                        truncated = result.truncated,
                        limit = DocumentExtractView.DEFAULT_LINE_LIMIT,
                        structureNote = result.structureNote,
                        profileNote = result.profileNote,
                    )
                }
            }
            if (result.error.isNotBlank() && result.format != "unknown") {
                meta.put("documentNote", result.error)
                docError = result.error
            }
            docStatus = result.status
        }

        var mediaBlock: String? = null
        if (record.mainType == AttachmentType.VIDEO) {
            val probe = if (source.isFile) probeMedia(source) else {
                VideoMetadata(errorCode = "ERR_NOT_FOUND", error = "视频原件不存在")
            }
            meta.put("videoParsed", probe.parsed)
            meta.put("videoSource", probe.source)
            if (probe.errorCode.isNotBlank()) {
                meta.put("videoError", probe.error.ifBlank { probe.errorCode })
            } else {
                meta.put("videoContainer", probe.container)
                meta.put("videoDurationMs", probe.durationMs)
                meta.put("videoWidth", probe.width)
                meta.put("videoHeight", probe.height)
                meta.put("videoFrameRate", probe.frameRate)
                meta.put("videoCodec", probe.videoCodec)
                meta.put("videoAudioTracks", probe.audioTracks.size)
                meta.put("videoSubtitleTracks", probe.subtitleTracks.size)
            }
            var extraction: SubtitleExtraction? = null
            if (probe.parsed && probe.subtitleTracks.isNotEmpty() && source.isFile) {
                extraction = runCatching { VideoProbe.extractSubtitles(source, probe) }.getOrElse { error ->
                    SubtitleExtraction(
                        tracksFound = probe.subtitleTracks.size,
                        supported = true,
                        note = "字幕提取失败：" + (error.message ?: "解析异常"),
                    )
                }
                val subtitleText = extraction.text
                if (!subtitleText.isNullOrEmpty()) {
                    val sidecar = File(root, record.id + "-subtitle.txt")
                    sidecar.parentFile?.mkdirs()
                    sidecar.writeText(subtitleText)
                    products["subtitle_text"] = sidecar.relativeTo(root).path
                    meta.put("videoSubtitleLines", extraction.lineCount)
                    meta.put("videoSubtitleCodec", extraction.trackCodec)
                }
            } else if (probe.parsed && probe.subtitleTracks.isEmpty()) {
                extraction = SubtitleExtraction(
                    tracksFound = 0,
                    supported = false,
                    note = "无软字幕轨（外挂 srt 请作为文本附件发送；音频转写依赖 ASR，当前未就绪）",
                )
            }
            if (extraction != null) meta.put("videoSubtitleNote", extraction.note)
            val frameStore = VideoFrameStore(root)
            val framesDelivered = deliveredFrameCount(frameStore, record.id)
            val blockLines = mutableListOf<String>()
            blockLines += VideoView.metadataLines(probe, "视频元数据")
            if (probe.parsed) {
                blockLines += subtitleStatusLine(probe, extraction, persisted = !extraction?.text.isNullOrBlank())
                blockLines += frameLedgerLines(frameStore, record.id)
                blockLines += VideoView.contentChannels(
                    meta = probe,
                    framesDelivered = framesDelivered,
                    subtitleState = subtitleChannelState(probe, extraction),
                    subtitleAvailable = subtitleAvailable(extraction),
                )
                blockLines += "内容说明：本条提取的是容器与轨道元数据" +
                    (if (!extraction?.text.isNullOrBlank()) "及软字幕文本" else "") +
                    "；画面内容请用 video_frames 抽帧查看；音频转写（ASR）依赖未就绪，当前不提供。"
            } else {
                blockLines += "视频元数据未解析成功（" + probe.errorCode.ifBlank { "ERR_CORRUPT" } + "）：" +
                    probe.error.ifBlank { "未读取到时长或分辨率" }
                blockLines += VideoView.contentChannels(probe, 0, "✘（元数据未解析，无法定位字幕轨）", false)
            }
            mediaBlock = blockLines.joinToString("\n")
        } else if (record.mainType == AttachmentType.AUDIO) {
            val probe = if (source.isFile) probeMedia(source) else {
                VideoMetadata(errorCode = "ERR_NOT_FOUND", error = "音频原件不存在")
            }
            meta.put("audioParsed", probe.parsed)
            meta.put("audioSource", probe.source)
            if (probe.errorCode.isNotBlank()) {
                meta.put("audioError", probe.error.ifBlank { probe.errorCode })
            } else {
                meta.put("audioContainer", probe.container)
                meta.put("audioDurationMs", probe.durationMs)
                meta.put("audioCodec", probe.audioTracks.firstOrNull()?.codec ?: probe.videoCodec)
                meta.put("audioTracks", probe.audioTracks.size)
            }
            mediaBlock = audioMetadataLines(probe).joinToString("\n")
        }

        val understood = when {
            record.mainType == AttachmentType.DOCUMENT -> docStatus == AttachmentStatus.UNDERSTANDABLE
            record.mainType == AttachmentType.ARCHIVE ->
                archiveError.isBlank() &&
                    (archiveManifest?.officeFormat.isNullOrBlank() || docStatus == AttachmentStatus.UNDERSTANDABLE)
            record.mainType == AttachmentType.VIDEO -> meta.optBoolean("videoParsed", false)
            record.mainType == AttachmentType.AUDIO -> meta.optBoolean("audioParsed", false)
            record.mainType in listOf(AttachmentType.IMAGE, AttachmentType.TEXT) -> true
            else -> false
        }
        val status = when {
            record.mainType == AttachmentType.DOCUMENT -> docStatus ?: AttachmentStatus.PARTIAL
            record.mainType == AttachmentType.VIDEO ->
                if (meta.optBoolean("videoParsed", false)) AttachmentStatus.UNDERSTANDABLE else AttachmentStatus.PARTIAL
            record.mainType == AttachmentType.AUDIO ->
                if (meta.optBoolean("audioParsed", false)) AttachmentStatus.UNDERSTANDABLE else AttachmentStatus.PARTIAL
            understood -> AttachmentStatus.UNDERSTANDABLE
            else -> AttachmentStatus.PARTIAL
        }
        val updated = record.copy(
            status = status,
            products = products,
            meta = meta,
            error = when {
                status == AttachmentStatus.FAILED -> docError
                archiveError.isNotBlank() -> archiveError
                else -> ""
            },
            updatedAt = System.currentTimeMillis(),
        )
        box.upsert(conv, updated)

        val productLines = products.map { (kind, path) -> "- $kind: $path" }
        val summary = when {
            productLines.isNotEmpty() -> "已生成产物：\n" + productLines.joinToString("\n")
            mediaBlock != null -> "本次未生成文件产物；元数据与通道状态见上方说明。"
            else -> "当前版本没有可生成的模型友好产物。"
        }
        val completeness = if (completenessLines.isEmpty()) "" else completenessLines.joinToString("\n")
        val leadingBlock = docBodyBlock ?: archiveBlock ?: mediaBlock
        val output = buildString {
            leadingBlock?.let { block ->
                append(block)
                append("\n\n")
            }
            append("附件 ${record.originalName}（${statusLabel(updated.status)}）\n")
            append(summary)
            if (archiveError.isNotBlank()) {
                append("\n")
                append(archiveError)
            }
            append("\n说明：")
            append(AttachmentExtractor.capabilityNote(updated))
            if (completeness.isNotEmpty()) {
                append("\n")
                append(completeness)
            }
        }
        return ToolOutcome(output)
    }

    override suspend fun attachmentRead(id: String, startLine: Int, endLine: Int): ToolOutcome {
        val conv = currentTaskId()
        val record = resolveRecord(id)
            ?: return ToolOutcome("未找到附件编号 $id；请先用 attachment_list 查看当前会话的附件。", true)
        if (record.missing) {
            return ToolOutcome("该附件是历史引用，收件箱记录缺失，无法读取：${record.missingReason}。$missingActionHint", true)
        }
        val source = inbox().sourceFile(conv, record)
        if (!source.isFile) return ToolOutcome("附件原件不存在，无法读取。", true)
        val normalized = TextNormalizer.normalize(source.readBytes(), record.originalName)
        if (normalized.text.isEmpty()) {
            return ToolOutcome("该附件不是可读文本：" + normalized.notes.joinToString("；"), true)
        }
        val (from, to) = TextNormalizer.clampRange(startLine, endLine, normalized.lineCount)
        val segment = TextNormalizer.readSegment(normalized.text, from, to)
        val header = buildString {
            append("编号：").append(record.id).append("\n")
            append("语言：").append(normalized.language).append(" · 编码：").append(normalized.charset).append("\n")
            append("行段：").append(from).append("–").append(to).append(" / ").append(normalized.lineCount)
            normalized.table?.let { table ->
                append("\n表格：").append(table.columnCount).append(" 列，").append(table.rowCount)
                append(" 行，异常行 ").append(table.oddRows)
            }
        }
        return ToolOutcome(header + "\n" + segment)
    }

    override suspend fun documentExtract(
        path: String,
        id: String,
        file: String,
        format: String,
        offset: Int,
        limit: Int,
    ): ToolOutcome {
        val conv = currentTaskId()
        val workDir = linux.workDir(currentWorkspaceId())
        val formatHint = format.trim().ifEmpty { "auto" }
        val entryPath = file.trim()
        val lineLimit = limit.coerceIn(1, DocumentExtractView.MAX_LINE_LIMIT)
        if (id.isNotEmpty()) {
            val record = resolveRecord(id)
                ?: return ToolOutcome(
                    "错误码：ERR_NOT_FOUND\n检测到：当前会话收件箱中没有附件编号 " + id + "。\n" +
                        "建议：先用 attachment_list 查看当前会话的附件编号，再用返回的 id 重试。",
                    true,
                )
            if (record.missing) {
                return ToolOutcome(
                    "错误码：ERR_NOT_FOUND\n检测到：附件 " + id + " 是历史引用，收件箱记录缺失（" + record.missingReason + "）。\n" +
                        "建议：" + missingActionHint + "，或重新发送该文件。",
                    true,
                )
            }
            val source = inbox().sourceFile(conv, record)
            if (!source.isFile) {
                return ToolOutcome(
                    "错误码：ERR_NOT_FOUND\n检测到：附件 " + record.originalName + "（id " + id + "）的原件不在收件箱缓存中。\n" +
                        "建议：重新发送该附件后再提取。",
                    true,
                )
            }
            val docFormat = DocumentBodyExtractor.documentFormat(record.originalName)
            val isDocumentExt = docFormat in setOf("docx", "xlsx", "pptx", "odt", "ods", "odp", "pdf", "legacy")
            val isText = record.mainType == AttachmentType.TEXT && !isDocumentExt
            if (!isText && !isDocumentExt) {
                if (record.mainType == AttachmentType.ARCHIVE || archiveCandidate(source, record.originalName)) {
                    return archiveResponse(
                        source = source,
                        originalName = record.originalName,
                        sourceLabel = "附件 " + record.originalName + "（id " + record.id + "）",
                        file = entryPath,
                        formatHint = formatHint,
                        offset = offset,
                        limit = lineLimit,
                        conv = conv,
                        workDir = workDir,
                    )
                }
                return ToolOutcome(
                    "错误码：ERR_UNSUPPORTED\n检测到：附件 " + record.originalName + " 的类型是 " + record.mainType + "，不是文档、文本或压缩包。\n" +
                        "建议：图片用 image_slice，文本用 attachment_read，压缩包用 document_extract 查看清单。",
                    true,
                )
            }
            if (entryPath.isNotEmpty()) {
                return ToolOutcome(
                    "错误码：ERR_UNSUPPORTED\n检测到：file 参数只适用于压缩包，当前附件是 " + docFormat + "。\n" +
                        "建议：去掉 file 参数，直接用 offset/limit 分页读取。",
                    true,
                )
            }
            return extractDocumentResponse(
                source = source,
                originalName = record.originalName,
                sourceLabel = "附件 " + record.originalName + "（id " + record.id + "）",
                formatHint = formatHint,
                offset = offset,
                limit = lineLimit,
                conv = conv,
                workDir = workDir,
                textInput = isText,
            )
        }

        val guest = ContainerFiles.resolveWorkPath(path)
            ?: return ToolOutcome(
                "错误码：ERR_INVALID_PATH\n检测到：路径 " + path + " 不合法，或位于当前工作区之外。\n" +
                    "建议：传相对 /root 的路径或 /root/... 绝对路径（例如 /root/蓝图副本.docx）；可先用 list_dir 或 find_files 查找。",
                true,
            )
        if (guest == ContainerFiles.HOME) {
            return ToolOutcome(
                "错误码：ERR_INVALID_PATH\n检测到：path 指向工作区根目录 /root。\n建议：请指定具体文档文件路径。",
                true,
            )
        }
        val relative = guest.removePrefix("/root").trimStart('/')
        val base = workDir.canonicalFile
        val local = runCatching { File(base, relative).canonicalFile }.getOrNull()
            ?: return ToolOutcome("错误码：ERR_INVALID_PATH\n检测到：路径 " + path + " 无法解析。\n建议：确认路径写法（相对 /root 或 /root/...）。", true)
        val basePath = base.toPath()
        if (local.toPath() != basePath && !local.toPath().startsWith(basePath)) {
            return ToolOutcome(
                "错误码：ERR_INVALID_PATH\n检测到：路径 " + path + " 解析后超出当前工作区（可能是符号链接指向工作区外）。\n" +
                    "建议：改用工作区内文件的真实路径。",
                true,
            )
        }
        if (!local.isFile) {
            return ToolOutcome(
                "错误码：ERR_NOT_FOUND\n检测到：工作区内不存在文件 " + path + "（或不是普通文件）。\n" +
                    "建议：确认路径相对 /root，可先用 list_dir 或 find_files 查找；已导入的附件也可能在本对话目录 /root/.riolu/chats/ 下。",
                true,
            )
        }
        if (archiveCandidate(local, local.name)) {
            return archiveResponse(
                source = local,
                originalName = local.name,
                sourceLabel = guest,
                file = entryPath,
                formatHint = formatHint,
                offset = offset,
                limit = lineLimit,
                conv = conv,
                workDir = workDir,
            )
        }
        if (entryPath.isNotEmpty()) {
            return ToolOutcome(
                "错误码：ERR_UNSUPPORTED\n检测到：file 参数只适用于压缩包，当前文件不是压缩包。\n" +
                    "建议：去掉 file 参数，直接用 offset/limit 分页读取。",
                true,
            )
        }
        return extractDocumentResponse(
            source = local,
            originalName = local.name,
            sourceLabel = guest,
            formatHint = formatHint,
            offset = offset,
            limit = lineLimit,
            conv = conv,
            workDir = workDir,
            textInput = false,
        )
    }

    /** 判断文件是否应按压缩包处理：已接入的文档格式不进入此路径，避免 OOXML 退回条目清单 */
    private fun archiveCandidate(source: File, originalName: String): Boolean {
        if (DocumentBodyExtractor.documentFormat(originalName) in setOf("docx", "xlsx", "pptx", "odt", "ods", "odp", "pdf", "legacy")) {
            return false
        }
        val header = ByteArray(8)
        val read = runCatching { source.inputStream().use { it.read(header) } }.getOrDefault(0)
        if (read >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()) return true
        val ext = originalName.substringAfterLast('.', "").lowercase()
        return ext in setOf("zip", "apk", "jar", "war", "aab", "apks", "xapk", "epub", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar")
    }

    /** 压缩包统一入口：file 非空按单文件分页取件；否则清单先行；改名 Office 包自动转交文档解析 */
    private fun archiveResponse(
        source: File,
        originalName: String,
        sourceLabel: String,
        file: String,
        formatHint: String,
        offset: Int,
        limit: Int,
        conv: String,
        workDir: File,
    ): ToolOutcome {
        if (file.isNotEmpty()) {
            return extractArchiveEntry(source, sourceLabel, file, offset, limit, conv, workDir)
        }
        val manifest = ArchiveExtractor.inspect(source)
        if (manifest.errorCode.isNotBlank()) return ToolOutcome(manifest.error, true)
        if (manifest.officeFormat.isNotBlank()) {
            if (formatHint == "auto" || formatHint == manifest.officeFormat) {
                return extractDocumentResponse(
                    source = source,
                    originalName = originalName,
                    sourceLabel = sourceLabel,
                    formatHint = manifest.officeFormat,
                    offset = offset,
                    limit = limit,
                    conv = conv,
                    workDir = workDir,
                    textInput = false,
                )
            }
            return ToolOutcome(
                "错误码：ERR_TYPE_MISMATCH\n检测到：压缩包内实际是 Office 包（office." + manifest.officeFormat +
                    "），但 format 指定为 " + formatHint + "。\n" +
                    "建议：改用 format=" + manifest.officeFormat + " 或去掉 format 重试；查看条目清单请去掉 format 并传 file 参数。",
                true,
            )
        }
        if (formatHint != "auto") {
            return ToolOutcome(
                "错误码：ERR_TYPE_MISMATCH\n检测到：这是普通压缩包（共 " + manifest.totalCount +
                    " 个条目），不是 " + formatHint + " 文档。\n" +
                    "建议：去掉 format 查看压缩包清单；单文件用 document_extract(file=\"相对路径\", offset=1, limit=200) 读取。",
                true,
            )
        }
        return ToolOutcome(ArchiveExtractor.renderManifestPage(manifest, originalName, source.length(), offset, limit))
    }

    /** 读取压缩包内单个条目：文本按行分页并写正文副本，二进制只返回元信息 */
    private fun extractArchiveEntry(
        source: File,
        sourceLabel: String,
        file: String,
        offset: Int,
        limit: Int,
        conv: String,
        workDir: File,
    ): ToolOutcome {
        val entry = ArchiveExtractor.readEntry(source, file)
        if (entry.errorCode.isNotBlank()) return ToolOutcome(entry.error, true)
        if (entry.kind == "binary") return ToolOutcome(ArchiveExtractor.renderBinaryInfo(entry))
        val text = entry.text.orEmpty()
        val label = sourceLabel + " :: " + entry.path
        if (text.isEmpty()) {
            val emptyPage = DocumentExtractView.Page(
                body = "",
                startLine = offset.coerceAtLeast(1),
                endLine = 0,
                totalLines = 0,
                copyLines = 0,
                stoppedByChars = false,
                partialLine = false,
                nextOffset = null,
            )
            val rendered = DocumentExtractView.render(
                page = emptyPage,
                sourceLabel = label,
                format = "zip 条目",
                sizeBytes = entry.size,
                detail = "条目 " + entry.path + " · 编码 " + entry.charset,
                copyGuestPath = null,
                truncated = entry.truncated,
                limit = limit,
                emptyNote = entry.notes.joinToString("；").ifBlank { "（该条目为空文件）" },
                structureNote = "压缩包内条目：" + entry.path,
            )
            return ToolOutcome(rendered)
        }
        val chatCopyGuest = runCatching {
            val chatDir = ConversationFiles.ensure(workDir, conv)
            val prefix = source.name.substringBeforeLast('.', source.name).ifBlank { "archive" }
            val copyName = ConversationFiles.safeFileName(prefix + "-" + entry.path)
            val chatFile = File(chatDir, copyName)
            chatFile.writeText(text)
            ConversationFiles.containerDir(conv) + "/" + chatFile.name
        }.getOrNull()
        val page = DocumentExtractView.page(text = text, totalLines = entry.totalLines, offset = offset, limit = limit)
        val start = offset.coerceAtLeast(1)
        if (page.copyLines > 0 && start > page.copyLines) {
            return ToolOutcome("offset=" + start + " 超出条目正文行数（共 " + page.copyLines + " 行），请把 offset 调到 1-" + page.copyLines + "。")
        }
        val detailParts = mutableListOf("条目 " + entry.path, "编码 " + entry.charset)
        entry.notes.filter { it.isNotBlank() }.forEach { detailParts += it }
        val rendered = DocumentExtractView.render(
            page = page,
            sourceLabel = label,
            format = "zip 条目",
            sizeBytes = entry.size,
            detail = detailParts.joinToString(" · "),
            copyGuestPath = chatCopyGuest,
            truncated = entry.truncated,
            limit = limit,
            structureNote = "压缩包内条目：" + entry.path,
        )
        return ToolOutcome(rendered)
    }

    /** document_extract 的统一执行与输出：文档走同一解析管线，文本走归一化，正文副本写入本对话目录 */
    private fun extractDocumentResponse(
        source: File,
        originalName: String,
        sourceLabel: String,
        formatHint: String,
        offset: Int,
        limit: Int,
        conv: String,
        workDir: File,
        textInput: Boolean,
    ): ToolOutcome {
        val result: DocumentExtractResult = if (textInput) {
            val normalized = TextNormalizer.normalize(source.readBytes(), originalName)
            if (normalized.text.isEmpty()) {
                val note = normalized.notes.joinToString("；").ifBlank { "文件为空或不是可读文本" }
                return ToolOutcome(
                    "错误码：ERR_NO_TEXT_PART\n检测到：附件 " + originalName + " 归一化后没有可读文本（" + note + "）。\n" +
                        "建议：该附件可能不是文本文件，请用 attachment_read 或 attachment_inspect 查看说明。",
                    true,
                )
            }
            DocumentExtractResult(
                format = "text",
                text = normalized.text,
                structureCount = normalized.lineCount,
                status = AttachmentStatus.UNDERSTANDABLE,
                error = "",
                truncated = normalized.truncated,
                totalLines = normalized.totalLines,
                errorCode = "",
                detail = "文本归一化",
                structureNote = "已按文本归一化，共 " + normalized.totalLines + " 行",
            )
        } else {
            DocumentBodyExtractor.extract(source, originalName, formatHint)
        }
        if (result.status == AttachmentStatus.FAILED || (result.text == null && result.errorCode.isNotEmpty())) {
            val message = result.error.ifBlank { "错误码：" + result.errorCode + "\n文档提取失败。" }
            return ToolOutcome(message, true)
        }
        if (result.text == null) {
            val emptyPage = DocumentExtractView.Page(
                body = "",
                startLine = offset.coerceAtLeast(1),
                endLine = 0,
                totalLines = 0,
                copyLines = 0,
                stoppedByChars = false,
                partialLine = false,
                nextOffset = null,
            )
            val rendered = DocumentExtractView.render(
                page = emptyPage,
                sourceLabel = sourceLabel,
                format = result.format,
                sizeBytes = source.length(),
                detail = result.detail,
                copyGuestPath = null,
                truncated = false,
                limit = limit,
                emptyNote = result.error.ifBlank { "（未发现文本部件）" },
                structureNote = result.structureNote,
                profileNote = result.profileNote,
            )
            return ToolOutcome(rendered)
        }
        val chatCopyGuest = runCatching {
            val chatDir = ConversationFiles.ensure(workDir, conv)
            val fileName = if (result.format == "text") {
                ConversationFiles.textCopyName(originalName)
            } else {
                ConversationFiles.documentCopyName(originalName)
            }
            val chatFile = File(chatDir, fileName)
            chatFile.writeText(result.text)
            ConversationFiles.containerDir(conv) + "/" + chatFile.name
        }.getOrNull()
        val page = DocumentExtractView.page(
            text = result.text,
            totalLines = result.totalLines,
            offset = offset,
            limit = limit,
        )
        val start = offset.coerceAtLeast(1)
        if (page.copyLines > 0 && start > page.copyLines) {
            return ToolOutcome("offset=" + start + " 超出正文行数（共 " + page.copyLines + " 行），请把 offset 调到 1-" + page.copyLines + "。")
        }
        val rendered = DocumentExtractView.render(
            page = page,
            sourceLabel = sourceLabel,
            format = result.format,
            sizeBytes = source.length(),
            detail = result.detail,
            copyGuestPath = chatCopyGuest,
            truncated = result.truncated,
            limit = limit,
            structureNote = result.structureNote,
            profileNote = result.profileNote,
        )
        return ToolOutcome(rendered)
    }

    override suspend fun attachmentImport(id: String, targetPath: String): ToolOutcome {
        val conv = currentTaskId()
        val box = inbox()
        val record = resolveRecord(id)
            ?: return ToolOutcome("未找到附件编号 $id；请先用 attachment_list 查看当前会话的附件。", true)
        if (record.missing) {
            return ToolOutcome("该附件是历史引用，收件箱记录缺失，无法导入：${record.missingReason}。$missingActionHint", true)
        }
        val source = box.sourceFile(conv, record)
        if (!source.isFile) return ToolOutcome("附件原件已不存在，无法导入：${record.originalName}", true)

        val workDir = linux.workDir(currentWorkspaceId())
        val explicitTarget = targetPath.trim()
        val defaulted = explicitTarget.isEmpty()
        val guest = if (defaulted) {
            ConversationFiles.ensure(workDir, conv)
            ConversationFiles.defaultImportGuestPath(conv, record.originalName)
        } else {
            ContainerFiles.resolveWorkPath(explicitTarget)
                ?: return ToolOutcome("目标路径不合法：只能导入到容器工作目录 /root 下。", true)
        }
        if (guest == ContainerFiles.HOME) return ToolOutcome("导入目标不能是工作区根目录本身，请指定具体文件路径。", true)

        val relative = guest.removePrefix("/root").trimStart('/')
        val localTarget = runCatching { File(workDir, relative).canonicalFile }.getOrNull()
            ?: return ToolOutcome("目标路径不合法：$relative", true)
        val rootPath = workDir.canonicalFile.toPath()
        if (localTarget.toPath() != rootPath && !localTarget.toPath().startsWith(rootPath)) {
            return ToolOutcome("目标路径超出当前工作区范围：$relative", true)
        }

        val overwrite = localTarget.exists()
        localTarget.parentFile?.mkdirs()
        runCatching { source.copyTo(localTarget, overwrite = true) }
            .onFailure { return ToolOutcome("导入文件失败：" + (it.message ?: "写入出错"), true) }

        val updated = record.copy(
            products = record.products + ("workspace_import" to guest),
            status = AttachmentStatus.UNDERSTANDABLE,
            updatedAt = System.currentTimeMillis(),
        )
        box.upsert(conv, updated)
        val action = if (overwrite) "覆盖" else "导入"
        val targetLabel = if (defaulted) "本对话文件目录" else "工作区"
        val hint = if (defaulted) "该文件只跟随本对话，不进入项目根目录；用户未指定去留时可在收尾汇总询问。" else ""
        return ToolOutcome("已${action}到${targetLabel}：" + displayWorkPath(guest) + "（" + formatBytes(source.length()) + "）。${hint}普通提取产物保留在附件缓存，未写入长期记忆。")
    }

    /**
     * 接收外部分享或系统选择器给出的文件 Uri，落盘到指定会话收件箱。
     *
     * 会话标识由调用方显式传入：缺少会话标识时直接拒绝，不再按无上下文回落 default 目录，
     * 避免附件落到别的会话收件箱导致本轮请求查不到图片记录。
     */
    suspend fun ingestAttachment(
        uri: Uri,
        originalName: String,
        messageId: String,
        workspaceId: String,
        conversationId: String,
    ): AttachmentRecord? {
        if (conversationId.isBlank()) {
            RioluLogger.w("AgentToolHost", "附件接收缺少会话标识，已拒绝落盘：$originalName")
            return null
        }
        val workspace = workspaceId.ifBlank { currentWorkspaceId() }
        val mime = runCatching { appContext.contentResolver.getType(uri) }.getOrNull().orEmpty()
        val stream = runCatching { appContext.contentResolver.openInputStream(uri) }.getOrNull()
        if (stream == null) {
            // 空流或读取异常不能静默丢记录：落一条 FAILED 记录，便于界面展示失败原因与重试入口
            val now = System.currentTimeMillis()
            val record = AttachmentRecord(
                id = UUID.randomUUID().toString(),
                originalName = AttachmentFiles.sanitizeDisplayName(originalName),
                storageName = "",
                relativePath = "",
                mime = mime.ifBlank { "application/octet-stream" },
                mainType = AttachmentType.UNKNOWN,
                size = 0L,
                status = AttachmentStatus.FAILED,
                workspaceId = workspace,
                conversationId = conversationId,
                messageId = messageId,
                createdAt = now,
                updatedAt = now,
                error = "无法打开文件内容（ContentResolver 返回空流或读取异常）",
            )
            inbox().upsert(conversationId, record)
            RioluLogger.w(
                "AgentToolHost",
                "附件接收失败：会话 …${sessionTag(conversationId)}，名称 $originalName，原因：空流；FAILED 记录 ${record.id}",
            )
            return record
        }
        return inbox().ingest(conversationId, messageId, originalName, mime, stream, workspace)
    }

    override suspend fun memoryStoreBatch(drafts: List<MemoryDraft>): ToolOutcome {
        if (!linux.isReady()) {
            return ToolOutcome("本地 Linux 环境还没装好，暂时无法写入记忆。", true)
        }
        if (!linux.ensureProvisioned()) {
            return ToolOutcome(
                "内置记忆库还没准备好：" + (linux.provisionError() ?: "请到「我的 → Linux 环境」查看状态并重试。"),
                true,
            )
        }
        val workspaceId = currentWorkspaceId()
        val taskId = currentTaskId()
        val conversationId = if (taskId == "default") "" else taskId
        val statements = drafts.take(20).mapNotNull { draft ->
            val text = MemoryRanking.normalizeContent(draft.content)
            if (text.isEmpty() || text.length > 4000) return@mapNotNull null
            val kind = MemoryRanking.normalizeKind(draft.kind, text)
            val importance = draft.importance.coerceIn(0.1, 1.0)
            var scope = MemoryScope.parseOrNull(draft.scope) ?: MemoryScope.WORKSPACE
            if (scope == MemoryScope.CONVERSATION && conversationId.isEmpty()) scope = MemoryScope.WORKSPACE
            if (scope == MemoryScope.GLOBAL) {
                MemorySql.queuePromotion(text, kind, importance, conversationId, draft.promotedFrom)
            } else {
                val scopeKey = if (scope == MemoryScope.CONVERSATION) conversationId else workspaceId
                MemorySql.store(
                    text = text,
                    kind = kind,
                    importance = importance,
                    workspaceId = workspaceId,
                    scope = scope,
                    scopeKey = scopeKey,
                    parentWorkspaceId = MemoryTierPolicy.parentWorkspaceId(scope, workspaceId),
                    promotedFrom = draft.promotedFrom,
                )
            }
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
        val queued = rows.count { it.substringAfterLast('\t') == "queued" }
        val queuedDuplicates = rows.count { it.substringAfterLast('\t') == "pending_duplicate" }
        return ToolOutcome(
            "自动记忆写入完成：新增 $inserted 条，合并强化 $merged 条，提交全局待审批 $queued 条" +
                if (queuedDuplicates > 0) "（跳过重复待审批 $queuedDuplicates 条）。" else "。",
        )
    }

    /** 当前协程绑定的工作区；没有绑定时归入默认工作区 */
    private suspend fun currentWorkspaceId(): String =
        currentCoroutineContext()[WorkspaceContext]?.workspaceId?.takeIf { it.isNotBlank() }
            ?: WorkspaceDefaults.DEFAULT_ID

    /** 当前协程绑定的任务标识（当前对话）；后台任务没有绑定时归入 default */
    private suspend fun currentTaskId(): String =
        currentCoroutineContext()[WorkspaceContext]?.taskId?.takeIf { it.isNotBlank() } ?: "default"

    /** 删除某个工作区在记忆库里的全部条目：工作区级 + 其下对话级，不影响全局与其他工作区 */
    suspend fun purgeWorkspaceMemories(workspaceId: String) {
        if (workspaceId.isBlank() || workspaceId == WorkspaceDefaults.DEFAULT_ID) return
        if (!linux.isReady() || !linux.isProvisioned()) return
        val result = memoryDbMutex.withLock {
            linux.runUnprivileged(ContainerProvision.queryScript(MemorySql.purgeWorkspace(workspaceId), true), 60_000L)
        }
        if (result.exitCode != 0) {
            RioluLogger.w("AgentToolHost", "清理工作区记忆失败：${result.output.take(300)}")
        }
    }

    /** 删除单个对话的对话级记忆，工作区级与全局级保持不变 */
    suspend fun purgeConversationMemories(conversationId: String, workspaceId: String) {
        if (conversationId.isBlank() || workspaceId.isBlank()) return
        if (!linux.isReady() || !linux.isProvisioned()) return
        val result = memoryDbMutex.withLock {
            linux.runUnprivileged(
                ContainerProvision.queryScript(MemorySql.purgeConversation(conversationId, workspaceId), true),
                60_000L,
            )
        }
        if (result.exitCode != 0) {
            RioluLogger.w("AgentToolHost", "清理对话级记忆失败：${result.output.take(300)}")
        }
    }

    /** 读取当前对话的对话级记忆，供对话结束/删除前提炼提升 */
    suspend fun conversationMemoriesForRefinement(conversationId: String, workspaceId: String): List<MemoryRecord> {
        if (conversationId.isBlank() || workspaceId.isBlank()) return emptyList()
        if (!linux.isReady() || !linux.isProvisioned()) return emptyList()
        val result = memoryDbMutex.withLock {
            linux.runUnprivileged(
                ContainerProvision.queryScript(MemorySql.conversationMemories(conversationId, workspaceId), true),
                60_000L,
            )
        }
        if (result.exitCode != 0) {
            RioluLogger.w("AgentToolHost", "读取对话级记忆失败：${result.output.take(300)}")
            return emptyList()
        }
        return result.output.lines().mapNotNull { line ->
            val parts = line.trim().split('\t', limit = 4)
            if (parts.size < 4) return@mapNotNull null
            val recordId = parts[0].toLongOrNull() ?: return@mapNotNull null
            MemoryRecord(
                id = recordId,
                content = parts[3],
                vectorScore = 0.0,
                kind = parts[1].ifBlank { "fact" },
                importance = parts[2].toDoubleOrNull() ?: 0.5,
                scope = MemoryScope.CONVERSATION.wire,
                scopeKey = conversationId,
                parentWorkspaceId = workspaceId,
            )
        }
    }

    override suspend fun webSearch(
        query: String,
        engine: String,
        limit: Int,
        site: String,
        fetchTop: Int,
        timeRange: String,
    ): ToolOutcome = webSearchHost.webSearch(query, engine, limit, site, fetchTop, timeRange)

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

        val kind = FileKindDetector.kindOf(cleaned, null)
        if (kind != FileKind.HTML) {
            return ToolOutcome(
                "目标是${kindLabel(kind)}，不是可直接解析的网页；请先用 download_file 保存到工作区，" +
                    "再走 attachment_extract / read_file 等既有文档提取链路读取，不要在 fetch 内重写解析。",
                true,
            )
        }

        val html = try {
            fetchPublicTextRetry(cleaned, mapOf("User-Agent" to mobileUserAgent, "Accept" to "text/html,application/xhtml+xml"))
        } catch (error: Throwable) {
            error.rethrowIfCancellation()
            val status = Regex("HTTP\\s+(\\d+)").find(error.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            val classified = FetchErrorClassifier.classify(status, error.message)
            return ToolOutcome("网页抓取失败：" + FetchErrorClassifier.describe(classified) +
                "（" + (error.message ?: "未知原因") + "）", true)
        }
        if (html.indexOf('\u0000') >= 0) {
            return ToolOutcome("目标地址返回的内容不是可读文本网页，无法提取正文。", true)
        }
        val page = WebPageParser.parse(html, cleaned)
        val readable = page.text
        if (readable.isBlank()) {
            if (FetchErrorClassifier.looksLikeJsRender(html, readable)) {
                return ToolOutcome(FetchErrorClassifier.describe(FetchError.JS_RENDER), true)
            }
            return ToolOutcome("网页没有提取到可读正文（可能需要登录、由脚本动态渲染或禁止抓取）。", true)
        }
        val focus = query.replace(Regex("\\s+"), " ").trim()
        if (focus.isNotEmpty()) {
            val excerpt = WebPageExtractor.extract(html, focus, maxPassages = 3, maxChars = limit)
            if (excerpt.isNotBlank()) {
                return ToolOutcome(
                    buildPageHeader(cleaned, page, readable.length) +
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
            append(buildPageHeader(cleaned, page, readable.length))
            append("\n正文位置：").append(start).append("-").append(end).append(" / ").append(readable.length).append(" 字符")
            if (remaining > 0) append("（还有 ").append(remaining).append(" 字符，继续读取请传 offset=").append(end).append("）")
        }
        return ToolOutcome(header + "\n\n" + chunk)
    }

    private fun buildPageHeader(url: String, page: FetchedPage, totalChars: Int): String = buildString {
        append("网页：").append(url)
        if (page.title.isNotBlank()) append("\n标题：").append(page.title)
        if (page.author.isNotBlank()) append("\n作者：").append(page.author)
        if (page.published.isNotBlank()) append("\n发布时间：").append(page.published)
        if (page.site.isNotBlank()) append("\n站点：").append(page.site)
        if (page.canonicalUrl.isNotBlank()) append("\n规范地址：").append(page.canonicalUrl)
        if (page.headings.isNotEmpty()) append("\n标题层级：").append(page.headings.size).append(" 段")
        if (page.links.isNotEmpty()) append("\n正文链接：").append(page.links.size).append(" 条")
        append("\n正文共 ").append(totalChars).append(" 字符")
    }

    private fun kindLabel(kind: FileKind): String = when (kind) {
        FileKind.PDF -> "PDF 文档"
        FileKind.OFFICE -> "Office 文档"
        FileKind.CSV -> "CSV 表格"
        FileKind.MARKDOWN -> "Markdown 文件"
        FileKind.CODE -> "代码文件"
        FileKind.ARCHIVE -> "压缩包"
        FileKind.IMAGE -> "图片"
        FileKind.HTML -> "网页"
        FileKind.OTHER -> "其他类型文件"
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
                            "需要对比差异用 diff_file，回滚用 checkpoint(action=restore, id=${created.id})。",
                    )
                }
            }

            "list" -> listCheckpoints()

            "restore" -> restoreCheckpoint(id)

            else -> ToolOutcome("action 只能是 create、list、restore；对比差异请用 diff_file。", true)
        }
    }

    private suspend fun createCheckpointSnapshot(note: String): Pair<CreatedCheckpoint?, String?> {
        val created = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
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

    override suspend fun scratchTool(action: String, memory: ScratchMemory): ToolOutcome = withContext(Dispatchers.IO) {
        val workspaceId = currentWorkspaceId()
        val taskId = currentTaskId()
        val workDir = linux.workDir(workspaceId)
        val path = ScratchWorkspace.containerPath(taskId)
        try {
            when (action.trim().lowercase(Locale.ROOT)) {
                "status" -> {
                    val dir = ScratchWorkspace.ensureTask(workDir, taskId)
                    val stats = ScratchWorkspace.stats(dir)
                    val saved = ScratchWorkspace.readMemory(workDir, taskId)
                    val builder = StringBuilder()
                    builder.append("临时目录：").append(path).append("（不进入项目文件统计和检查点）\n")
                    builder.append("当前占用：").append(stats.files).append(" 个文件，")
                        .append(formatByteSize(stats.bytes)).append('\n')
                    builder.append("目录结构：scripts/ 测试脚本、screenshots/ 临时截图、logs/ 临时日志、memory.md、memory.json\n")
                    builder.append("临时记忆：\n")
                    if (saved == null) {
                        builder.append("尚未记录。多步骤任务可用 task_memory(action=write) 保存目标、已验证结论、下一步和产物。\n")
                    } else {
                        builder.append(ScratchWorkspace.formatSummary(saved)).append('\n')
                    }
                    builder.append("清理当前任务临时目录用 scratch(action=clear)，需要用户审批；清理前先把要交付的文件复制到工作区正式目录。")
                    ToolOutcome(builder.toString().take(outputLimit))
                }

                "read_memory" -> {
                    val saved = ScratchWorkspace.readMemory(workDir, taskId)
                    if (saved == null) {
                        ToolOutcome("临时记忆尚未记录。多步骤任务可用 task_memory(action=write, goal=...) 保存目标、已验证结论、下一步和产物。")
                    } else {
                        ToolOutcome(
                            "临时记忆（memory.md / memory.json）：\n" +
                                ScratchWorkspace.formatSummary(saved) +
                                "\n临时目录：" + path,
                        )
                    }
                }

                "write_memory" -> {
                    val existing = ScratchWorkspace.readMemory(workDir, taskId)
                    val now = System.currentTimeMillis()
                    val merged = ScratchWorkspace.normalizeMemory(
                        goal = memory.goal.ifBlank { existing?.goal.orEmpty() },
                        status = memory.status.ifBlank { existing?.status ?: ScratchMemory.STATUS_IN_PROGRESS },
                        notes = memory.notes.ifBlank { existing?.notes.orEmpty() },
                        facts = memory.facts.ifEmpty { existing?.facts.orEmpty() },
                        next = memory.next.ifEmpty { existing?.next.orEmpty() },
                        artifacts = memory.artifacts.ifEmpty { existing?.artifacts.orEmpty() },
                        updatedAt = now,
                    )
                    val saved = ScratchWorkspace.writeMemory(workDir, taskId, merged)
                    ToolOutcome(
                        "临时记忆已更新（memory.md / memory.json）：\n" +
                            ScratchWorkspace.formatSummary(saved) +
                            "\n临时目录：" + path,
                    )
                }

                "clear" -> {
                    val result = ScratchWorkspace.clearTask(workDir, taskId)
                    if (!result.existed) {
                        ToolOutcome("当前任务临时目录已经是空的，无需清理。")
                    } else {
                        ToolOutcome(
                            "已清理当前任务临时目录 " + path + "：删除 " + result.removedFiles +
                                " 个文件，释放 " + formatByteSize(result.freedBytes) +
                                "。目录会在后续需要时重新创建；需要交付的产物请确认已经复制到工作区正式目录。",
                        )
                    }
                }

                else -> ToolOutcome("action 只能是 status、read_memory、write_memory 或 clear。", true)
            }
        } catch (error: Throwable) {
            error.rethrowIfCancellation()
            ToolOutcome("临时目录操作失败：" + (error.message ?: "未知原因"), true)
        }
    }

    override suspend fun workspaceStatus(): ToolOutcome {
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

        val scratchWorkDir = linux.workDir(currentWorkspaceId())
        val scratchTaskId = currentTaskId()
        val scratchStats = ScratchWorkspace.stats(ScratchWorkspace.taskDir(scratchWorkDir, scratchTaskId))
        builder.append("当前任务临时目录：").append(ScratchWorkspace.containerPath(scratchTaskId))
            .append("（").append(scratchStats.files).append(" 个文件，")
            .append(formatByteSize(scratchStats.bytes)).append("）\n")

        val memory = memoryTool("status", "", "", -1L, 5, "", 0.0)
        builder.append("长期记忆：").append(memory.output.trim().take(400)).append('\n')
        builder.append("查看具体记忆用 memory_search(action=search, query=...)；对比差异用 diff_file，回滚用 checkpoint(action=restore)。")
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
        val otherRaw = other.trim()
        val checkpointRaw = checkpoint.trim()
        if (otherRaw.isNotEmpty() && checkpointRaw.isNotEmpty()) {
            return ToolOutcome("other 和 checkpoint 只能选一个。", true)
        }
        val wholeWorkspace = cleaned.isEmpty() || cleaned == "." || cleaned == "./" ||
            cleaned == "/" || cleaned == ContainerFiles.HOME
        if (wholeWorkspace) {
            if (otherRaw.isNotEmpty()) return ToolOutcome("对比整个工作区时不能传 other。", true)
            val key = checkpointRaw.ifEmpty {
                latestCheckpoint()?.id
                    ?: return ToolOutcome("还没有检查点，无法对比工作区差异。需要保护现场时先调用 checkpoint(action=create)。", true)
            }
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
            return if (diffText.isEmpty()) {
                ToolOutcome("当前工作目录与检查点 $key 完全一致。")
            } else {
                ToolOutcome("检查点 $key 与当前工作目录的差异（快照 → 当前）：\n" + diffText.take(outputLimit))
            }
        }
        return diffSingleFile(cleaned, otherRaw, checkpointRaw, context, offset, maxLines)
    }

    private suspend fun diffSingleFile(
        cleaned: String,
        otherRaw: String,
        checkpointRaw: String,
        context: Int,
        offset: Int,
        maxLines: Int,
    ): ToolOutcome {
        val newGuest = ContainerFiles.resolveWorkPath(cleaned)
            ?: return ToolOutcome("路径不合法：$cleaned。请传工作区内的相对路径（相对 /root）。", true)
        if (newGuest == ContainerFiles.HOME) return ToolOutcome("diff_file 只比较单个文件，不能比较整个 /root。", true)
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
                if (index < total - 1 && SearchFailureClassifier.isRetryable(error.message)) {
                    delay(700L * (index + 1))
                } else {
                    throw error
                }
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
            val addresses = resolvePublicAddresses(current)
            val (response, error) = containerHttpOnce(current.toString(), currentMethod, currentBody, headers, addresses)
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
                val detail = summarizeHttpErrorBody(response.body)
                val suffix = if (detail.isBlank()) "" else "：" + detail
                throw IllegalStateException("HTTP " + response.status + suffix)
            } else {
                return response.body
            }
        }
    }

    /** 从失败响应里提炼一段可读错误说明，保留上游给出的限流/风控原文便于归因 */
    private fun summarizeHttpErrorBody(body: String): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return ""
        val fromJson = runCatching {
            val root = org.json.JSONObject(trimmed)
            val error = root.optJSONObject("error")
            error?.optString("message")?.trim()?.takeIf { it.isNotEmpty() }
                ?: root.optString("message").trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
        val source = fromJson?.ifBlank { trimmed } ?: trimmed
        return source
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(240)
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

    private fun sqlLiteral(value: String): String = "'" + value.replace("'", "''") + "'"

    /** 把过长的工具输出写入当前任务的临时目录 logs/，返回宿主文件；失败时返回 null 不影响原结果 */
    private suspend fun spillToolOutput(kind: String, content: String): File? = withContext(Dispatchers.IO) {
        runCatching {
            val workspaceId = currentWorkspaceId()
            val taskId = currentTaskId()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
            val file = ScratchWorkspace.writeScratchLog(
                workDir = linux.workDir(workspaceId),
                taskId = taskId,
                fileName = "$kind-$stamp.log",
                content = content,
            )
            RioluLogger.i("AgentToolHost", "工具输出过长已落盘：${file.absolutePath}")
            file
        }.getOrNull()
    }

    private suspend fun scratchContainerLogPath(file: File): String {
        val taskId = currentTaskId()
        return ScratchWorkspace.containerPath(taskId) + "/" + ScratchWorkspace.LOGS_DIR + "/" + file.name
    }

    /** 给过长工具输出加上明确的截断提示与恢复建议，避免静默截断让模型误以为拿到了完整内容 */
    private fun clipToolBody(
        body: String,
        limit: Int,
        captureTruncated: Boolean = false,
        hint: String = "",
    ): String {
        val safeLimit = limit.coerceAtLeast(256)
        val rawLength = body.length
        if (!captureTruncated && rawLength <= safeLimit) return body
        val cut = body.take(safeLimit).trimEnd()
        val reason = if (captureTruncated) {
            "输出超过容器捕获上限（64KB），仅返回前 $safeLimit 字符"
        } else {
            "原始约 $rawLength 字符，仅返回前 $safeLimit 字符"
        }
        return buildString {
            append(cut)
            append("\n\n…（输出已截断：").append(reason)
            if (hint.isNotBlank()) append("；").append(hint)
            append("）")
        }
    }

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
    }
}
