package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatAttachment

/**
 * 历史消息里的附件引用与所属消息。
 *
 * 收件箱记录缺失时，消息引用本身仍在历史记录中，用于在清单与详情里形成可追溯的影子占位项；
 * 影子项不带原件路径，不能直接提取或导入。
 */
data class ShadowRef(
    val messageId: String,
    val attachment: ChatAttachment,
)
