package com.riolu.vpn.core.agent

/**
 * 当前轮尚未持久化的内存消息附件引用，按会话隔离暂存。
 *
 * 消息落盘发生在整轮结束之后，运行期间收件箱与历史消息都看不到本轮引用；这里只对绑定会话
 * 透出引用，其他会话或会话标识为空时一律不可见，避免跨会话串读。
 */
data class TurnRefs(
    val conversationId: String,
    val refs: List<ShadowRef>,
) {
    fun visibleTo(conv: String): List<ShadowRef> =
        if (conversationId.isNotBlank() && conversationId == conv) refs else emptyList()
}
