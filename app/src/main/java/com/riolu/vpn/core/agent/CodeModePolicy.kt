package com.riolu.vpn.core.agent

import org.json.JSONObject

/**
 * Code Mode 的统一审批策略。
 *
 * 沙箱脚本里的每次工具调用都要重新过这里：是否审批只看工具自身的规则与参数，
 * 与是否包裹在 code_execute 脚本中无关，不能因为外层是一段脚本就跳过逐次确认。
 */
object CodeModePolicy {

    /** 会改变容器、记忆、任务或检查点状态的工具；检索/读取类不计入副作用 */
    private val STATE_CHANGE_TOOLS = setOf(
        "shell", "apk_tool", "job",
        "write_file", "edit_file", "apply_patch",
        "make_dir", "copy_path", "move_path", "delete_path", "chmod_path",
        "download_file", "export_file",
        "memory_save", "memory_review", "todo", "scratch", "task_memory", "checkpoint",
        "attachment_import",
    )

    fun needsApproval(tool: AgentTool, args: JSONObject, trustedTools: Set<String>): Boolean =
        tool.requiresApproval(args) && tool.spec.name !in trustedTools

    /** 该工具是否会留下宿主侧状态变更，用于进展判定与阶段账本标记副作用 */
    fun isStateChange(toolName: String): Boolean = toolName in STATE_CHANGE_TOOLS

    fun deniedOutcome(toolName: String): ToolOutcome =
        ToolOutcome("用户拒绝了这次 " + toolName + " 调用，请换一种方式或先向用户说明。", true)

    /**
     * 静态提示：只标记可疑的无退出条件循环与自递归，提示模型补退出条件；
     * 不直接阻断脚本执行。
     */
    fun staticHints(code: String): List<String> {
        val hints = mutableListOf<String>()
        val trimmed = code.trim()
        val hasUnconditionalLoop = Regex("""while\s*\(\s*(?:true|1)\s*\)""").containsMatchIn(trimmed) ||
            Regex("""for\s*\(\s*;\s*;\s*\)""").containsMatchIn(trimmed)
        if (hasUnconditionalLoop) {
            hints += "检测到无退出条件的循环：请补上退出条件、步数上限或分批处理，避免脚本长时间卡住。"
        }
        Regex("""function\s+([A-Za-z_$][A-Za-z0-9_$]*)\s*\([^)]*\)\s*\{""").findAll(trimmed).forEach { match ->
            val name = match.groupValues[1]
            val body = functionBody(trimmed, match.range.last) ?: return@forEach
            if (Regex("""\b""" + Regex.escape(name) + """\s*\(""").containsMatchIn(body)) {
                hints += "检测到可能的自递归「" + name + "」：请确认递归有基准条件与深度上限，避免爆栈。"
            }
        }
        return hints.distinct()
    }

    private fun functionBody(code: String, openBrace: Int): String? {
        var depth = 0
        for (i in openBrace until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return code.substring(openBrace + 1, i)
                }
            }
        }
        return null
    }
}

/** 停滞/长任务挂起后的用户或模型决策 */
enum class CodeSuspendDecision(val label: String) {
    /** 继续运行，账本跳过已完成阶段继续 */
    CONTINUE("继续"),

    /** 中止本次脚本，不再续跑 */
    ABORT("中止"),

    /** 把证据包交回 Agent 循环，由模型结合任务改写脚本 */
    REWRITE("交模型改写"),
}
