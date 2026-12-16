package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.AiToolSpec
import com.riolu.vpn.core.model.ChatOpKind
import org.json.JSONArray
import org.json.JSONObject

/** 工具执行的结果：输出文本，以及这次执行是不是失败了 */
data class ToolOutcome(val output: String, val isError: Boolean = false)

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

    /** 读取文件：工作目录内直接读，沙箱绝对路径交给隔离环境读 */
    suspend fun readFile(path: String): ToolOutcome

    /** 写入工作目录里的文件 */
    fun writeFile(path: String, content: String): ToolOutcome

    /** 发一次 HTTP 请求 */
    suspend fun httpRequest(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): ToolOutcome

    /** 在容器里查询或安装 Alpine 软件包 */
    suspend fun apkTool(action: String, packages: String): ToolOutcome

    /** 读写容器内 PostgreSQL 向量记忆库 */
    suspend fun memoryTool(
        action: String,
        content: String,
        query: String,
        id: Long,
        limit: Int,
        kind: String,
        minScore: Double,
    ): ToolOutcome

    /** 一次数据库会话内批量写入记忆审计结果，自动去重合并 */
    suspend fun memoryStoreBatch(drafts: List<MemoryDraft>): ToolOutcome

    /** 用内置搜索引擎检索网页 */
    suspend fun webSearch(query: String, engine: String, limit: Int): ToolOutcome
}

/**
 * 内置工具清单。
 *
 * 给模型九种能力：查看容器工具列表、跑命令、读文件、写文件、发请求、
 * 安装容器软件包、读写容器内的向量记忆库、网页搜索、压缩对话上下文。
 * 跑命令、写文件、发请求、安装软件包和执行破坏性记忆操作前必须让用户点头；
 * 查看工具列表、读取文件、搜索软件包、回忆记忆和网页搜索不改动状态，直接执行。
 */
object AgentTools {

    fun registry(host: ToolHost): List<AgentTool> = listOf(
        listTools(host),
        shell(host),
        readFile(host),
        writeFile(host),
        http(host),
        apkTool(host),
        memory(host),
        webSearch(host),
        contextCompress(),
    )

    private fun listTools(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "list_tools",
            title = "查看容器工具",
            description = "查看当前 Linux 容器里可用的工具列表（可执行命令），不需要参数。执行命令前可以先调用它确认容器里有哪些工具可用。",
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
            description = "在本机 Linux 环境里执行一条 shell 命令，返回标准输出与退出码。",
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
            description = "读取一个文本文件并返回文件内容。工作目录内的文件传相对路径（如 note.txt）；" +
                "沙箱系统文件传沙箱内绝对路径（如 /etc/os-release、/proc/cpuinfo、/proc/meminfo）。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject().put(
                        "path",
                        JSONObject().put("type", "string")
                            .put("description", "工作目录内的相对路径，或沙箱内的绝对路径"),
                    ),
                )
                .put("required", JSONArray().put("path")),
        ),
        run = { args -> host.readFile(args.optString("path")) },
    )

    private fun writeFile(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "write_file",
            title = "写入文件",
            description = "把文本写进工作目录里的一个文件，存在则覆盖。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "path",
                            JSONObject().put("type", "string").put("description", "相对工作目录的路径"),
                        )
                        .put(
                            "content",
                            JSONObject().put("type", "string").put("description", "要写入的文本"),
                        ),
                )
                .put("required", JSONArray().put("path").put("content")),
        ),
        needsApproval = true,
        run = { args -> host.writeFile(args.optString("path"), args.optString("content")) },
    )

    private fun http(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "http_request",
            title = "发送请求",
            description = "发起一次 HTTP 或 HTTPS 请求，返回状态码与响应正文的前若干字符。",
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
                        ),
                )
                .put("required", JSONArray().put("url")),
        ),
        needsApproval = true,
        run = { args ->
            host.httpRequest(
                url = args.optString("url"),
                method = args.optString("method").ifBlank { "GET" },
                body = args.optString("body").takeIf { it.isNotBlank() },
                headers = emptyMap(),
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

    private fun memory(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "memory",
            title = "容器记忆库",
            description = "连接容器内的 PostgreSQL 向量数据库，保存和检索跨对话的长期记忆。" +
                "每轮对话结束后系统会自动审计并写入高价值信息；用户明确要求立刻记住时也可以主动 store（相似内容会自动去重合并）；" +
                "开始新任务或需要回忆以前内容时用 search 做语义 + 关键词混合检索；" +
                "recent 查看最近记忆，status 查看记忆数量，delete 按 id 删除。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string")
                                .put("description", "store 保存、search 语义检索、recent 最近记忆、status 状态、delete 删除"),
                        )
                        .put(
                            "content",
                            JSONObject().put("type", "string")
                                .put("description", "store 时要保存的记忆内容，一句完整的话"),
                        )
                        .put(
                            "query",
                            JSONObject().put("type", "string")
                                .put("description", "search 时的检索问题或关键词"),
                        )
                        .put(
                            "id",
                            JSONObject().put("type", "integer")
                                .put("description", "delete 时要删除的记忆编号"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "返回条数，默认 5，范围 1-20"),
                        )
                        .put(
                            "kind",
                            JSONObject().put("type", "string")
                                .put("description", "store 时的记忆类型：preference 偏好、fact 事实、task 任务、conclusion 结论、general 其他（可选，默认自动判断）；search 时可按类型过滤"),
                        )
                        .put(
                            "min_score",
                            JSONObject().put("type", "number")
                                .put("description", "search 时的最低综合得分，默认 0，范围 0-1"),
                        ),
                )
                .put("required", JSONArray().put("action")),
        ),
        approvalCheck = { args -> args.optString("action").trim().lowercase() == "delete" },
        run = { args ->
            host.memoryTool(
                action = args.optString("action"),
                content = args.optString("content"),
                query = args.optString("query"),
                id = args.optLong("id", -1L),
                limit = args.optInt("limit", 5),
                kind = args.optString("kind"),
                minScore = args.optDouble("min_score", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            )
        },
    )

    private fun webSearch(host: ToolHost) = AgentTool(
        spec = AiToolSpec(
            name = "web_search",
            title = "网页搜索",
            description = "联网搜索网页资料。engine 可选 bing（必应网页搜索，默认）、" +
                "github（GitHub 开源仓库搜索，适合找代码与项目）、douyin（抖音内容搜索）。" +
                "返回标题、链接和摘要，适合查最新资料、开源项目和短视频话题。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "query",
                            JSONObject().put("type", "string")
                                .put("description", "搜索关键词"),
                        )
                        .put(
                            "engine",
                            JSONObject().put("type", "string")
                                .put("description", "搜索引擎：bing、github 或 douyin，默认 bing"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "返回结果条数，默认 5，范围 1-10"),
                        ),
                )
                .put("required", JSONArray().put("query")),
        ),
        run = { args ->
            host.webSearch(
                query = args.optString("query"),
                engine = args.optString("engine").ifBlank { "bing" },
                limit = args.optInt("limit", 5),
            )
        },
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
