package com.riolu.vpn.core.agent

import com.riolu.vpn.core.agent.text.TextNormalizer
import com.riolu.vpn.core.agent.multimodal.EncodedMedia
import com.riolu.vpn.core.agent.multimodal.PixelRect
import com.riolu.vpn.core.agent.multimodal.SlicePlan
import com.riolu.vpn.core.agent.video.VideoFramePlan
import com.riolu.vpn.core.model.AiToolSpec
import com.riolu.vpn.core.model.ChatOpKind
import org.json.JSONArray
import org.json.JSONObject

/**
 * 工具执行的结果：输出文本、这次执行是不是失败了，以及需要直接送进多模态模型上下文的图片。
 *
 * [media] 只在当前回答的工具往返里随请求发送，不写入消息库；工具文本仍负责给出切片 id、坐标等可追溯信息。
 */
data class ToolOutcome(
    val output: String,
    val isError: Boolean = false,
    val media: List<EncodedMedia> = emptyList(),
)

/**
 * 一个可被模型调用的工具。
 *
 * [needsApproval] 为真时，模型点了这个工具也要先问过用户；
 * 执行入口拿到的是已经解析好的参数对象。
 */
data class AgentTool(
    val spec: AiToolSpec,
    val kind: ChatOpKind = ChatOpKind.Tool,
    val needsApproval: Boolean = false,
    /** 按参数动态判断是否需要用户确认；为空时沿用 [needsApproval] */
    val approvalCheck: ((JSONObject) -> Boolean)? = null,
    val run: suspend (JSONObject) -> ToolOutcome,
) {
    /** 这次调用是否需要先经过用户确认 */
    fun requiresApproval(args: JSONObject): Boolean = approvalCheck?.invoke(args) ?: needsApproval
}

/**
 * 工具执行需要的宿主能力。
 *
 * 抽成接口是为了让工具本身与「在哪执行」解耦：
 * 本地 Linux 环境、云端容器、测试替身都能提供同一组能力。
 */
interface ToolHost {
    /** 列出容器内可用的命令与工具 */
    suspend fun listContainerTools(): ToolOutcome

    /** 在 Linux 环境里跑一条命令 */
    suspend fun runShell(command: String): ToolOutcome

    /** 在容器内读取文件：相对路径限定在 /root，也允许读取沙箱系统绝对路径；按行分页 */
    suspend fun readFile(path: String, offset: Int = 1, limit: Int = 200): ToolOutcome

    /** 读取 Office/OpenDocument/PDF 的归一化正文并按行分页；path 与 id 二选一，行号 1 起始 */
    suspend fun documentExtract(path: String, id: String, file: String, format: String, offset: Int, limit: Int): ToolOutcome

    /** 在容器内写入工作目录里的文件；append 为真时追加而不是覆盖 */
    suspend fun writeFile(path: String, content: String, append: Boolean = false): ToolOutcome

    /** 在容器内对文本文件做精确替换编辑 */
    suspend fun editFile(path: String, oldText: String, newText: String, replaceAll: Boolean = false): ToolOutcome

    /** 在容器内列出目录内容；recursive 为真时按深度递归并限制条数 */
    suspend fun listDir(path: String, recursive: Boolean = false, maxDepth: Int = 1, limit: Int = 200): ToolOutcome

    /** 在容器内创建目录（可一次创建多级） */
    suspend fun makeDir(path: String): ToolOutcome

    /** 在容器内复制文件或目录 */
    suspend fun copyPath(source: String, destination: String, recursive: Boolean): ToolOutcome

    /** 在容器内移动或重命名文件、目录 */
    suspend fun movePath(source: String, destination: String): ToolOutcome

    /** 在容器内删除文件或目录 */
    suspend fun deletePath(path: String, recursive: Boolean): ToolOutcome

    /** 在容器内按关键字或正则搜索文件内容 */
    suspend fun searchFiles(
        pattern: String,
        path: String,
        glob: String,
        regex: Boolean,
        ignoreCase: Boolean,
        includeHidden: Boolean,
        maxResults: Int,
    ): ToolOutcome

    /** 在容器内按 glob 查找文件或目录，按修改时间从新到旧返回 */
    suspend fun findFiles(
        pattern: String,
        path: String,
        type: String,
        maxDepth: Int,
        includeHidden: Boolean,
        maxResults: Int,
    ): ToolOutcome

    /** 在容器内查看路径类型、大小、权限、修改时间与软链接目标 */
    suspend fun statPath(path: String): ToolOutcome

    /** 在容器内解析并应用多文件补丁 */
    suspend fun applyPatch(patch: String): ToolOutcome

    /** 在容器内修改文件或目录权限 */
    suspend fun chmodPath(path: String, mode: String, recursive: Boolean = false): ToolOutcome

    /** 在容器内下载 URL 到工作目录文件 */
    suspend fun downloadFile(url: String, path: String, overwrite: Boolean = false): ToolOutcome

    /** 在容器内发一次 HTTP 请求 */
    suspend fun httpRequest(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): ToolOutcome

    /** 在容器里查询或安装 Alpine 软件包 */
    suspend fun apkTool(action: String, packages: String): ToolOutcome

    /** 读写容器内 PostgreSQL 向量记忆库，scope 区分全局 / 工作区 / 对话三级 */
    suspend fun memoryTool(
        action: String,
        content: String,
        query: String,
        id: Long,
        limit: Int,
        kind: String,
        minScore: Double,
        scope: String = "",
    ): ToolOutcome

    /** 一次数据库会话内批量写入记忆审计结果，自动去重合并 */
    suspend fun memoryStoreBatch(drafts: List<MemoryDraft>): ToolOutcome

    /** 只读查询记忆库系统目录：表结构、字段、索引、向量维度与扩展版本，不接受任意 SQL */
    suspend fun memorySchemaTool(): ToolOutcome

    /** 列出当前会话收件箱内的附件及其处理状态 */
    suspend fun attachmentList(): ToolOutcome

    /** 查看单个附件的元信息、产物路径与能力说明 */
    suspend fun attachmentInspect(id: String): ToolOutcome

    /** 为单个附件生成模型友好的产物（文本副本、图像尺寸、压缩包清单等） */
    suspend fun attachmentExtract(id: String): ToolOutcome

    /** 把收件箱附件复制导入到当前工作区；覆盖与可执行内容需用户确认 */
    suspend fun attachmentImport(id: String, targetPath: String): ToolOutcome

    /** 按行段读取文本/代码附件的归一化副本；不读取二进制内容 */
    suspend fun attachmentRead(id: String, startLine: Int, endLine: Int): ToolOutcome

    /** 长图分页切片或 ROI 裁剪；坐标均为源图像素，产物留在附件缓存，本页切片图像通过 [ToolOutcome.media] 进入下一轮多模态请求 */
    suspend fun imageSlice(
        id: String,
        region: PixelRect?,
        blockHeight: Int,
        overlapY: Int,
        cursor: Int = 0,
        limit: Int = 0,
    ): ToolOutcome

    /** 视频抽帧：按固定时间间隔均匀抽帧并缩放为 JPEG，帧图像通过 [ToolOutcome.media] 进入下一轮多模态请求 */
    suspend fun videoFrames(
        id: String,
        intervalSeconds: Int,
        startSeconds: Int,
        endSeconds: Int,
        cursor: Int = 0,
        limit: Int = 0,
    ): ToolOutcome

    /** 用内置搜索引擎检索网页，支持域名限制、时间范围与可选正文摘录 */
    suspend fun webSearch(
        query: String,
        engine: String,
        limit: Int,
        site: String = "",
        fetchTop: Int = 0,
        timeRange: String = "",
    ): ToolOutcome

    /** 抓取单个网页并提取可读正文，可按查询选片段并分段续读 */
    suspend fun webFetch(url: String, query: String, offset: Int, maxChars: Int): ToolOutcome

    /** 管理容器内后台任务：启动、查看状态、增量读取日志、停止与列出 */
    suspend fun jobTool(
        action: String,
        command: String,
        id: String,
        offset: Long,
        lines: Int,
    ): ToolOutcome

    /** 工作目录检查点：创建快照、列出、对比与恢复 */
    suspend fun checkpointTool(action: String, id: String, note: String): ToolOutcome

    /** 任务清单：读取或整表写入持久化清单 */
    suspend fun todoTool(action: String, items: List<TodoItem>, explanation: String): ToolOutcome

    /** 工作区：查看工作区文件概况、任务清单、最近检查点与记忆库状态 */
    suspend fun workspaceStatus(): ToolOutcome

    /** 当前任务的专属临时目录：查看状态、写入临时记忆或经审批清理 */
    suspend fun scratchTool(action: String, memory: ScratchMemory = ScratchMemory()): ToolOutcome

    /** 从工作区内的 JSON/HTML 文件提取少量结构化数据，避免打印大段内嵌脚本 */
    suspend fun extractDataTool(
        path: String,
        action: String,
        key: String,
        script: String,
        offset: Int,
        limit: Int,
    ): ToolOutcome

