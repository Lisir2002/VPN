package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatAttachment

/**
 * 收件箱记录缺失时，由历史消息引用构建影子占位记录的纯逻辑。
 *
 * 影子项保留 id、原始名、主类型、MIME、大小、来源消息与降级/可提取状态；不带原件路径，
 * 不能直接提取或导入。列表与详情据此标注“历史引用/记录缺失”，提示用户重新选择。
 */
object AttachmentShadows {

    private const val MISSING_REASON =
        "收件箱记录缺失：原件可能来自历史 default 目录或已被清理，无法定位"

    fun fromRef(conversationId: String, ref: ShadowRef): AttachmentRecord {
        val a: ChatAttachment = ref.attachment
        return AttachmentRecord(
            id = a.id,
            originalName = a.originalName,
            storageName = "",
            relativePath = "",
            mime = a.mime,
            mainType = a.mainType,
            size = a.size,
            status = a.status.ifBlank { AttachmentStatus.PARTIAL },
            conversationId = conversationId,
            messageId = ref.messageId,
            products = emptyMap(),
            error = "",
            missing = true,
            missingReason = MISSING_REASON,
            extractable = false,
        )
    }
}
