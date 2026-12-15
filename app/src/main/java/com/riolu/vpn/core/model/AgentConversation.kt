package com.riolu.vpn.core.model

/**
 * 对话列表里的一条 agent 对话摘要。
 *
 * [order] 是同一分组内的手动顺序，越小越靠前；置顶组永远排在非置顶组前面。
 * 消息正文等接入对话页时再补。
 */
data class AgentConversation(
    val id: String,
    val title: String,
    val preview: String = "",
    val updatedAt: Long,
    val pinned: Boolean = false,
    val order: Long = 0L,
)
