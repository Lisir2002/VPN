package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 附件收件箱的会话隔离回归：附件只能在落盘时指定的会话目录内被读到，
 * 不能跨会话或 default 目录串读；记录持久化后保留所属工作区与会话标识。
 */
class AttachmentSessionTest {

    private fun tempRoot(): File =
        File(System.getProperty("java.io.tmpdir"), "attach-session-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun `附件落入指定会话目录且记录带回会话标识`() {
        val inbox = AttachmentInbox(tempRoot())
        val record = inbox.ingest(
            conversationId = "conv-a",
            messageId = "m1",
            originalName = "photo.jpg",
            declaredMime = "image/jpeg",
            source = "image-bytes".toByteArray().inputStream(),
            workspaceId = "ws-1",
        )
        assertEquals("conv-a", record.conversationId)
        assertEquals("ws-1", record.workspaceId)
        assertNotNull(inbox.get("conv-a", record.id))
        assertTrue(inbox.sourceFile("conv-a", record).isFile)
    }

    @Test
    fun `跨会话与 default 目录都读不到附件记录`() {
        val inbox = AttachmentInbox(tempRoot())
        val record = inbox.ingest(
            conversationId = "conv-a",
            messageId = "m1",
            originalName = "photo.jpg",
            declaredMime = "image/jpeg",
            source = "image-bytes".toByteArray().inputStream(),
            workspaceId = "ws-1",
        )

        assertNull(inbox.get("conv-b", record.id))
        assertNull(inbox.get("default", record.id))
        assertTrue(inbox.list("conv-a").size == 1)
        assertTrue(inbox.list("conv-b").isEmpty())
        assertFalse(inbox.sourceFile("conv-b", record).isFile)
    }

    @Test
    fun `两条会话的附件互不覆盖`() {
        val inbox = AttachmentInbox(tempRoot())
        val first = inbox.ingest(
            conversationId = "conv-a",
            messageId = "m1",
            originalName = "a.jpg",
            declaredMime = "image/jpeg",
            source = "aaa".toByteArray().inputStream(),
            workspaceId = "ws-1",
        )
        val second = inbox.ingest(
            conversationId = "conv-b",
            messageId = "m2",
            originalName = "b.jpg",
            declaredMime = "image/jpeg",
            source = "bbb".toByteArray().inputStream(),
            workspaceId = "ws-1",
        )

        assertNotNull(inbox.get("conv-a", first.id))
        assertNull(inbox.get("conv-b", first.id))
        assertNotNull(inbox.get("conv-b", second.id))
        assertNull(inbox.get("conv-a", second.id))
        assertEquals(1, inbox.list("conv-a").size)
        assertEquals(1, inbox.list("conv-b").size)
    }
}
