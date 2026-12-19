package com.riolu.vpn.core.agent

import org.json.JSONObject

/**
 * 一个工具在 Code Mode 下的可检索元信息。
 *
 * 只描述「这个工具做什么、属于哪一组、是否修改状态」，完整的参数 schema
 * 仍然以工具自身声明为准，避免出现两份不一致的定义。
 */
data class CodeToolMeta(
    val name: String,
    val group: String,
    val summary: String,
    val keywords: List<String>,
    val readOnly: Boolean,
)

/** 一次工具检索的结果 */
data class CodeToolMatch(
    val tool: AgentTool,
    val meta: CodeToolMeta,
    val score: Int,
)

/**
 * Code Mode 统一工具注册表。
 *
 * 模型可见的工具只有 code_search / code_describe / code_execute，现有全部工具
 * 经由本注册表在沙箱脚本里通过 tools.<name>(...) 调用；后续新增工具只要加进
 * [AgentTools.registry] 并补齐元信息，就会自动出现在检索与描述结果中。
 */
class CodeModeRegistry(val tools: List<AgentTool>) {

    private val byName: Map<String, AgentTool> = tools.associateBy { it.spec.name }
    private val metaByName: Map<String, CodeToolMeta> = tools.associate { tool ->
        val meta = METADATA[tool.spec.name] ?: fallbackMeta(tool)
        tool.spec.name to meta
    }

    val names: List<String> get() = tools.map { it.spec.name }
    val groups: List<String> get() = metaByName.values.map { it.group }.distinct().sorted()

    fun tool(name: String): AgentTool? = byName[name.trim()]

    fun meta(name: String): CodeToolMeta? = metaByName[name.trim()]

    /** 已登记元信息的工具名集合，用于校验注册表与元信息条目一一对应 */
    fun metadataNames(): Set<String> = METADATA.keys

    fun requiresApproval(tool: AgentTool, args: JSONObject): Boolean = tool.requiresApproval(args)

    /** 审批策略的人读说明，供 code_describe 返回 */
    fun approvalText(tool: AgentTool): String = when {
        tool.needsApproval -> "每次调用都需要用户审批"
        tool.approvalCheck != null -> "按 action 判断，修改/删除/恢复类操作需要用户审批"
        metaByName[tool.spec.name]?.readOnly == true -> "只读，无需审批"
        else -> "无需审批"
    }

    /** 搜索提示标签：只读 / 需审批 / 会话操作 */
    fun riskLabel(tool: AgentTool): String = when {
        tool.needsApproval -> "需审批"
        tool.approvalCheck != null -> "按操作审批"
        metaByName[tool.spec.name]?.readOnly == true -> "只读"
        else -> "无需审批"
    }

    /**
     * 按关键词检索工具。
     *
     * 支持工具名、标题、说明、分组与关键词匹配；对中文查询额外按二元组重合度评分，
     * 因此「搜索网页」「写文件」这类连续中文词也能命中对应的英文工具名。
     */
    fun search(query: String, group: String = "", limit: Int = 6): List<CodeToolMatch> {
        val q = query.trim().lowercase()
        val groupFilter = group.trim().lowercase()
        val candidates = tools.filter { tool ->
            if (groupFilter.isEmpty()) return@filter true
            val meta = metaByName.getValue(tool.spec.name)
            meta.group.lowercase().contains(groupFilter) || groupFilter.contains(meta.group.lowercase())
        }
        if (q.isEmpty()) {
            return candidates.take(limit.coerceAtLeast(1)).map { tool ->
                CodeToolMatch(tool, metaByName.getValue(tool.spec.name), 0)
            }
        }
        val tokens = q.split(Regex("[\\s,，、/|]+")).filter { it.isNotEmpty() }
        val queryBigrams = bigrams(q)
        val matches = candidates.mapNotNull { tool ->
            val meta = metaByName.getValue(tool.spec.name)
            val name = tool.spec.name.lowercase()
            val title = tool.spec.title.lowercase()
            val summary = meta.summary.lowercase()
            val keywords = meta.keywords.joinToString(" ").lowercase()
            val description = tool.spec.description.lowercase()
            val haystack = listOf(name, title, summary, keywords, description, meta.group.lowercase()).joinToString(" ")
            var score = 0
            var tokenHits = 0
            if (name == q) score += 120
            if (keywords.contains(q)) score += 45
            if (summary.contains(q) || title.contains(q)) score += 20
            tokens.forEach { token ->
                var hit = false
                if (name.contains(token)) { score += 40; hit = true }
                if (title.contains(token)) { score += 24; hit = true }
                if (keywords.contains(token)) { score += 18; hit = true }
                if (summary.contains(token)) { score += 12; hit = true }
                if (description.contains(token)) { score += 4; hit = true }
                if (hit) tokenHits++
            }
            if (q.length >= 2 && queryBigrams.isNotEmpty()) {
                val target = bigrams(haystack)
                val overlap = queryBigrams.count { it in target }
                score += overlap * 7
                score += (overlap.toDouble() / queryBigrams.size * 30).toInt()
            }
            if (tokens.isNotEmpty()) {
                score += (tokenHits.toDouble() / tokens.size * 20).toInt()
            }
            if (score > 0) CodeToolMatch(tool, meta, score) else null
        }
        return matches
            .sortedWith(compareByDescending<CodeToolMatch> { it.score }.thenBy { it.meta.name })
            .take(limit.coerceIn(1, 20))
    }

