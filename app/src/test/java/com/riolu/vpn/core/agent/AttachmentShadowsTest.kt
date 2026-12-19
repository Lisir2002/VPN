package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 历史引用在收件箱记录缺失时的影子占位一致性回归 */
class AttachmentShadowsTest {

    private fun ref(messageId: String) = ShadowRef(
        messageId = messageId,
        attachment = ChatAttachment(
            id = "att-9",
            originalName = "日志长截图.png",
            mainType = "image",
            mime = "image/png",
            size = 4_120_000L,
            status = "partial",
        ),
    )

    @Test
    fun 影子记录保留引用元信息并标注缺失不可提取() {
        val record = AttachmentShadows.fromRef("conv-a", ref("m42"))
        assertEquals("att-9", record.id)
        assertEquals("日志长截图.png", record.originalName)
        assertEquals("image", record.mainType)
        assertEquals("image/png", record.mime)
        assertEquals(4_120_000L, record.size)
        assertEquals("m42", record.messageId)
        assertEquals("conv-a", record.conversationId)
        assertTrue(record.missing)
        assertTrue(record.missingReason.isNotBlank())
        assertFalse(record.extractable)
        assertTrue(record.relativePath.isEmpty())
        assertTrue(record.products.isEmpty())
    }

    @Test
    fun 影子记录编码解码后保留缺失状态与可提取标记() {
        val original = AttachmentShadows.fromRef("conv-a", ref("m42"))
        val restored = AttachmentRecord.decode(original.encode())
        assertEquals(original.id, restored.id)
        assertEquals(original.missing, restored.missing)
        assertEquals(original.missingReason, restored.missingReason)
        assertEquals(original.extractable, restored.extractable)
        assertEquals(original.messageId, restored.messageId)
    }

    @Test
    fun 影子记录归属当前会话不跨会话迁移() {
        val shadowA = AttachmentShadows.fromRef("conv-a", ref("m42"))
        val shadowB = AttachmentShadows.fromRef("conv-b", ref("m42"))
        assertEquals("conv-a", shadowA.conversationId)
        assertEquals("conv-b", shadowB.conversationId)
        // 影子项只作为当前会话历史引用展示，不复制到别的会话收件箱
        assertFalse(shadowA.extractable)
    }
}
