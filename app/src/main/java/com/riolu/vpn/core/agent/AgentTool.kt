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
    val run: suspend (JSONObject) -> ToolOutcome,
)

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
}

/**
 * 内置工具清单。
 *
 * 给模型五种能力：查看容器工具列表、跑命令、读文件、写文件、发请求。
 * 跑命令能改动设备上的东西，写文件会变更工作目录内容，发请求会向外部地址发送数据，
 * 这三类执行前必须让用户点头；查看工具列表与读取文件不改动任何状态，直接执行。
 * 文件读取支持工作目录内相对路径与容器内绝对路径，写入限定在工作目录内，
 * 发请求只允许访问公网 http/https 地址。
 */
object AgentTools {

    fun registry(host: ToolHost): List<AgentTool> = listOf(
        listTools(host),
        shell(host),
        readFile(host),
        writeFile(host),
        http(host),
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
}