    private fun bigrams(text: String): Set<String> {
        if (text.length < 2) return emptySet()
        val result = LinkedHashSet<String>()
        for (i in 0 until text.length - 1) result += text.substring(i, i + 2)
        return result
    }

    private fun fallbackMeta(tool: AgentTool): CodeToolMeta = CodeToolMeta(
        name = tool.spec.name,
        group = "其他",
        summary = tool.spec.description.lineSequence().firstOrNull()?.trim().orEmpty().take(80),
        keywords = listOf(tool.spec.title, tool.spec.name),
        readOnly = !tool.needsApproval && tool.approvalCheck == null,
    )

    companion object {
        /** 现有全部工具的元信息；新增工具时必须同步补一行，单测会校验没有遗漏 */
        val METADATA: Map<String, CodeToolMeta> = listOf(
            CodeToolMeta("list_tools", "环境与命令", "列出容器内可用的命令与常用工具，确认环境里有什么。", listOf("工具列表", "列出工具", "命令", "容器", "工具", "list", "tools", "command"), true),
            CodeToolMeta("shell", "环境与命令", "在容器里执行一条 shell 命令，返回退出码与输出；输出过长会落盘并截断。", listOf("命令", "终端", "执行", "脚本", "运行命令", "shell", "bash", "sh", "run", "command"), false),
            CodeToolMeta("apk_tool", "环境与命令", "查询或安装 Alpine apk 软件包，例如 python3、node。", listOf("安装", "安装软件", "软件包", "apk", "package", "python", "依赖", "环境"), false),
            CodeToolMeta("job", "环境与命令", "管理后台任务：启动、查看状态与日志、停止、列出。", listOf("后台任务", "后台", "任务", "服务", "日志", "常驻", "job", "background", "server"), false),
            CodeToolMeta("read_file", "文件", "按行分页读取容器内文本文件，支持 offset 与 limit。", listOf("读文件", "读取文件", "读取", "文件", "查看", "内容", "read", "file", "cat", "page"), true),
            CodeToolMeta("write_file", "文件", "写入或追加工作区文件，内容较大时分块写入。", listOf("写文件", "写入文件", "写入", "创建", "文件", "保存", "write", "file", "save"), false),
            CodeToolMeta("edit_file", "文件", "对已有文本文件做精确字符串替换编辑。", listOf("改文件", "修改文件", "编辑", "修改", "替换", "更新", "edit", "file", "replace"), false),
            CodeToolMeta("apply_patch", "文件", "应用统一的多文件补丁（diff/patch）。", listOf("打补丁", "应用补丁", "补丁", "patch", "diff", "修改", "apply"), false),
            CodeToolMeta("list_dir", "文件", "列出目录内容，可递归查看多层目录。", listOf("列目录", "查看目录", "目录", "列表", "文件夹", "ls", "list", "dir"), true),
            CodeToolMeta("make_dir", "文件", "创建目录，可一次创建多级父目录。", listOf("创建目录", "新建目录", "文件夹", "mkdir", "make", "dir"), false),
            CodeToolMeta("copy_path", "文件", "复制文件或目录，复制目录需 recursive。", listOf("复制", "拷贝", "copy", "cp", "文件", "目录"), false),
            CodeToolMeta("move_path", "文件", "移动或重命名文件、目录。", listOf("移动文件", "重命名", "move", "mv", "rename"), false),
            CodeToolMeta("delete_path", "文件", "删除文件或目录，删除目录需 recursive。", listOf("删除文件", "删文件", "删除", "移除", "delete", "rm", "remove"), false),
            CodeToolMeta("search_files", "文件", "按关键字或正则搜索文件内容，返回匹配行。", listOf("搜索内容", "搜索文件", "搜文件", "查找", "文本", "grep", "search", "file"), true),
            CodeToolMeta("find_files", "文件", "按文件名 glob 查找文件或目录，按修改时间从新到旧返回。", listOf("查找文件", "找文件", "文件名", "glob", "find", "files"), true),
            CodeToolMeta("stat_path", "文件", "查看路径类型、大小、权限、修改时间与软链接目标。", listOf("属性", "状态", "大小", "权限", "stat", "info"), true),
            CodeToolMeta("chmod_path", "文件", "修改文件或目录的权限位。", listOf("权限", "chmod", "permission", "mode"), false),
            CodeToolMeta("diff_file", "文件", "查看文件的标准统一 diff：对比检查点或对比两个文件。", listOf("差异", "diff", "比较", "文件", "改动"), true),
            CodeToolMeta("extract_data", "网页与数据", "从工作区 JSON/HTML 文件的内嵌数据中取结构摘要或按路径分页提取字段。", listOf("提取数据", "数据提取", "提取", "JSON", "HTML", "解析", "内嵌", "extract", "data", "RENDER_DATA"), true),
            CodeToolMeta("http_request", "网页与数据", "在容器内发起一次 HTTP 请求（GET/POST 等）。", listOf("HTTP", "请求", "接口", "API", "request", "post", "get"), false),
            CodeToolMeta("download_file", "网页与数据", "把 URL 内容下载到工作区文件，可覆盖已存在文件。", listOf("下载", "URL", "download", "http", "文件"), false),
            CodeToolMeta("web_search", "网页与数据", "网页搜索，支持 GitHub、抖音等搜索场景，返回标题、链接和摘要。", listOf("搜索网页", "网页搜索", "搜索", "网页", "搜索引擎", "web", "search", "github", "抖音", "douyin"), true),
            CodeToolMeta("web_fetch", "网页与数据", "抓取网页正文并转成可读文本，支持分页读取。", listOf("抓取网页", "网页抓取", "抓取", "网页", "正文", "链接", "fetch", "url", "web"), true),
            CodeToolMeta("memory_search", "记忆与任务", "只读检索三级作用域记忆向量库（对话 / 工作区 / 全局），支持语义检索、最近记忆与记忆库状态。", listOf("长期记忆", "记忆", "回忆", "检索记忆", "查询记忆", "搜索记忆", "向量", "pgvector", "数据库", "状态", "memory", "search", "recent", "status"), true),
            CodeToolMeta("memory_save", "记忆与任务", "保存一条记忆到指定作用域，默认工作区级；写入全局级需用户审批，相似内容自动去重合并。", listOf("保存记忆", "记住", "写入记忆", "长期记忆", "保存偏好", "记忆类型", "作用域", "memory", "save", "store", "remember"), false),
            CodeToolMeta("memory_review", "记忆与任务", "整理记忆：查看待审批的全局记忆提升，批准、留在工作区或丢弃，以及按编号删除记忆。", listOf("待审批", "全局记忆", "记忆审批", "删除记忆", "清理记忆", "审批", "memory", "review", "pending", "approve", "delete"), false),
            CodeToolMeta("memory_schema", "记忆与任务", "只读查看两张记忆表的列、类型、可空性、默认值、索引、向量维度与已安装扩展版本，不执行任意 SQL。", listOf("表结构", "数据库结构", "字段", "列", "索引", "向量维度", "向量", "pgvector", "扩展", "schema", "index", "memory"), true),
            CodeToolMeta("attachment_list", "附件与文件", "列出当前会话收件箱内的附件：原始名、类型、标签、大小、处理状态与已生成产物，只读不写工作区。", listOf("附件", "发送文件", "文件清单", "图片", "文档", "收件箱", "attachment", "list", "file", "upload"), true),
            CodeToolMeta("attachment_inspect", "附件与文件", "查看单个附件的 MIME、判定类型、标签、大小、SHA-256、基础元信息、产物路径与当前能力说明。", listOf("附件详情", "文件信息", "类型", "大小", "哈希", "元信息", "附件查看", "attachment", "inspect", "detail", "meta"), true),
            CodeToolMeta("attachment_extract", "附件与文件", "为附件生成模型友好产物：文本副本与语言标注、文档正文首页与完整性标记、图像尺寸、压缩包安全条目清单；旧格式暂不支持时只说明原因。", listOf("提取附件", "文本副本", "图像尺寸", "压缩包清单", "解析文件", "可读副本", "document", "attachment", "extract", "parse", "text"), true),
            CodeToolMeta("document_extract", "附件与文件", "按工作区路径或附件编号提取 docx/xlsx/pptx/odt/ods/odp/pdf 归一化正文并按行分页，输出 [正文] + 行段 footer + 源 + 正文副本；加密/类型不符/旧格式/损坏显式返回错误码。", listOf("读取文档", "文档正文", "Word", "Excel", "PPT", "PDF", "正文提取", "分页", "document", "extract", "docx", "xlsx", "pptx", "pdf"), true),
            CodeToolMeta("attachment_read", "附件与文件", "按行段读取单个文本/代码附件的归一化副本，超出范围的行被裁剪，二进制附件不提供正文。", listOf("读取附件", "分段读取", "代码片段", "行段", "文本副本", "attachment", "read", "segment", "lines", "text"), true),
            CodeToolMeta("attachment_import", "附件与文件", "把收件箱附件复制到当前工作区，可指定相对路径；覆盖、可执行内容与安装应用需用户确认。", listOf("导入工作区", "保存附件", "复制到工作区", "覆盖文件", "attachment", "import", "workspace", "copy", "save"), false),
            CodeToolMeta("image_slice", "附件与文件", "长图按块高切分或按 ROI 裁剪局部，返回切片 id、坐标、宽高与重叠信息，并把切片图像直接随工具结果送给多模态模型查看。", listOf("切片", "裁剪", "长图", "截图", "局部", "ROI", "image", "slice", "crop", "tile", "读图", "多模态"), true),
            CodeToolMeta("video_frames", "附件与文件", "按时间间隔从视频均匀抽帧，返回帧 id、时间戳与尺寸，并把帧图像直接随工具结果送给多模态模型查看；附帧台账与内容通道状态。", listOf("视频", "抽帧", "帧", "画面", "时间戳", "视频帧", "video", "frame", "frames", "thumbnail", "多模态"), true),
            CodeToolMeta("todo", "记忆与任务", "读取或写入当前任务清单，用于多步骤计划跟踪。", listOf("任务", "计划", "待办", "清单", "todo", "plan"), false),
            CodeToolMeta("scratch", "记忆与任务", "查看当前任务临时目录占用与临时记忆摘要，或清理临时目录（需审批）。", listOf("临时目录", "草稿", "清理", "scratch", "tmp"), false),
            CodeToolMeta("task_memory", "记忆与任务", "读写当前任务的临时记忆（目标、已验证结论、下一步和产物），跨轮次与上下文压缩保留。", listOf("临时记忆", "任务记忆", "任务进度", "工作笔记", "草稿", "task_memory", "scratch", "memory", "progress"), false),
            CodeToolMeta("checkpoint", "记忆与任务", "创建、列出或恢复工作区检查点；对比差异请用 diff_file。", listOf("检查点", "快照", "回滚", "恢复", "checkpoint", "backup", "restore"), false),
            CodeToolMeta("workspace_status", "记忆与任务", "查看工作区整体概况：文件统计、任务清单、最近检查点、临时目录与记忆库状态。", listOf("工作区状态", "工作区", "概况", "状态", "workspace", "status"), true),
            CodeToolMeta("ask_user", "会话控制", "向用户展示结构化选择题并等待回答，一次最多 4 题。", listOf("询问用户", "向用户提问", "提问", "询问", "用户", "选择", "澄清", "ask", "question"), false),
            CodeToolMeta("context_compress", "会话控制", "主动把更早的对话上下文压缩成摘要，释放上下文空间。", listOf("压缩上下文", "压缩", "上下文", "摘要", "context", "compress", "token"), false),
        ).associateBy { it.name }
    }
}