package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentActionPolicyTest {

    @Test
    fun `失败且保留 Uri 时允许重试`() {
        assertTrue(AttachmentActionPolicy.canRetry(AttachmentStatus.FAILED, retainedUri = true))
        assertFalse(AttachmentActionPolicy.needsReselection(AttachmentStatus.FAILED, retainedUri = true))
    }

    @Test
    fun `失败但 Uri 已失效时提示重新选择而非假装可重试`() {
        assertFalse(AttachmentActionPolicy.canRetry(AttachmentStatus.FAILED, retainedUri = false))
        assertTrue(AttachmentActionPolicy.needsReselection(AttachmentStatus.FAILED, retainedUri = false))
    }

    @Test
    fun `非失败状态不提供重试`() {
        assertFalse(AttachmentActionPolicy.canRetry(AttachmentStatus.UNDERSTANDABLE, retainedUri = true))
        assertFalse(AttachmentActionPolicy.needsReselection(AttachmentStatus.PARTIAL, retainedUri = false))
    }

    @Test
    fun `可理解与部分可理解提供导入入口`() {
        assertTrue(AttachmentActionPolicy.canImport(AttachmentStatus.UNDERSTANDABLE))
        assertTrue(AttachmentActionPolicy.canImport(AttachmentStatus.PARTIAL))
    }

    @Test
    fun `接收中失败取消状态不提供导入入口`() {
        assertFalse(AttachmentActionPolicy.canImport(AttachmentStatus.RECEIVING))
        assertFalse(AttachmentActionPolicy.canImport(AttachmentStatus.FAILED))
        assertFalse(AttachmentActionPolicy.canImport(AttachmentStatus.CANCELLED))
    }

    private fun attachment(status: String, id: String = "att-1", name: String = "报告.pdf", size: Long = 2048L): ChatAttachment =
        ChatAttachment(id = id, originalName = name, mainType = "文档", mime = "application/pdf", size = size, status = status)

    @Test
    fun `已识别附件可随消息发送准入不阻断`() {
        assertNull(AttachmentActionPolicy.gate(listOf(attachment(AttachmentStatus.UNDERSTANDABLE))))
        assertNull(AttachmentActionPolicy.gate(listOf(attachment(AttachmentStatus.PARTIAL))))
    }

    @Test
    fun `接收处理中的附件阻断发送并给出原因`() {
        val reason = AttachmentActionPolicy.gate(listOf(attachment(AttachmentStatus.RECEIVING)))
        assertTrue(reason != null && reason.contains("报告.pdf"))
    }

    @Test
    fun `失败取消的附件阻断发送并给出原因`() {
        assertTrue(AttachmentActionPolicy.gate(listOf(attachment(AttachmentStatus.FAILED))) != null)
        assertTrue(AttachmentActionPolicy.gate(listOf(attachment(AttachmentStatus.CANCELLED))) != null)
    }

    @Test
    fun `正文与附件一并渲染为模型用户文本`() {
        val rendered = AttachmentActionPolicy.userPromptText("帮我看一下", listOf(attachment(AttachmentStatus.UNDERSTANDABLE)))
        assertTrue(rendered.contains("帮我看一下"))
        assertTrue(rendered.contains("[附件 att-1] 报告.pdf"))
        assertTrue(rendered.contains("文档"))
        assertTrue(rendered.contains("2048 字节"))
    }

    @Test
    fun `仅有附件无正文时仍渲染附件清单`() {
        val rendered = AttachmentActionPolicy.userPromptText("", listOf(attachment(AttachmentStatus.UNDERSTANDABLE, id = "att-2")))
        assertEquals("[附件 att-2] 报告.pdf（文档，2048 字节）。可用 attachment_inspect 查看元信息，attachment_extract 读取正文副本。", rendered)
    }

    @Test
    fun `无附件时原样返回正文`() {
        assertEquals("纯文本", AttachmentActionPolicy.userPromptText("纯文本", emptyList()))
    }
}
