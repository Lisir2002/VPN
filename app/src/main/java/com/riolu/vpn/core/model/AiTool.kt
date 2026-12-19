package com.riolu.vpn.core.model

import com.riolu.vpn.core.agent.multimodal.EncodedMedia
import org.json.JSONObject

/**
 * 模型可以调用的一个工具的声明。
 *
 * 四种上游协议的函数调用字段各不相同，这里先给一份中立的声明，
 * 由客户端按协议翻译成 tools、functionDeclarations 等结构。
 */
data class AiToolSpec(
    val name: String,
    val title: String,
    val description: String,
    val parameters: JSONObject,
)

/** 模型在一轮里请求的一次工具调用 */
data class AiToolCall(
    val id: String,
    val name: String,
    val arguments: String,
    /** Responses 协议返回的 function_call 条目原文，回传时保留 id、status 等字段 */
    val rawItemJson: String = "",
)

/** 一次工具调用的执行结果 */
data class AiToolResult(
    val callId: String,
    val name: String,
    val output: String,
    val isError: Boolean = false,
    /** 本次工具结果携带的图片，由协议构建器按图片块随请求发送；不写入持久化消息 */
    val media: List<EncodedMedia> = emptyList(),
)

/** 一轮模型回复里的文本与它请求的工具调用、执行结果，按发生顺序排列 */
data class AiToolRound(
    val text: String = "",
    val calls: List<AiToolCall> = emptyList(),
    val results: List<AiToolResult> = emptyList(),
    /** 本轮模型返回的思考内容，思考模型多轮工具调用时需原样回传，保持推理连续 */
    val thinking: String = "",
    /** Responses 协议返回的推理条目原文（JSON 字符串），多轮请求时优先原样回传 */
    val reasoningItemJson: String = "",
    /** Responses 协议返回的全部推理条目原文（JSON 数组字符串），按顺序回传 */
    val reasoningItemsJson: String = "",
    /** Anthropic 协议返回的思考块原文（JSON 数组字符串），带签名时一并回传 */
    val thinkingBlocksJson: String = "",
)

/**
 * 一轮请求的完整输入。
 *
 * 除了历史消息，还要带上可用的工具，以及本次回答里已经发生的多轮工具调用与结果；
 * 各协议回填工具结果的位置差别很大，统一用 [rounds] 描述，旧字段用于单轮兼容。
 */
data class AiTurn(
    val history: List<ChatMessage> = emptyList(),
    val tools: List<AiToolSpec> = emptyList(),
    /** 应用层组装好的完整系统提示词，空串表示本次请求不带系统消息 */
    val systemPrompt: String = "",
    val toolCalls: List<AiToolCall> = emptyList(),
    val toolResults: List<AiToolResult> = emptyList(),
    val rounds: List<AiToolRound> = emptyList(),
    /**
     * 已按会话收件箱现读并编码的图片，按附件编号与历史消息对应；消息库只存引用，
     * 不在持久化层写入 base64。非图像附件不进入此表。
     */
    val media: List<com.riolu.vpn.core.agent.multimodal.EncodedMedia> = emptyList(),
) {
    /** 把所有工具往返整理成按顺序排列的轮次，兼容只传单轮字段的调用方 */
    fun toolRounds(): List<AiToolRound> = if (rounds.isNotEmpty()) {
        rounds
    } else if (toolCalls.isNotEmpty()) {
        listOf(AiToolRound(calls = toolCalls, results = toolResults))
    } else {
        emptyList()
    }
}
