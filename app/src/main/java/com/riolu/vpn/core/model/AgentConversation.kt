package com.riolu.vpn.core.model

/**
 * 对话列表里的一条 agent 对话摘要。
 *
 * [order] 是同一分组内的手动顺序，越小越靠前；置顶组永远排在非置顶组前面。
 * [builtIn] 标记内置演示对话：固定在列表最前，不能重命名、置顶、删除或拖动。
 */
data class AgentConversation(
    val id: String,
    val title: String,
    val preview: String = "",
    val updatedAt: Long,
    val pinned: Boolean = false,
    val order: Long = 0L,
    val builtIn: Boolean = false,
    val workspaceId: String = WorkspaceDefaults.DEFAULT_ID,
)
