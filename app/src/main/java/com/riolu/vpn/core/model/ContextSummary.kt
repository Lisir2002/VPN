package com.riolu.vpn.core.model

/**
 * 某个对话已经完成上下文压缩后的结果。
 *
 * [coveredIds] 是被摘要替代的原始消息 id，后续拼装模型上下文时这些消息不再逐条发送，
 * 只发送 [text] 摘要与最近未被覆盖的消息；界面上的原始消息保持不变。
 */
data class ConversationContextSummary(
    val text: String,
    val coveredIds: List<String>,
    val updatedAt: Long = 0L,
    val originalTokens: Int = 0,
    val compressedTokens: Int = 0,
) {
    /** 拼接后发给模型的摘要文本 */
    fun asContextText(): String =
        "[上下文摘要 · 已压缩 " + coveredIds.size + " 条更早消息]\n" + text.trim()
}
