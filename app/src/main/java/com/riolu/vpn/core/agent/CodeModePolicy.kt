package com.riolu.vpn.core.agent

import org.json.JSONObject

/**
 * Code Mode 的统一审批策略。
 *
 * 沙箱脚本里的每次工具调用都要重新过这里：是否审批只看工具自身的规则与参数，
 * 与是否包裹在 code_execute 脚本中无关，不能因为外层是一段脚本就跳过逐次确认。
 */
object CodeModePolicy {

    fun needsApproval(tool: AgentTool, args: JSONObject, trustedTools: Set<String>): Boolean =
        tool.requiresApproval(args) && tool.spec.name !in trustedTools

    fun deniedOutcome(toolName: String): ToolOutcome =
        ToolOutcome("用户拒绝了这次 " + toolName + " 调用，请换一种方式或先向用户说明。", true)
}