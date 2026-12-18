package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatAttachment

/**
 * 附件卡片可见动作与发送准入的状态决策。
 *
 * 纯函数、不依赖 Android 框架，便于在本地单测中覆盖重试、导入与发送阻断的判断。
 */
object AttachmentActionPolicy {

    /** 仍在接收或预处理：还不能随消息发送 */
    private val INFLIGHT = setOf(AttachmentStatus.RECEIVING, AttachmentStatus.SAVED, AttachmentStatus.PREPROCESSING)

    /** 失败或取消：附件不可用，不能伪装成已发送 */
    private val UNUSABLE = setOf(AttachmentStatus.FAILED, AttachmentStatus.CANCELLED)

    fun isInflight(status: String): Boolean = status in INFLIGHT

    fun isUnusable(status: String): Boolean = status in UNUSABLE

    /** 发送准入：返回阻断原因；null 表示附件可随本轮消息发送 */
    fun gate(attachments: List<ChatAttachment>): String? {
        val inflight = attachments.firstOrNull { isInflight(it.status) }
        if (inflight != null) return "附件「${inflight.originalName}」还在接收或处理中，请稍候再发送。"
        val unusable = attachments.firstOrNull { isUnusable(it.status) }
        if (unusable != null) return "附件「${unusable.originalName}」处于失败或取消状态，无法随消息发送。"
        return null
    }

    /** 拼接给模型的用户文本：正文之外附上附件编号与可用工具说明 */
    fun userPromptText(text: String, attachments: List<ChatAttachment>): String {
        if (attachments.isEmpty()) return text
        val block = attachments.joinToString("\n") { it.toPromptLine() }
        return listOf(text.ifBlank { null }, block).filterNotNull().joinToString("\n\n")
    }

    private fun ChatAttachment.toPromptLine(): String = buildString {
        append("[附件 $id] $originalName")
        if (mainType.isNotBlank() || size > 0L) {
            append("（")
            append(listOfNotNull(mainType.ifBlank { null }, size.takeIf { it > 0 }?.let { "$it 字节" }).joinToString("，"))
            append("）")
        }
        append("。可用 attachment_inspect 查看元信息，attachment_extract 读取正文副本。")
    }


    /** 失败状态是否还能凭保留的 Uri 重试；Uri 已随进程结束/跨进程失效时只能提示重新选择 */
    fun canRetry(status: String, retainedUri: Boolean): Boolean =
        status == AttachmentStatus.FAILED && retainedUri

    /** 无保留 Uri 时，失败卡片是否应提示“请重新选择文件”，而不是假装可重试 */
    fun needsReselection(status: String, retainedUri: Boolean): Boolean =
        status == AttachmentStatus.FAILED && !retainedUri

    /** 已识别且可理解（含部分可理解）的附件是否提供“导入工作区”入口 */
    fun canImport(status: String): Boolean =
        status == AttachmentStatus.UNDERSTANDABLE || status == AttachmentStatus.PARTIAL
}
