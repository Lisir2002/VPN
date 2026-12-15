package com.riolu.vpn.core.model

/**
 * 对话列表里的一条 agent 对话摘要。
 *
 * 目前只保存列表展示与排序需要的字段，消息正文等接入对话页时再补。
 */
data class AgentConversation(
    val id: String,
    val title: String,
    val preview: String = "",
    val updatedAt: Long,
    val pinned: Boolean = false,
)