    /** 文件差异：对比检查点快照与当前文件，或对比两个当前文件 */
    suspend fun diffFile(
        path: String,
        other: String,
        checkpoint: String,
        context: Int,
        offset: Int,
        maxLines: Int,
    ): ToolOutcome
}

/**
 * 内置工具清单。
 *
 * 所有涉及容器资源的操作（文件、命令、网络请求、软件包、记忆库、网页搜索）
 * 都在本地 Linux 容器内执行，不落到应用宿主侧。
 * 跑命令、写文件、编辑/补丁修改、创建/复制/移动/删除路径、改权限、下载、发请求、安装软件包和破坏性记忆操作前必须让用户点头；
 * 查看工具列表、读取文件、列出目录、内容/文件名搜索、路径信息、搜索软件包、回忆记忆和网页搜索不改动状态，直接执行。
 */
object AgentTools {

    fun registry(host: ToolHost): List<AgentTool> = listOf(
        listTools(host),
        shell(host),
        readFile(host),
        extractData(host),
        writeFile(host),
        editFile(host),
        applyPatch(host),
        listDir(host),
        makeDir(host),
        copyPath(host),
        movePath(host),
        deletePath(host),
        searchFiles(host),
        findFiles(host),
        statPath(host),
        chmodPath(host),
        downloadFile(host),
        http(host),
        apkTool(host),
        memorySearch(host),
        memorySave(host),
        memoryReview(host),
        memorySchema(host),
        attachmentList(host),
        attachmentInspect(host),
        attachmentExtract(host),
        attachmentRead(host),
        documentExtract(host),
        attachmentImport(host),
        imageSliceTool(host),
        videoFramesTool(host),
        webSearch(host),
        webFetch(host),
        job(host),
        checkpoint(host),
        todo(host),
        scratch(host),
        taskMemory(host),
        workspaceStatus(host),
        diffFile(host),
        askUser(host),
        contextCompress(),
    )

