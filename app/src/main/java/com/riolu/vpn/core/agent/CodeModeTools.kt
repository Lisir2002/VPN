package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.AiToolSpec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Code Mode 模型可见的三个元工具。
 *
 * 模型不再直接看到所有工具的 schema，只能：
 * 1. code_search 按关键词找工具；
 * 2. code_describe 查看选中工具的参数 schema 与审批策略；
 * 3. code_execute 写一段同步 JavaScript，经沙箱通过 tools.<name>({...}) 在宿主执行。
 */
object CodeModeTools {

    const val SEARCH = "code_search"
    const val DESCRIBE = "code_describe"
    const val EXECUTE = "code_execute"

    val VISIBLE_NAMES: Set<String> = setOf(SEARCH, DESCRIBE, EXECUTE)

    fun registry(registry: CodeModeRegistry): List<AgentTool> = listOf(
        search(registry),
        describe(registry),
        execute(),
    )

    private fun search(registry: CodeModeRegistry): AgentTool = AgentTool(
        spec = AiToolSpec(
            name = SEARCH,
            title = "检索工具",
            description = "在 Code Mode 工具注册表里按关键词检索可用工具（名称、用途、分组、关键词与精简参数签名）。" +
                "查询具体工具用简洁关键词，如「搜索网页」「读写文件」「后台任务」「临时记忆」；query 留空可按分组列出全部工具。" +
                "结果里带必填参数标记的精简签名，简单工具可直接照签名在 code_execute 脚本里用 tools.<name>({...}) 调用；" +
                "参数复杂、含枚举或可选字段较多时，再调用 code_describe 查看完整参数 JSON schema。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "query",
                            JSONObject().put("type", "string")
                                .put("description", "要查找的能力关键词（中文或英文）；留空则按分组列出全部工具"),
                        )
                        .put(
                            "group",
                            JSONObject().put("type", "string")
                                .put("description", "可选，按分组过滤，例如 环境与命令、文件、网页与数据、记忆与任务、会话控制"),
                        )
                        .put(
                            "limit",
                            JSONObject().put("type", "integer")
                                .put("description", "可选，最多返回条数，默认 6，范围 1-20；query 为空时最多列 60 个"),
                        ),
                )
                .put("required", JSONArray().put("query")),
        ),
        run = { args ->
            val query = args.optString("query").trim()
            val group = args.optString("group").trim()
            val limit = args.optInt("limit", 6).coerceIn(1, 20)
            if (query.isEmpty()) {
                val list = registry.search("", group, 60)
                if (list.isEmpty()) {
                    ToolOutcome("没有匹配分组「" + group + "」的工具。可用分组：" + registry.groups.joinToString("、"), true)
                } else {
                    ToolOutcome(formatGroupedList(registry, list))
                }
            } else {
                val matches = registry.search(query, group, limit)
                if (matches.isEmpty()) {
                    ToolOutcome(
                        "没有找到与「" + query + "」匹配的工具。可用分组：" + registry.groups.joinToString("、") +
                            "；可以换更短或更通用的关键词（如 文件、搜索、任务、记忆、安装），或把 query 留空查看全部工具。",
                        true,
                    )
                } else {
                    ToolOutcome(formatMatches(registry, query, matches, group))
                }
            }
        },
    )

    private fun describe(registry: CodeModeRegistry): AgentTool = AgentTool(
        spec = AiToolSpec(
            name = DESCRIBE,
            title = "查看工具说明",
            description = "查看一个或多个工具的完整说明、参数 JSON schema、示例风格与审批策略。" +
                "在 code_search 找到候选工具后、编写 code_execute 脚本之前调用；一次最多查询 5 个工具。" +
                "返回的 schema 就是 tools.<name>({...}) 需要的参数对象结构，按 schema 传参，不要猜测参数名。",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "names",
                            JSONObject().put("type", "array")
                                .put("description", "要查看说明的工具名列表，1-5 个，例如 [\"read_file\", \"search_files\"]")
                                .put("items", JSONObject().put("type", "string")),
                        )
                        .put(
                            "name",
                            JSONObject().put("type", "string")
                                .put("description", "可选，只查一个工具时可直接传工具名，如 \"shell\""),
                        ),
                ),
        ),
        run = { args ->
            val names = mutableListOf<String>()
            val single = args.optString("name").trim()
            if (single.isNotEmpty()) names += single
            val array = args.optJSONArray("names")
            if (array != null) {
                for (i in 0 until array.length()) {
                    val name = array.optString(i).trim()
                    if (name.isNotEmpty() && name !in names) names += name
                }
            }
            if (names.isEmpty()) {
                ToolOutcome("请提供要查看的工具名：用 name 传单个工具名，或用 names 传 1-5 个工具名。", true)
            } else if (names.size > 5) {
                ToolOutcome("一次最多查看 5 个工具，请分批查询。", true)
            } else {
                ToolOutcome(formatDescriptions(registry, names))
            }
        },
    )

    private fun execute(): AgentTool = AgentTool(
        spec = AiToolSpec(
            name = EXECUTE,
            title = "执行 Code Mode 脚本",
            description = "执行一段同步 JavaScript（Code Mode 沙箱），在脚本里编排和调用工作区工具，并只返回需要的摘要。" +
                "所有具体工具都不再直接暴露：先用 code_search 找到工具，简单工具按结果里的精简签名直接传参，参数复杂时再 code_describe 查看完整 schema，再在脚本里用 tools.<工具名>({参数对象}) 调用。" +
                "规则：\n" +
                "1. tools.<工具名>({...}) 同步返回工具的输出字符串；工具失败会抛出 JS Error（错误文本就是原因），可用 try/catch 捕获后继续或改变参数。" +
                "2. 也可以用 tools.call(\"工具名\", {...})；用 console.log/info/warn/error 打印，或用 return 返回结果，展示时输出过长会截断，但不会因为输出截断中止执行。" +
                "3. 沙箱是同步 JavaScript（ES5/ES6 子集），不支持 async/await、Promise、import/require、fetch、XMLHttpRequest、Node API，也不能直接访问文件系统或网络；文件与网络操作只能通过 tools.* 调宿主工具。" +
                "4. 适合把多步操作写进一个脚本：循环、条件、JSON.parse/stringify、数组筛选与汇总；只打印或返回关键字段，不要把大段原始数据带回来。" +
                "5. 每次工具调用都回到宿主执行，原有的路径限制、结果裁剪和循环保护照常生效；高风险工具每次调用都会逐次弹出用户审批，包在脚本里也不能绕过；用户拒绝时该调用抛错。" +
                "6. 不设日常步数、调用次数或时长配额；长时间无进展或纯本地计算过久会挂起并附证据，可继续、中止或交模型改写；挂起 3 分钟未操作自动交回模型。多步骤脚本可传 stage 标识做阶段续跑，已完成调用不会重复执行。\n" +
                "示例：\n" +
                "var out = tools.read_file({path: \"README.md\", offset: 1, limit: 40});\n" +
                "var lines = out.split(\"\\n\").filter(function (line) { return line.trim().length > 0; });\n" +
                "console.log(\"共 \" + lines.length + \" 行\");\n" +
                "return lines.slice(0, 10).join(\"\\n\");",
            parameters = JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "code",
                            JSONObject().put("type", "string")
                                .put("description", "要执行的同步 JavaScript 代码：可在脚本里调用 tools.<工具名>({...})，用 console.log 或 return 返回摘要"),
                        )
                        .put(
                            "label",
                            JSONObject().put("type", "string")
                                .put("description", "可选，一句话说明这段脚本要做什么，用于操作卡片展示"),
                        )
                        .put(
                            "stage",
                            JSONObject().put("type", "string")
                                .put("description", "可选，阶段标识；同一阶段续跑时跳过已落账的工具调用"),
                        ),
                )
                .put("required", JSONArray().put("code")),
        ),
        run = { ToolOutcome("code_execute 只能在聊天会话的工具轮次中执行。", true) },
    )

    private fun formatMatches(
        registry: CodeModeRegistry,
        query: String,
        matches: List<CodeToolMatch>,
        group: String,
    ): String = buildString {
        append("找到 ")
        append(matches.size)
        append(" 个与「")
        append(query)
        append("」相关的工具")
        if (group.isNotEmpty()) append("（分组：").append(group).append("）")
        append("，共 ").append(registry.tools.size).append(" 个。")
        append("简单工具按签名直接调用，参数复杂时再用 code_describe 查看完整 schema，在 code_execute 里用 tools.<工具名>({...}) 调用：\n")
        matches.forEach { match ->
            append("- ")
            append(match.meta.name)
            append(" [").append(registry.riskLabel(match.tool)).append("]（")
            append(match.meta.group).append(" · ").append(match.tool.spec.title).append("）：")
            append(match.meta.summary)
            appendSignature(match.tool)
            append('\n')
        }
    }

    private fun formatGroupedList(registry: CodeModeRegistry, list: List<CodeToolMatch>): String = buildString {
        append("可用工具共 ").append(registry.tools.size).append(" 个，按分组列出；")
        append("简单工具按签名直接调用，参数复杂时再用 code_describe 查看完整 schema：\n")
        list.groupBy { it.meta.group }.forEach { (group, items) ->
            append("【").append(group).append("】\n")
            items.forEach { match ->
                append("- ").append(match.meta.name).append(" [").append(registry.riskLabel(match.tool)).append("]：")
                append(match.meta.summary)
                appendSignature(match.tool)
                append('\n')
            }
        }
    }

    /** 追加一行精简参数签名：必填参数加 `*`，可选参数加 `?`，枚举值内联展示 */
    private fun StringBuilder.appendSignature(tool: AgentTool) {
        val signature = parameterSignature(tool)
        if (signature.isNotEmpty()) {
            append("\n  参数：").append(signature.joinToString(", "))
        }
    }

    /** 从工具参数 schema 生成精简签名，完整 JSON schema 仍由 code_describe 提供 */
    internal fun parameterSignature(tool: AgentTool): List<String> {
        val parameters = tool.spec.parameters
        val properties = parameters.optJSONObject("properties") ?: return emptyList()
        val requiredArray = parameters.optJSONArray("required") ?: JSONArray()
        val requiredNames = (0 until requiredArray.length())
            .map { requiredArray.optString(it) }
            .toSet()
        return properties.keys().asSequence().map { name ->
            val obj = properties.optJSONObject(name) ?: JSONObject()
            val type = obj.optString("type").ifBlank { "any" }
            val enumValues = obj.optJSONArray("enum")
            val enumSuffix = if (enumValues != null && enumValues.length() > 0) {
                " enum=" + (0 until enumValues.length()).joinToString("|") { enumValues.optString(it) }
            } else {
                ""
            }
            val mark = if (name in requiredNames) "*" else "?"
            "$name$mark: $type$enumSuffix"
        }.toList()
    }

    private fun formatDescriptions(registry: CodeModeRegistry, names: List<String>): String = buildString {
        names.forEachIndexed { index, name ->
            val tool = registry.tool(name)
            val meta = registry.meta(name)
            if (index > 0) append("\n")
            if (tool == null || meta == null) {
                append("未找到工具「").append(name).append("」；请先用 code_search 检索正确名称。\n")
                return@forEachIndexed
            }
            append("## ").append(tool.spec.name)
            append("（").append(meta.group).append(" · ").append(tool.spec.title).append("）\n")
            append("- 审批：").append(registry.approvalText(tool)).append('\n')
            append("- 关键词：").append(meta.keywords.joinToString("、")).append('\n')
            append("说明：").append(tool.spec.description.trim()).append('\n')
            append("参数 schema（传给 tools.").append(tool.spec.name).append("({...})）：\n")
            val schema = tool.spec.parameters.toString(2)
            append(if (schema.length > 3_000) schema.take(3_000) + "\n…（schema 较长已截断）" else schema)
            append('\n')
        }
        if (length > 10_000) {
            val cut = take(10_000)
            clear().append(cut).append("\n…（说明较长已截断，请分批调用 code_describe）")
        }
    }.trimEnd()
}