    private fun listTools(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "list_tools",
            title = "查看容器工具",
            description = "查看当前 Linux 容器里装了哪些可执行命令，不需要参数。" +
                "只在确实需要挑选容器命令时调用一次；同一会话内结果不会变化，不要重复调用，也不要每轮任务前都先调用它。" +
                "普通任务可直接开始；只想知道某个命令是否存在，在 shell 里执行 command -v 名称即可。",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()),
        ),
        run = { host.listContainerTools() },
    )

    private fun shell(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "shell",
            title = "运行命令",
            description = "在容器内执行一条 shell 命令，返回标准输出与退出码。" +
                "单次最多返回约 8000 字符，超出会标记「输出已截断」并只保留前段；" +
                "下载大页面或生成大段 JSON/日志时不要直接打印到 stdout，请用 -o 或 > 重定向到临时目录 logs/ 下的文件，" +
                "再用 extract_data、search_files、grep、python3 提取少量字段或 read_file 分页读取。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject().put(
                        "command",
                        JSONObject().put("type", "string").put("description", "要执行的命令，例如 ls -la /"),
                    ),
                )
                .put("required", JSONArray().put("command")),
        ),
        needsApproval = true,
        run = { args -> host.runShell(args.optString("command")) },
    )

    private fun readFile(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "read_file",
            title = "读取文件",
            description = "在容器内按行分页读取文本文件，返回带行号的内容、总行数和下一次读取的 offset。" +
                "工作目录内的文件传相对路径（如 note.txt，对应容器 /root/note.txt）；" +
                "沙箱系统文件传容器内绝对路径（如 /etc/os-release、/etc/alpine-release）。" +
                "长文件不要一次读完：先读前 200 行，再按返回的提示用 offset 继续；二进制文件会被拒绝。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "path",
                            JSONObject().put("type", "string")
                                .put("description", "工作目录内的相对路径，或沙箱内的绝对路径"),
                        )
                        .put(
                            "offset",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，从第几行开始读取（从 1 开始计数），默认 1"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，本次最多读取多少行，默认 200，范围 1-500"),
                        ),
                )
                .put("required", JSONArray().put("path")),
        ),
        run = { args ->
            host.readFile(
                path = args.optString("path"),
                offset = args.optInt("offset", 1),
                limit = args.optInt("limit", 200),
            )
        },
    )

    private fun extractData(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "extract_data",
            title = "提取网页数据",
            description = "从工作区里的 JSON 或 HTML 文件中提取少量结构化数据，避免把几 MB 的 JSON、HTML 或内嵌脚本直接打印到 shell 导致输出截断。" +
                "大页面先用 download_file 或 shell 的 curl -o 保存到临时目录（例如 .riolu/scratch/<任务>/logs/page.html）。" +
                "action=summary 查看 JSON 结构或 HTML 内嵌脚本列表（识别 RENDER_DATA、__INIT_PROPS__、__NEXT_DATA__ 等）；" +
                "action=json_get 用点号路径 key 读取 JSON 字段（例如 data.items.0.title）；" +
                "action=html_get 用 script 指定脚本 id 或标记（例如 RENDER_DATA），可选 key 深入字段；" +
                "offset/limit 用于数组分页和控制返回字符数（默认 4000，最大 8000）。只读操作，返回内容有硬上限。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put("enum", JSONArray().put("summary").put("json_get").put("html_get"))
                                .put("description", "summary 查看结构；json_get 读取 JSON 字段；html_get 提取 HTML 内嵌脚本中的 JSON 字段"),
                        )
                        .put(
                            "path",
                            JSONObject().put("type", "string")
                                .put("description", "工作区内的文件路径（相对 /root），例如 .riolu/scratch/<任务>/logs/page.html"),
                        )
                        .put(
                            "key",
                            JSONObject().put("type", "string")
                                .put("description", "可选，按点号路径读取字段，例如 data.items.0.title；数组下标也可写成 items[0]"),
                        )
                        .put(
                            "script",
                            JSONObject().put("type", "string")
                                .put("description", "可选，action=html_get 时要读取的脚本 id 或标记，例如 RENDER_DATA、__INIT_PROPS__、__NEXT_DATA__；省略则选最大的脚本"),
                        )
                        .put(
                            "offset",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，数组读取起始下标，默认 0"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，最多返回多少字符，默认 4000，范围 400-8000"),
                        ),
                )
                .put("required", JSONArray().put("path").put("action")),
        ),
        run = { args ->
            host.extractDataTool(
                path = args.optString("path").trim(),
                action = args.optString("action").trim().lowercase().ifEmpty { "summary" },
                key = args.optString("key").trim(),
                script = args.optString("script").trim(),
                offset = args.optInt("offset", 0),
                limit = args.optInt("limit", StructuredDataInspector.DEFAULT_OUTPUT_CHARS),
            )
        },
    )

    private fun writeFile(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "write_file",
            title = "写入文件",
            description = "在容器内把文本写进工作目录里的一个文件，存在则覆盖；append=true 时追加到文件末尾。只改文件中的一小段时优先用 edit_file，避免整篇重写。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "path",
                            JSONObject().put("type", "string").put("description", "相对容器 /root 的路径，或 /root/ 下的绝对路径"),
                        )
                        .put(
                            "content",
                            JSONObject().put("type", "string").put("description", "要写入的文本"),
                        )
                        .put(
                            "append",
                            JSONObject().put("type", "boolean").put("description", "可选，true 时追加到文件末尾，默认 false 覆盖写入"),
                        ),
                )
                .put("required", JSONArray().put("path").put("content")),
        ),
        needsApproval = true,
        run = { args -> host.writeFile(args.optString("path"), args.optString("content"), args.optBoolean("append", false)) },
    )


    private fun editFile(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "edit_file",
            title = "编辑文件",
            description = "在容器内对文本文件做精确替换：把文件中完全匹配的 old_text 换成 new_text。" +
                "默认要求 old_text 只出现一次；需要替换所有出现位置时把 replace_all 设为 true。" +
                "修改前先 read_file 确认原文，old_text 要包含足够上下文，保留缩进和换行；只适合 32KB 以内的文本文件。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "path",
                            JSONObject().put("type", "string").put("description", "要编辑的文件路径，相对容器 /root 或 /root/ 下的绝对路径"),
                        )
                        .put(
                            "old_text",
                            JSONObject().put("type", "string").put("description", "要被替换的原文，必须与文件内容完全一致"),
                        )
                        .put(
                            "new_text",
                            JSONObject().put("type", "string").put("description", "替换后的新文本；传空字符串表示删除 old_text"),
                        )
                        .put(
                            "replace_all",
                            JSONObject().put("type", "boolean").put("description", "可选，true 时替换全部匹配位置，默认 false 只允许唯一匹配"),
                        ),
                )
                .put("required", JSONArray().put("path").put("old_text").put("new_text")),
        ),
        needsApproval = true,
        run = { args ->
            host.editFile(
                path = args.optString("path"),
                oldText = args.optString("old_text"),
                newText = args.optString("new_text"),
                replaceAll = args.optBoolean("replace_all", false),
            )
        },
    )

    private fun listDir(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "list_dir",
            title = "查看目录",
            description = "在容器内列出目录里的文件和子目录。默认只看当前一层（含权限、大小、修改时间）；" +
                "recursive=true 时按 max_depth 递归列出并限制返回条数，递归会跳过隐藏目录与 .git、node_modules。" +
                "path 留空表示容器工作目录 /root。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "path",
                            JSONObject().put("type", "string")
                                .put("description", "相对 /root 的目录路径，或 /root/ 下的绝对路径；留空表示 /root"),
                        )
                        .put(
                            "recursive",
                            JSONObject().put("type", "boolean")
                                .put("description", "可选，true 时递归列出子目录，默认 false"),
                        )
                        .put(
                            "max_depth",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，递归深度，默认 2，范围 1-20"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，递归时最多返回多少项，默认 200，范围 1-1000"),
                        ),
                ),
        ),
        run = { args ->
            host.listDir(
                path = args.optString("path").ifBlank { "." },
                recursive = args.optBoolean("recursive", false),
                maxDepth = args.optInt("max_depth", 2),
                limit = args.optInt("limit", 200),
            )
        },
    )

    private fun makeDir(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "make_dir",
            title = "创建文件夹",
            description = "在容器内创建文件夹，可一次创建多级目录；已存在时不会报错。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject().put(
                        "path",
                        JSONObject().put("type", "string")
                            .put("description", "要创建的目录路径，相对 /root 或 /root/ 下的绝对路径"),
                    ),
                )
                .put("required", JSONArray().put("path")),
        ),
        needsApproval = true,
        run = { args -> host.makeDir(args.optString("path")) },
    )

    private fun copyPath(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "copy_path",
            title = "复制文件或文件夹",
            description = "在容器内复制文件或文件夹。复制目录时必须把 recursive 设为 true。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("source", JSONObject().put("type", "string").put("description", "源路径，相对 /root 或 /root/ 下的绝对路径"))
                        .put("destination", JSONObject().put("type", "string").put("description", "目标路径，相对 /root 或 /root/ 下的绝对路径"))
                        .put("recursive", JSONObject().put("type", "boolean").put("description", "可选，复制目录时设为 true，默认 false")),
                )
                .put("required", JSONArray().put("source").put("destination")),
        ),
        needsApproval = true,
        run = { args ->
            host.copyPath(
                source = args.optString("source"),
                destination = args.optString("destination"),
                recursive = args.optBoolean("recursive", false),
            )
        },
    )

    private fun movePath(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "move_path",
            title = "移动或重命名",
            description = "在容器内移动或重命名文件、文件夹；把文件移到同一目录下的新名字就是重命名。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("source", JSONObject().put("type", "string").put("description", "源路径，相对 /root 或 /root/ 下的绝对路径"))
                        .put("destination", JSONObject().put("type", "string").put("description", "目标路径，相对 /root 或 /root/ 下的绝对路径")),
                )
                .put("required", JSONArray().put("source").put("destination")),
        ),
        needsApproval = true,
        run = { args -> host.movePath(args.optString("source"), args.optString("destination")) },
    )

    private fun deletePath(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "delete_path",
            title = "删除文件或文件夹",
            description = "在容器内删除文件或文件夹。删除非空目录时必须把 recursive 设为 true；不能删除 /root 本身。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("path", JSONObject().put("type", "string").put("description", "要删除的路径，相对 /root 或 /root/ 下的绝对路径"))
                        .put("recursive", JSONObject().put("type", "boolean").put("description", "可选，删除非空目录时设为 true，默认 false")),
                )
                .put("required", JSONArray().put("path")),
        ),
        needsApproval = true,
        run = { args -> host.deletePath(args.optString("path"), args.optBoolean("recursive", false)) },
    )

    private fun applyPatch(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "apply_patch",
            title = "应用补丁",
            description = "在容器内一次应用多文件补丁，修改前会先整体校验，校验通过才写入。" +
                "补丁格式：以 *** Begin Patch 开头、*** End Patch 结尾，中间可包含 " +
                "*** Add File: 路径（内容行以 + 开头）、*** Delete File: 路径、" +
                "*** Update File: 路径（可选 *** Move to: 新路径，下面用 @@ 分块，" +
                "空格开头是上下文行、- 开头是删除行、+ 开头是新增行）。" +
                "适合一次改多处或跨文件修改；单个文件不超过 128KB，小改动仍可用 edit_file。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject().put(
                        "patch",
                        JSONObject().put("type", "string")
                            .put("description", "完整的补丁文本，必须包含 *** Begin Patch 与 *** End Patch"),
                    ),
                )
                .put("required", JSONArray().put("patch")),
        ),
        needsApproval = true,
        run = { args -> host.applyPatch(args.optString("patch")) },
    )

    private fun searchFiles(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "search_files",
            title = "搜索文件内容",
            description = "在容器内的文件内容里搜索关键字或正则表达式，返回“文件:行号:内容”，比逐个 read_file 快得多。" +
                "默认按固定文本、忽略大小写搜索；regex=true 时按扩展正则搜索。可用 glob 限定文件（如 *.kt、**/*.json），" +
                "默认跳过隐藏文件和 .git、node_modules 目录；只读操作，不需要审批。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "pattern",
                            JSONObject().put("type", "string")
                                .put("description", "要搜索的文本或正则表达式，2000 字符以内，不能包含换行"),
                        )
                        .put(
                            "path",
                            JSONObject().put("type", "string")
                                .put("description", "可选，搜索起始目录，相对 /root 或 /root/ 下的绝对路径，默认 /root"),
                        )
                        .put(
                            "glob",
                            JSONObject().put("type", "string")
                                .put("description", "可选，只搜索匹配的文件，如 *.kt、*.{json,yaml}、src/**/*.ts"),
                        )
                        .put(
                            "regex",
                            JSONObject().put("type", "boolean")
                                .put("description", "可选，true 时把 pattern 当扩展正则，默认 false 按固定文本搜索"),
                        )
                        .put(
                            "ignore_case",
                            JSONObject().put("type", "boolean")
                                .put("description", "可选，是否忽略大小写，默认 true"),
                        )
                        .put(
                            "include_hidden",
                            JSONObject().put("type", "boolean")
                                .put("description", "可选，是否搜索隐藏文件，默认 false"),
                        )
                        .put(
                            "max_results",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，最多返回多少条匹配，默认 80，范围 1-200"),
                        ),
                )
                .put("required", JSONArray().put("pattern")),
        ),
        run = { args ->
            host.searchFiles(
                pattern = args.optString("pattern"),
                path = args.optString("path").ifBlank { "." },
                glob = args.optString("glob"),
                regex = args.optBoolean("regex", false),
                ignoreCase = args.optBoolean("ignore_case", true),
                includeHidden = args.optBoolean("include_hidden", false),
                maxResults = args.optInt("max_results", 80),
            )
        },
    )

    private fun findFiles(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "find_files",
            title = "查找文件",
            description = "在容器内按文件名或路径的 glob 模式查找文件，结果按修改时间从新到旧排列。" +
                "支持 *、?、**、{a,b}，例如 *.kt、**/*.md、src/**/*.ts；不含 / 的模式匹配任意目录下的文件名。" +
                "默认跳过隐藏文件与 .git、node_modules；只读操作，不需要审批。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "pattern",
                            JSONObject().put("type", "string")
                                .put("description", "glob 模式，例如 *.kt、**/*.json、src/**/*.ts"),
                        )
                        .put(
                            "path",
                            JSONObject().put("type", "string")
                                .put("description", "可选，搜索起始目录，默认 /root"),
                        )
                        .put(
                            "type",
                            JSONObject().put("type", "string")
                                .put("description", "可选，查找类型：file（默认）、dir 或 any"),
                        )
                        .put(
                            "max_depth",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，最大搜索深度，默认 10，范围 1-30"),
                        )
                        .put(
                            "include_hidden",
                            JSONObject().put("type", "boolean")
                                .put("description", "可选，是否包含隐藏文件，默认 false"),
                        )
                        .put(
                            "max_results",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，最多返回多少条，默认 100，范围 1-200"),
                        ),
                )
                .put("required", JSONArray().put("pattern")),
        ),
        run = { args ->
            host.findFiles(
                pattern = args.optString("pattern"),
                path = args.optString("path").ifBlank { "." },
                type = args.optString("type").ifBlank { "file" },
                maxDepth = args.optInt("max_depth", 10),
                includeHidden = args.optBoolean("include_hidden", false),
                maxResults = args.optInt("max_results", 100),
            )
        },
    )

    private fun statPath(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "stat_path",
            title = "查看路径信息",
            description = "在容器内查看路径是否存在、是文件还是目录或软链接、大小、权限、修改时间和软链接目标。" +
                "覆盖、移动、删除前先看一眼能减少误操作；只读操作，不需要审批。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject().put(
                        "path",
                        JSONObject().put("type", "string")
                            .put("description", "工作目录内相对路径或容器内绝对路径"),
                    ),
                )
                .put("required", JSONArray().put("path")),
        ),
        run = { args -> host.statPath(args.optString("path")) },
    )

    private fun chmodPath(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "chmod_path",
            title = "修改文件权限",
            description = "在容器内修改 /root 下文件或目录的权限，例如让脚本可执行：mode=755 或 u+x。" +
                "支持三位/四位八进制或符号模式；recursive=true 时递归修改目录。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("path", JSONObject().put("type", "string").put("description", "相对 /root 的路径，或 /root/ 下的绝对路径"))
                        .put("mode", JSONObject().put("type", "string").put("description", "权限模式，如 755、644、u+x"))
                        .put("recursive", JSONObject().put("type", "boolean").put("description", "可选，true 时递归修改目录内所有条目，默认 false")),
                )
                .put("required", JSONArray().put("path").put("mode")),
        ),
        needsApproval = true,
        run = { args ->
            host.chmodPath(
                path = args.optString("path"),
                mode = args.optString("mode"),
                recursive = args.optBoolean("recursive", false),
            )
        },
    )

    private fun downloadFile(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "download_file",
            title = "下载文件到容器",
            description = "在容器内用 curl 下载 http/https 地址保存为工作目录里的文件，适合二进制文件或大文件。" +
                "会解析并固定公网地址、逐跳检查重定向目标，不能访问本机或内网地址；默认不覆盖已有文件，overwrite=true 才覆盖。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put("url", JSONObject().put("type", "string").put("description", "要下载的 http/https 地址"))
                        .put("path", JSONObject().put("type", "string").put("description", "保存到容器 /root 下的目标路径"))
                        .put("overwrite", JSONObject().put("type", "boolean").put("description", "可选，true 时覆盖已存在的文件，默认 false")),
                )
                .put("required", JSONArray().put("url").put("path")),
        ),
        needsApproval = true,
        run = { args ->
            host.downloadFile(
                url = args.optString("url"),
                path = args.optString("path"),
                overwrite = args.optBoolean("overwrite", false),
            )
        },
    )

    private fun http(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "http_request",
            title = "发送请求",
            description = "在容器内通过 curl 发起一次 HTTP 或 HTTPS 请求，返回状态码与响应正文的前若干字符。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "url",
                            JSONObject().put("type", "string").put("description", "要访问的地址"),
                        )
                        .put(
                            "method",
                            JSONObject().put("type", "string").put("description", "GET 或 POST，默认 GET"),
                        )
                        .put(
                            "body",
                            JSONObject().put("type", "string").put("description", "请求正文，POST 时使用"),
                        )
                        .put(
                            "headers",
                            JSONObject().put("type", "object")
                                .put("description", "可选请求头，例如 {\"Content-Type\":\"application/json\"}")
                                .put("additionalProperties", JSONObject().put("type", "string")),
                        ),
                )
                .put("required", JSONArray().put("url")),
        ),
        needsApproval = true,
        run = { args ->
            val headers = mutableMapOf<String, String>()
            args.optJSONObject("headers")?.let { obj ->
                obj.keys().forEach { key ->
                    headers[key] = obj.optString(key, "")
                }
            }
            host.httpRequest(
                url = args.optString("url"),
                method = args.optString("method").ifBlank { "GET" },
                body = args.optString("body").takeIf { it.isNotBlank() },
                headers = headers,
            )
        },
    )

    private fun apkTool(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "apk_tool",
            title = "安装容器软件包",
            description = "在容器的 Alpine Linux 环境里查询或安装命令包。当执行命令提示 not found、" +
                "缺少工具或需要新的系统组件时，先用 apk_tool 的 search 查包名，再用 install 安装，" +
                "安装成功后重试原来的命令。action 支持 search / info / list / install / update；" +
                "packages 填空格分隔的包名或搜索关键词，install 必须填写明确包名。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put("description", "search 搜索包、info 查看包信息、list 列出已安装包、install 安装包、update 更新软件源索引"),
                        )
                        .put(
                            "packages",
                            JSONObject().put("type", "string")
                                .put("description", "包名或搜索关键词；安装多个包用空格分隔，例如 curl git"),
                        ),
                )
                .put("required", JSONArray().put("action")),
        ),
        approvalCheck = { args ->
            val action = args.optString("action").trim().lowercase()
            action == "install" || action == "update"
        },
        run = { args ->
            host.apkTool(
                action = args.optString("action"),
                packages = args.optString("packages"),
            )
        },
    )

    private fun memorySearch(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "memory_search",
            title = "检索记忆",
            description = "检索容器内的 PostgreSQL 向量记忆库，按 global（全局）/ workspace（工作区）/ conversation（对话）三级作用域返回结果。" +
                "action=search 做语义 + 关键词混合检索，返回带作用域标签与得分的记忆，适合回忆用户偏好、历史项目或既往结论；" +
                "action=recent 查看当前上下文最近的记忆；action=status 查看各级记忆数量与待审批全局提升数。只读，不修改记忆。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put("enum", JSONArray().put("search").put("recent").put("status"))
                                .put("description", "search 语义检索（默认）、recent 最近记忆、status 记忆库状态"),
                        )
                        .put(
                            "query",
                            JSONObject().put("type", "string")
                                .put("description", "action=search 时的检索问题或关键词，保持原查询不做宽泛改写"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，返回条数，默认 5，范围 1-20"),
                        )
                        .put(
                            "kind",
                            JSONObject().put("type", "string")
                                .put("description", "可选，action=search 时按记忆类型过滤：preference、fact、task、conclusion、general"),
                        )
                        .put(
                            "min_score",
                            JSONObject().put("type", "number")
                                .put("description", "可选，action=search 时的最低综合得分，默认 0，范围 0-1"),
                        ),
                )
                .put("required", JSONArray().put("action")),
        ),
        run = { args ->
            val action = args.optString("action").trim().lowercase().ifEmpty { "search" }
            val query = args.optString("query").trim()
            if (action == "search" && query.isEmpty()) {
                ToolOutcome("memory_search(action=search) 需要提供非空的 query（要检索的问题或关键词）。", true)
            } else {
                host.memoryTool(
                    action = action,
                    content = "",
                    query = query,
                    id = -1L,
                    limit = args.optInt("limit", 5),
                    kind = args.optString("kind"),
                    minScore = args.optDouble("min_score", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                    scope = "",
                )
            }
        },
    )

    private fun memorySave(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "memory_save",
            title = "保存记忆",
            description = "把一条内容保存到容器内的 PostgreSQL 向量记忆库，同一作用域内相似内容会自动去重合并。" +
                "scope 默认 workspace（当前工作区，适合项目事实、决定与可复用结论），conversation 只在当前对话有效，" +
                "global 是跨项目长期记忆且必须经用户审批。每轮对话结束后系统会自动审计并写入；" +
                "只在用户明确要求立刻记住或需要主动记录时调用。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "content",
                            JSONObject().put("type", "string")
                                .put("description", "要保存的记忆内容，一句完整的话，4000 字以内"),
                        )
                        .put(
                            "kind",
                            JSONObject().put("type", "string")
                                .put("description", "可选，记忆类型：preference 偏好、fact 事实、task 任务、conclusion 结论、general 其他，默认自动判断"),
                        )
                        .put(
                            "scope",
                            JSONObject().put("type", "string")
                                .put("description", "可选，目标作用域：workspace（默认，当前工作区）、conversation（仅本次对话）、global（跨项目长期记忆，需用户审批）"),
                        ),
                )
                .put("required", JSONArray().put("content")),
        ),
        approvalCheck = { args ->
            MemoryScope.parseOrNull(args.optString("scope")) == MemoryScope.GLOBAL
        },
        run = { args ->
            val content = args.optString("content").trim()
            val rawKind = args.optString("kind").trim()
            val kind = if (rawKind.isEmpty()) "" else MemoryRanking.normalizeKind(rawKind, content)
            val rawScope = args.optString("scope").trim()
            val parsedScope = MemoryScope.parseOrNull(rawScope)
            val error = when {
                content.isEmpty() -> "memory_save 需要提供非空的 content（要记住的内容）。"
                rawKind.isNotEmpty() && !MemoryRanking.isAllowedKind(rawKind) ->
                    "memory_save 的 kind 只能是 preference、fact、task、conclusion、general；当前值「$rawKind」不合法。"
                rawScope.isNotEmpty() && parsedScope == null ->
                    "memory_save 的 scope 只能是 global、workspace、conversation；当前值「$rawScope」不合法。"
                else -> null
            }
            if (error != null) {
                ToolOutcome(error, true)
            } else {
                host.memoryTool(
                    action = "store",
                    content = content,
                    query = "",
                    id = -1L,
                    limit = 5,
                    kind = kind,
                    minScore = 0.0,
                    scope = parsedScope?.wire ?: "",
                )
            }
        },
    )

    private fun memoryReview(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "memory_review",
            title = "整理记忆",
            description = "管理待审批的全局记忆提升并删除不再需要的记忆。" +
                "action=pending 查看待审批的全局提升列表；approve 批准某条写入全局；keep_local 留在工作区；reject 丢弃；" +
                "delete 按 id 删除当前上下文里的记忆。" +
                "处理待审批项前先把内容展示给用户，由用户选择批准、留在工作区或丢弃，再调用对应 action。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put(
                                    "enum",
                                    JSONArray().put("pending").put("approve").put("keep_local").put("reject").put("delete"),
                                )
                                .put("description", "pending 查看待审批全局提升、approve 批准写入全局、keep_local 留在工作区、reject 丢弃、delete 删除记忆"),
                        )
                        .put(
                            "id",
                            JSONObject().put("type", "integer")
                                .put("description", "approve / keep_local / reject 时的待审批提升编号，或 delete 时的记忆编号"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，action=pending 时返回条数，默认 5，范围 1-20"),
                        ),
                )
                .put("required", JSONArray().put("action")),
        ),
        approvalCheck = { args ->
            val action = args.optString("action").trim().lowercase()
            action == "delete" || action == "approve"
        },
        run = { args ->
            val action = args.optString("action").trim().lowercase()
            val rawId = args.optString("id").trim()
            val id = rawId.toLongOrNull() ?: -1L
            val needsId = action == "approve" || action == "keep_local" || action == "reject" || action == "delete"
            if (needsId && id <= 0L) {
                ToolOutcome(
                    "memory_review(action=$action) 需要提供有效的编号 id（正整数）。",
                    true,
                )
            } else {
                host.memoryTool(
                    action = action,
                    content = "",
                    query = "",
                    id = id,
                    limit = args.optInt("limit", 5),
                    kind = "",
                    minScore = 0.0,
                    scope = "",
                )
            }
        },
    )

    private fun memorySchema(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "memory_schema",
            title = "查看记忆库表结构",
            description = "只读查看记忆库 PostgreSQL 的系统目录：riolu_memories、riolu_memory_promotions 两张表的字段名、类型、可空性、默认值、索引定义、向量列维度与已安装扩展版本。" +
                "只查询固定的系统目录视图，不执行任意 SQL，也不提供 psql 或 shell 入口；需要回忆具体记忆内容用 memory_search。",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()),
        ),
        run = { host.memorySchemaTool() },
    )

    private fun attachmentList(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "attachment_list",
            title = "列出会话附件",
            description = "列出当前会话收件箱内的附件：原始名、主类型、标签、大小、处理状态与已生成产物。" +
                "只读查看，不把附件写入工作区；具体内容查看用 attachment_inspect，提取产物用 attachment_extract。",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()),
        ),
        run = { host.attachmentList() },
    )

    private fun attachmentInspect(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "attachment_inspect",
            title = "查看附件详情",
            description = "按编号（参数名必须是 id）查看单个附件的元信息：MIME、判定类型、标签、大小、SHA-256、尺寸/时长等基础信息、产物路径、能力说明；" +
                "图像附件还会给出原图尺寸与推荐切分参数，以及切片台账（各切分计划已返回/尚未返回的块区间）；" +
                "压缩包会给出逐文件清单（路径、大小、目录/文本/二进制、文本行数）与条目完整性，便于决定用 document_extract(file=...) 取哪些文件。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "收件箱附件编号，来自 attachment_list 返回结果"),
                        ),
                )
                .put("required", JSONArray().put("id")),
        ),
        run = { args ->
            val id = args.optString("id").trim()
            if (id.isEmpty()) {
                ToolOutcome("attachment_inspect 需要提供附件编号，参数名必须是 id（不是 attachment_id 等其他名称）；可先用 attachment_list 查看附件编号。", true)
            } else {
                host.attachmentInspect(id)
            }
        },
    )

    private fun attachmentExtract(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "attachment_extract",
            title = "提取附件产物",
            description = "为单个附件生成模型友好的产物：文本/代码生成 UTF-8 可读副本并标注语言，PDF 与 docx/xlsx/pptx/odt/ods/odp 提取正文与结构计数，" +
                "图像读取尺寸并保留原件路径，压缩包生成逐文件清单（目录/文本/二进制/未判定、大小、行数与编码，footer 按条目数计并注明不是文本行数）；旧版 .doc/.xls/.ppt 与 RTF 不支持时只说明原因，不伪装已提取。产物留在附件缓存，不写入工作区。" +
                "文档类附件会直接附带正文首页（[正文] + 行段：X–Y / 总行数 · truncated，行号从 1 起），长文档分页用 document_extract(id=...)；" +
                "压缩包单文件用 document_extract(id=..., file=\"相对路径\", offset=1, limit=200) 分页取件，二进制条目只回元信息；" +
                "文本与文档提取结果尾部附带完整性标记，可直接确认是否读全；文本/文档正文副本会同步写入本对话文件目录 /root/.riolu/chats/<会话id>/，返回 chat_copy 路径供容器内直接使用。" +
                "参数名必须是 id。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "收件箱附件编号，来自 attachment_list 返回结果"),
                        ),
                )
                .put("required", JSONArray().put("id")),
        ),
        run = { args ->
            val id = args.optString("id").trim()
            if (id.isEmpty()) {
                ToolOutcome("attachment_extract 需要提供附件编号，参数名必须是 id（不是 attachment_id 等其他名称）；可先用 attachment_list 查看附件编号。", true)
            } else {
                host.attachmentExtract(id)
            }
        },
    )

    private fun documentExtract(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "document_extract",
            title = "读取文档正文",
            description = "一条调用直达归一化正文：提取 docx/xlsx/pptx/odt/ods/odp/pdf 正文并按行分页返回；对 zip 等压缩包先返回逐文件清单，再用 file 按单文件分页取件。" +
                "path 为工作区内路径（相对 /root 或 /root/...），id 为附件编号，二者必须二选一；" +
                "format 默认 auto（按扩展名与文件头判定，冲突时报 ERR_TYPE_MISMATCH），也可显式指定 docx/xlsx/pptx/odt/ods/odp/pdf。" +
                "压缩包不传 file 时返回清单（目录/文本/二进制/未判定、大小、行数、编码；footer 按条目数计并注明不是文本行数，可用 offset/limit 按条目分页）；" +
                "传 file=\"相对路径\" 时只取该条目：文本按 offset/limit 行分页（行号从 1 起，footer 明确口径），二进制只返回魔数与尺寸元信息不输出正文；" +
                "若识别到压缩包实际是改名 Office 包，会自动转交 Office 文档解析。" +
                "offset/limit 与 read_file 同语义：offset 从 1 开始（默认 1），limit 为行数（默认 200，范围 1-2000），单次另受约 12000 字符上限。" +
                "成功输出三段式：[正文] + --- + 行段：X–Y / 总行数 · truncated（行号从 1 起）+ 源 + 正文副本，并给出下一段 offset；" +
                "正文副本已写入本对话文件目录，可用 read_file 按相同行号续读。" +
                "失败显式返回错误码：ERR_ENCRYPTED（加密文档）、ERR_TYPE_MISMATCH（文件头与扩展名不符）、ERR_UNSUPPORTED（旧版 .doc/.xls/.ppt 与 RTF、超大条目）、ERR_CORRUPT（损坏或越界压缩包）、ERR_INVALID_PATH（条目路径越界或为目录）、ERR_NOT_FOUND（条目不存在）；" +
                "绝不返回压缩包条目清单冒充正文，空文本部件会明确说明已扫描的部件。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "path",
                            JSONObject().put("type", "string")
                                .put("description", "工作区内文档路径（相对 /root 或 /root/...），与 id 二选一"),
                        )
                        .put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "收件箱附件编号（来自 attachment_list），与 path 二选一"),
                        )
                        .put(
                            "file",
                            JSONObject().put("type", "string")
                                .put("description", "可选，仅压缩包：压缩包内条目的相对路径（来自清单）；传了只取该条目，文本按 offset/limit 分页，二进制只回元信息"),
                        )
                        .put(
                            "format",
                            JSONObject().put("type", "string")
                                .put("description", "可选，auto（默认）| docx | xlsx | pptx | odt | ods | odp | pdf；与文件头冲突时报 ERR_TYPE_MISMATCH"),
                        )
                        .put(
                            "offset",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，从第几行开始读取（从 1 开始计数），默认 1，与 read_file 同语义"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，本次最多返回多少行，默认 200，范围 1-2000；另受约 12000 字符上限"),
                        ),
                ),
        ),
        run = { args ->
            val path = args.optString("path").trim()
            val id = args.optString("id").trim()
            when {
                path.isEmpty() && id.isEmpty() ->
                    ToolOutcome("document_extract 需要提供 path 或 id（二选一）；参数名必须是 path 或 id，不是 attachment_id 或 file_path。", true)
                path.isNotEmpty() && id.isNotEmpty() ->
                    ToolOutcome("document_extract 的 path 与 id 只能二选一：path 用于工作区文件，id 用于收件箱附件。", true)
                else -> host.documentExtract(
                    path = path,
                    id = id,
                    file = args.optString("file").trim(),
                    format = args.optString("format", "auto").trim().ifEmpty { "auto" },
                    offset = args.optInt("offset", 1),
                    limit = args.optInt("limit", DocumentExtractView.DEFAULT_LINE_LIMIT),
                )
            }
        },
    )

    private fun attachmentRead(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "attachment_read",
            title = "分段读取文本附件",
            description = "按行段读取单个文本/代码附件的归一化副本；start_line 从 0 开始、end_line 不含，返回头部标明行段 X–Y / 总行数；超出副本范围的行被裁剪，二进制附件不提供正文。文档正文请用 document_extract。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "收件箱附件编号，来自 attachment_list 返回结果"),
                        )
                        .put(
                            "start_line",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，起始行号，从 0 开始；留空从第一行读取"),
                        )
                        .put(
                            "end_line",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，结束行号（不含）；留空读到副本末尾"),
                        ),
                )
                .put("required", JSONArray().put("id")),
        ),
        run = { args ->
            val id = args.optString("id").trim()
            if (id.isEmpty()) {
                ToolOutcome("attachment_read 需要提供附件编号，参数名必须是 id（不是 attachment_id 等其他名称）；可先用 attachment_list 查看附件编号。", true)
            } else {
                host.attachmentRead(id, args.optInt("start_line", 0), args.optInt("end_line", TextNormalizer.MAX_LINES))
            }
        },
    )

    private fun attachmentImport(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "attachment_import",
            title = "导入附件到工作区",
            description = "把收件箱里的附件复制到工作区；不传 target 时默认放进本对话文件目录 /root/.riolu/chats/<会话id>/<原始名>，" +
                "不污染项目根目录 /root；显式传 /root/... 或相对路径才按项目工作区路径落盘。同名覆盖、解压可执行内容与安装应用都需要用户确认。" +
                "普通读取与提取产物不写入长期记忆。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "收件箱附件编号，来自 attachment_list 返回结果"),
                        )
                        .put(
                            "target",
                            JSONObject().put("type", "string")
                                .put("description", "可选，工作区内目标相对路径或 /root/...；留空时默认放到本对话文件目录（不写入项目根目录）"),
                        ),
                )
                .put("required", JSONArray().put("id")),
        ),
        approvalCheck = { true },
        run = { args ->
            val id = args.optString("id").trim()
            if (id.isEmpty()) {
                ToolOutcome("attachment_import 需要提供附件编号，参数名必须是 id（不是 attachment_id 等其他名称）；可先用 attachment_list 查看附件编号。", true)
            } else {
                host.attachmentImport(id, args.optString("target").trim())
            }
        },
    )

    private fun imageSliceTool(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "image_slice",
            title = "图片切片与裁剪",
            description = "把长截图按块高分页切分，或按 ROI 矩形裁剪局部；所有坐标均为 EXIF 校正后的原图像素坐标，ROI 越界会报错并返回原图范围，" +
                "不再静默裁剪。产物留在附件缓存，返回本页每块的切片 id、源坐标、输出尺寸、scale 与坐标映射公式，并把本页全部切片图像" +
                "直接随工具结果返回给多模态模型查看（不设张数上限；默认返回全部剩余块，也可用 limit 分段）。长图用 block_height/overlap 切分时返回 total_blocks、next_cursor 与剩余块数，" +
                "续取下一页把 next_cursor 原样传给 cursor；block_height 留空时自动采用可读块高（输出长边不超过 1536）。" +
                "请求区域会被压到低于可读阈值时直接拒绝并给出拆分建议，不会以成功状态返回必然读不了的图。" +
                "每次返回附切片台账（累计已返回/尚未返回区间）；台账只代表工具返回过，不等于已读；回答前用 attachment_inspect 核对缺口并按 cursor 重取。不写公共 Download，读图不需要寻找 OCR。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "收件箱图片附件编号，来自 attachment_list 返回结果"),
                        )
                        .put(
                            "region",
                            JSONObject()
                                .put("type", "object")
                                .put("description", "可选，ROI 裁剪矩形，坐标为原图像素；超出原图范围会报错并返回原图尺寸")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("x", JSONObject().put("type", "integer").put("description", "左上角 x，原图像素"))
                                        .put("y", JSONObject().put("type", "integer").put("description", "左上角 y，原图像素"))
                                        .put("w", JSONObject().put("type", "integer").put("description", "宽，原图像素"))
                                        .put("h", JSONObject().put("type", "integer").put("description", "高，原图像素")),
                                ),
                        )
                        .put(
                            "block_height",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，长图切分块高（原图像素）；留空自动按可读块高推荐（输出长边≤1536）；ROI 模式忽略"),
                        )
                        .put(
                            "overlap",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，纵向重叠高度（原图像素），默认 80；ROI 模式忽略"),
                        )
                        .put(
                            "cursor",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，分页游标，默认 0；把上一页返回的 next_cursor 原样传入可继续读取剩余块"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，本页返回切片数；不传或传 0 表示返回全部剩余切片（不设张数上限），传正整数可分段返回"),
                        ),
                )
                .put("required", JSONArray().put("id")),
        ),
        run = { args ->
            val id = args.optString("id").trim()
            if (id.isEmpty()) {
                ToolOutcome("image_slice 需要提供附件编号，参数名必须是 id（不是 attachment_id 等其他名称）；可先用 attachment_list 查看附件编号。", true)
            } else {
                val regionObj = args.optJSONObject("region")
                val region = regionObj?.let {
                    PixelRect(
                        x = it.optInt("x", 0),
                        y = it.optInt("y", 0),
                        width = it.optInt("w", 0),
                        height = it.optInt("h", 0),
                    )
                }
                host.imageSlice(
                    id = id,
                    region = region,
                    blockHeight = args.optInt("block_height", SlicePlan.AUTO_BLOCK_HEIGHT),
                    overlapY = args.optInt("overlap", SlicePlan.DEFAULT_OVERLAP),
                    cursor = args.optInt("cursor", 0),
                    limit = args.optInt("limit", 0),
                )
            }
        },
    )

    private fun videoFramesTool(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "video_frames",
            title = "视频抽帧",
            description = "按固定时间间隔从视频均匀抽取画面帧并编码为 JPEG，把本页全部帧图像直接随工具结果返回给多模态模型查看" +
                "（不设张数上限；默认返回全部剩余帧，也可用 limit 分段）。帧时间戳来自源视频时间轴；" +
                "每次返回帧台账（累计已返回/尚未返回区间，单位为帧数，不是图片张数或文本行数）与内容通道说明。" +
                "interval_seconds 默认 30（范围 1-600）；start_seconds/end_seconds 为时间范围（秒，end_seconds 留空或 0 表示到视频结尾）；" +
                "单计划最多 600 帧，超出会报错并给出调大间隔或缩小范围的建议。只抽取画面帧；" +
                "音频转写依赖 ASR 当前未就绪，不会生成转写文本；软字幕请用 attachment_extract 提取文本。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "收件箱视频附件编号，来自 attachment_list 返回结果"),
                        )
                        .put(
                            "interval_seconds",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，抽帧间隔秒数，默认 30，范围 1-600"),
                        )
                        .put(
                            "start_seconds",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，起始时间（秒），默认 0"),
                        )
                        .put(
                            "end_seconds",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，结束时间（秒），留空或 0 表示到视频结尾"),
                        )
                        .put(
                            "cursor",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，分页游标（帧序号从 1 开始），默认 0；把上一页返回的 next_cursor 原样传入可继续取帧"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，本页返回帧数；不传或传 0 表示返回全部剩余帧（不设张数上限），传正整数可分段返回"),
                        ),
                )
                .put("required", JSONArray().put("id")),
        ),
        run = { args ->
            val id = args.optString("id").trim()
            if (id.isEmpty()) {
                ToolOutcome("video_frames 需要提供附件编号，参数名必须是 id（不是 attachment_id 等其他名称）；可先用 attachment_list 查看附件编号。", true)
            } else {
                host.videoFrames(
                    id = id,
                    intervalSeconds = args.optInt("interval_seconds", VideoFramePlan.DEFAULT_INTERVAL_SECONDS),
                    startSeconds = args.optInt("start_seconds", 0),
                    endSeconds = args.optInt("end_seconds", 0),
                    cursor = args.optInt("cursor", 0),
                    limit = args.optInt("limit", 0),
                )
            }
        },
    )

    private fun webSearch(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "web_search",
            title = "网页搜索",
            description = "在容器内联网搜索网页资料。engine 可选 auto（默认，按问题自动选择）、" +
                "bing（必应网页搜索）、github（GitHub 开源仓库搜索）、douyin（抖音内容搜索）。" +
                "复杂问题会自动拆分查询，多路结果会按规范化 URL 去重并用相关性融合重排；" +
                "可用 site 限定域名，用 fetch_top 抓取前几条结果的正文摘录。返回带编号的标题、链接、来源和摘要，回答时请引用对应编号。" +
                "github 引擎会自动匹配仓库名称、描述和 README，优先走网页通道避免 API 限流；网页与公开 API 都不可用时自动回退到 Bing 的 site:github.com 站内检索，失败会返回 [错误码] 和可行动建议。直接调用本工具即可，不需要再用 shell 或 curl 调用 GitHub API。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "query",
                            JSONObject().put("type", "string")
                                .put("description", "搜索问题或关键词，尽量简洁明确，2000 字符以内"),
                        )
                        .put(
                            "engine",
                            JSONObject().put("type", "string")
                                .put("description", "搜索引擎：auto、bing、github 或 douyin，默认 auto"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "返回结果条数，默认 5，范围 1-10"),
                        )
                        .put(
                            "site",
                            JSONObject().put("type", "string")
                                .put("description", "可选，只搜索指定域名，例如 github.com 或 docs.python.org"),
                        )
                        .put(
                            "fetch_top",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，抓取前几条结果网页正文并附上相关摘录，默认 0，范围 0-3；需要读细节时再用"),
                        )
                        .put(
                            "time_range",
                            JSONObject().put("type", "string")
                                .put("description", "可选，时效范围：any（默认）、day、week、month、year"),
                        ),
                )
                .put("required", JSONArray().put("query")),
        ),
        run = { args ->
            host.webSearch(
                query = args.optString("query"),
                engine = args.optString("engine").ifBlank { "auto" },
                limit = args.optInt("limit", 5),
                site = args.optString("site"),
                fetchTop = args.optInt("fetch_top", 0),
                timeRange = args.optString("time_range"),
            )
        },
    )


    private fun webFetch(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "web_fetch",
            title = "抓取网页正文",
            description = "在容器内访问一个网页，去掉脚本、样式和导航后提取可读正文。" +
                "可用于核对搜索结果、读技术文档或查看页面细节；传 query 时只返回与问题最相关的正文片段；" +
                "不传 query 时返回正文的第 offset 到 offset+max_chars 段，内容较长可按 offset 继续读取。" +
                "如果页面是动态渲染或内嵌 JSON，先保存到临时目录文件再用 extract_data 提取字段；不要用 shell 打印整页 HTML。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "url",
                            JSONObject().put("type", "string")
                                .put("description", "要抓取的网页地址，以 http:// 或 https:// 开头"),
                        )
                        .put(
                            "query",
                            JSONObject().put("type", "string")
                                .put("description", "可选，关注的问题或关键词；填写后按相关性返回正文摘录"),
                        )
                        .put(
                            "offset",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，从正文第几个字符开始读取，默认 0；继续读取时传上次返回的 next_offset"),
                        )
                        .put(
                            "max_chars",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，最多返回多少字符，默认 4000，范围 500-12000"),
                        ),
                )
                .put("required", JSONArray().put("url")),
        ),
        run = { args ->
            host.webFetch(
                url = args.optString("url"),
                query = args.optString("query"),
                offset = args.optInt("offset", 0),
                maxChars = args.optInt("max_chars", 4000),
            )
        },
    )

    private fun job(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "job",
            title = "后台任务",
            description = "管理容器内长时间运行的命令，不阻塞当前对话。" +
                "action=start 传 command 启动后台任务并立即返回任务编号；" +
                "action=status 查看某个任务状态与最近输出；action=list 列出全部任务；" +
                "action=logs 读取任务输出，传 offset（上次返回的 next_offset）只取新增内容，不传 offset 返回最近若干行；" +
                "action=stop 结束任务。构建、下载、长测试、启动服务等耗时命令优先用这个工具，短命令仍用 shell。" +
                "任务在容器内运行，完整输出保存在容器 /root/.riolu/jobs/<任务编号>.log；" +
                "任务只随当前应用进程存活，应用被杀后任务会停止。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put("enum", JSONArray().put("start").put("status").put("logs").put("stop").put("list"))
                                .put("description", "要执行的操作：start、status、logs、stop、list"),
                        )
                        .put(
                            "command",
                            JSONObject().put("type", "string")
                                .put("description", "action=start 时要执行的 shell 命令"),
                        )
                        .put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "任务编号，status、logs、stop 时必填，例如 job-1"),
                        )
                        .put(
                            "offset",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，action=logs 时上次返回的 next_offset；传了只返回之后的新增输出"),
                        )
                        .put(
                            "lines",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，action=logs 未传 offset 时返回最近多少行，默认 120，范围 1-500"),
                        ),
                )
                .put("required", JSONArray().put("action")),
        ),
        approvalCheck = { args -> args.optString("action").trim().lowercase() == "start" },
        run = { args ->
            val action = args.optString("action").trim().lowercase()
            val offset = if (args.has("offset") && !args.isNull("offset")) args.optLong("offset", -1L) else -1L
            host.jobTool(
                action = action,
                command = args.optString("command"),
                id = args.optString("id").trim(),
                offset = offset,
                lines = args.optInt("lines", 120),
            )
        },
    )

    private fun checkpoint(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "checkpoint",
            title = "工作区快照",
            description = "给容器工作目录 /root 做检查点和恢复。" +
                "action=create 创建快照，可传 note 写说明；action=list 列出已有快照；" +
                "action=restore 传 id 把整个工作目录恢复到该快照，恢复前会自动把当前状态另存为一份安全检查点，" +
                "后台任务正在运行时拒绝恢复。批量修改或运行有风险的命令前建议先 create，改坏了用 restore。" +
                "查看与检查点的差异请用 diff_file；" +
                "快照覆盖文件增删改和目录变化，不包含 .riolu、.riolu-checkpoints、.cache 运行数据，" +
                "也不包含容器外或远程系统的状态；最多保留最近 20 个。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put("enum", JSONArray().put("create").put("list").put("restore"))
                                .put("description", "要执行的操作：create、list、restore"),
                        )
                        .put(
                            "id",
                            JSONObject().put("type", "string")
                                .put("description", "检查点编号，restore 时必填，例如 cp-20261217-034501"),
                        )
                        .put(
                            "note",
                            JSONObject().put("type", "string")
                                .put("description", "可选，action=create 时的说明，最多 120 字"),
                        ),
                )
                .put("required", JSONArray().put("action")),
        ),
        approvalCheck = { args -> args.optString("action").trim().lowercase() == "restore" },
        run = { args ->
            host.checkpointTool(
                action = args.optString("action").trim().lowercase(),
                id = args.optString("id").trim(),
                note = args.optString("note"),
            )
        },
    )

    private fun todo(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "todo",
            title = "任务清单",
            description = "维护当前任务的清单，跨轮次和上下文压缩后仍然保留，保存在容器 /root/.riolu/todo.json。" +
                "action=write 用 items 整表替换清单：每项包含 content 和 status，" +
                "status 只能是 pending、in_progress、completed、cancelled，同一时间最多一项 in_progress，" +
                "最多 20 项；action=read 读取当前清单。" +
                "多步骤任务开始时先写清单，完成一步立刻更新状态，不要攒到最后一起改；" +
                "上下文被压缩或隔了很久继续任务前，先用 action=read 恢复进度。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put("enum", JSONArray().put("read").put("write"))
                                .put("description", "要执行的操作：read 读取，write 整表写入"),
                        )
                        .put(
                            "items",
                            JSONObject().put("type", "array")
                                .put("description", "action=write 时的完整任务清单")
                                .put(
                                    "items",
                                    JSONObject().put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject()
                                                .put("content", JSONObject().put("type", "string").put("description", "任务内容，单行，最多 200 字"))
                                                .put(
                                                    "status",
                                                    JSONObject().put("type", "string")
                                                        .put("enum", JSONArray().put("pending").put("in_progress").put("completed").put("cancelled"))
                                                        .put("description", "任务状态"),
                                                ),
                                        )
                                        .put("required", JSONArray().put("content").put("status")),
                                ),
                        )
                        .put(
                            "explanation",
                            JSONObject().put("type", "string")
                                .put("description", "可选，action=write 时说明本次调整计划的原因"),
                        ),
                )
                .put("required", JSONArray().put("action")),
        ),
        run = { args ->
            val action = args.optString("action").trim().lowercase()
            when (action) {
                "read" -> host.todoTool("read", emptyList(), "")
                "write" -> {
                    val (items, error) = TodoList.parseItems(args.optJSONArray("items"))
                    if (items == null) {
                        ToolOutcome(error ?: "items 不合法", true)
                    } else {
                        host.todoTool(
                            "write",
                            items,
                            args.optString("explanation").trim().take(TodoList.MAX_EXPLANATION_CHARS),
                        )
                    }
                }
                else -> ToolOutcome("action 只能是 read 或 write。", true)
            }
        },
    )

    private fun scratch(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "scratch",
            title = "临时目录",
            description = "管理当前任务专属的临时目录（位于工作区 .riolu/scratch/<任务>，不进入项目文件统计和检查点）。" +
                "临时测试脚本放 scripts/、临时截图放 screenshots/、临时日志放 logs/，避免污染项目根目录。" +
                "action=status 查看临时目录路径、文件占用和临时记忆摘要；" +
                "action=clear 清理当前任务的临时目录，需要用户审批；清理前把需要交付的文件复制到工作区正式位置。" +
                "读写任务临时记忆请用 task_memory；不要用 shell 执行 rm -rf 清理临时目录。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put("enum", JSONArray().put("status").put("clear"))
                                .put("description", "要执行的操作：status 查看临时目录，clear 清理临时目录"),
                        ),
                )
                .put("required", JSONArray().put("action")),
        ),
        approvalCheck = { args -> args.optString("action").trim().lowercase() == "clear" },
        run = { args ->
            val action = args.optString("action").trim().lowercase()
            when (action) {
                "status" -> host.scratchTool("status", ScratchMemory())
                "clear" -> host.scratchTool("clear", ScratchMemory())
                else -> ToolOutcome("action 只能是 status 或 clear；读写临时记忆请用 task_memory。", true)
            }
        },
    )

    private fun taskMemory(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "task_memory",
            title = "临时任务记忆",
            description = "保存和读取当前任务专属的临时记忆（位于临时目录 .riolu/scratch/<任务>/memory.md 与 memory.json），" +
                "跨多轮对话和上下文压缩保留目标、已验证结论、下一步和产物。" +
                "action=read 读取当前临时记忆；action=write 合并更新，传入的字段覆盖旧值，未传的字段保留。" +
                "中断、上下文压缩或隔了很久继续任务前先 read 恢复进度；任务目标、验证过的事实和下一步及时写入；" +
                "交付文件在任务结束前复制到工作区正式位置。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put("enum", JSONArray().put("read").put("write"))
                                .put("description", "要执行的操作：read 读取临时记忆，write 合并更新临时记忆"),
                        )
                        .put(
                            "goal",
                            JSONObject().put("type", "string")
                                .put("description", "可选，write 时填写当前任务目标，简洁一句话"),
                        )
                        .put(
                            "status",
                            JSONObject().put("type", "string")
                                .put("enum", JSONArray().put("in_progress").put("blocked").put("done"))
                                .put("description", "可选，write 时填写任务状态：in_progress、blocked、done"),
                        )
                        .put(
                            "notes",
                            JSONObject().put("type", "string")
                                .put("description", "可选，write 时填写工作笔记：已验证的事实、关键决定或当前进度，保持简洁"),
                        )
                        .put(
                            "facts",
                            JSONObject().put("type", "array")
                                .put("items", JSONObject().put("type", "string"))
                                .put("description", "可选，write 时填写的已验证结论列表"),
                        )
                        .put(
                            "next",
                            JSONObject().put("type", "array")
                                .put("items", JSONObject().put("type", "string"))
                                .put("description", "可选，write 时填写的下一步列表"),
                        )
                        .put(
                            "artifacts",
                            JSONObject().put("type", "array")
                                .put("items", JSONObject().put("type", "string"))
                                .put("description", "可选，write 时填写的产物路径列表"),
                        ),
                )
                .put("required", JSONArray().put("action")),
        ),
        run = { args ->
            val action = args.optString("action").trim().lowercase()
            fun arrayOf(key: String): List<String> {
                val array = args.optJSONArray(key) ?: return emptyList()
                return (0 until array.length()).mapNotNull { index ->
                    array.optString(index).trim().takeIf { it.isNotEmpty() }
                }
            }
            when (action) {
                "read" -> host.scratchTool("read_memory", ScratchMemory())
                "write" -> {
                    val goal = args.optString("goal").trim()
                    val notes = args.optString("notes").trim()
                    val facts = arrayOf("facts")
                    val next = arrayOf("next")
                    val artifacts = arrayOf("artifacts")
                    if (goal.isEmpty() && notes.isEmpty() && facts.isEmpty() && next.isEmpty() && artifacts.isEmpty()) {
                        ToolOutcome("write 至少需要提供 goal、notes、facts、next、artifacts 中的一项。", true)
                    } else {
                        host.scratchTool(
                            "write_memory",
                            ScratchMemory(
                                goal = goal,
                                status = args.optString("status").trim().ifEmpty { ScratchMemory.STATUS_IN_PROGRESS },
                                notes = notes,
                                facts = facts,
                                next = next,
                                artifacts = artifacts,
                            ),
                        )
                    }
                }
                else -> ToolOutcome("action 只能是 read 或 write。", true)
            }
        },
    )

    private fun workspaceStatus(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "workspace_status",
            title = "工作区状态",
            description = "查看当前工作区的整体概况：文件数量与占用、顶层条目、任务清单、最近检查点、任务临时目录和长期记忆库状态。" +
                "只读操作，开始任务前可用它了解现状；查具体记忆用 memory_search，任务记忆用 task_memory，" +
                "对比检查点差异用 diff_file，回滚恢复用 checkpoint(action=restore)。",
            parameters = JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()),
        ),
        run = { host.workspaceStatus() },
    )

    private fun diffFile(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "diff_file",
            title = "文件差异",
            description = "查看文件改了什么，返回标准统一 diff（--- 旧版本 / +++ 新版本 / @@ 行号区段）。" +
                "path 指定工作区文件；传 checkpoint（省略则用最近检查点）对比该文件在检查点快照与当前内容的差异；" +
                "传 other 对比工作区内另一个当前文件；other 和 checkpoint 只能选一个。" +
                "path 省略或传 . 且指定 checkpoint 时，对比整个工作区在检查点快照与当前状态之间的差异。" +
                "context 控制差异前后保留的上下文行数（默认 3，范围 0-10）；内容较长时用 offset 继续读取后面的行。" +
                "只读操作，不会修改文件。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "path",
                            JSONObject().put("type", "string")
                                .put("description", "要比较的工作区文件，相对 /root，例如 src/Main.kt；省略或传 . 时配合 checkpoint 对比整个工作区"),
                        )
                        .put(
                            "other",
                            JSONObject().put("type", "string")
                                .put("description", "可选，工作区里的另一个当前文件，与 path 对比"),
                        )
                        .put(
                            "checkpoint",
                            JSONObject().put("type", "string")
                                .put("description", "可选，检查点编号；不传且未传 other 时使用最近一个检查点"),
                        )
                        .put(
                            "context",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，差异前后显示的上下文行数，默认 3，范围 0-10"),
                        )
                        .put(
                            "offset",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，从差异输出的第多少行开始读取，默认 0；用于继续读取被截断的差异"),
                        )
                        .put(
                            "max_lines",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，本次最多返回多少行差异，默认 120，范围 20-400"),
                        ),
                )
        ),
        run = { args ->
            host.diffFile(
                path = args.optString("path").trim(),
                other = args.optString("other").trim(),
                checkpoint = args.optString("checkpoint").trim(),
                context = args.optInt("context", 3),
                offset = args.optInt("offset", 0),
                maxLines = args.optInt("max_lines", 120),
            )
        },
    )

    private fun askUser(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "ask_user",
            title = "询问用户",
            description = "当任务存在无法从文件或环境确认、且答案会明显影响下一步的选择时，暂停流程向用户展示结构化问题并等待回答。" +
                "一次最多 4 个问题；每个问题建议给 2-4 个互斥选项，label 简短、description 写清取舍，有推荐选项时放在第一个；" +
                "也可以不传 options 让用户自由填写，用户始终可以填写自定义回答。" +
                "只问真正需要用户决定的事，不要问能从工作区直接查到的事实，也不要用它代替工具审批；收到回答后按回答继续，不要重复确认。" +
                "本对话文件目录里的派生文件需要用户决定保留、移到项目工作区还是删除时，也用本工具一次性汇总询问（选项给保留在会话目录/移到项目工作区/删除副本）。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "questions",
                            JSONObject().put("type", "array")
                                .put("description", "要问用户的问题，1-4 个")
                                .put(
                                    "items",
                                    JSONObject().put("type", "object")
                                        .put(
                                            "properties",
                                            JSONObject()
                                                .put("question", JSONObject().put("type", "string").put("description", "完整的问题文本，最多 400 字"))
                                                .put("header", JSONObject().put("type", "string").put("description", "可选，简短标签，最多 20 字"))
                                                .put(
                                                    "options",
                                                    JSONObject().put("type", "array")
                                                        .put("description", "可选，2-4 个互斥选项；不传则让用户自由填写")
                                                        .put(
                                                            "items",
                                                            JSONObject().put("type", "object")
                                                                .put(
                                                                    "properties",
                                                                    JSONObject()
                                                                        .put("label", JSONObject().put("type", "string").put("description", "选项短标签，最多 40 字"))
                                                                        .put("description", JSONObject().put("type", "string").put("description", "选项说明与取舍，最多 160 字")),
                                                                )
                                                                .put("required", JSONArray().put("label")),
                                                        ),
                                                )
                                                .put("multiSelect", JSONObject().put("type", "boolean").put("description", "可选，是否允许多选，默认 false")),
                                        )
                                        .put("required", JSONArray().put("question")),
                                ),
                        ),
                )
                .put("required", JSONArray().put("questions")),
        ),
        run = { ToolOutcome("ask_user 只能在聊天会话中调用。", true) },
    )

    private fun contextCompress() = AgentTool(
        spec = AiToolSpec(
            name = "context_compress",
            title = "压缩对话上下文",
            description = "把更早的对话压缩成结构化摘要，只保留最近若干条原文，释放上下文空间。" +
                "当对话很长、信息太多、担心超出上下文限制，或需要整理当前进度时主动调用；" +
                "摘要会保留用户偏好、未决事项、已完成内容和关键事实，界面上的原始消息不会被删除。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "focus",
                            JSONObject().put("type", "string")
                                .put("description", "可选，希望摘要重点关注的主题或关键词"),
                        )
                        .put(
                            "keep_recent",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，保留最近多少条原文，默认 6，范围 2-20"),
                        ),
                ),
        ),
        run = { ToolOutcome("context_compress 只能在聊天会话中调用。", true) },
    )

}
