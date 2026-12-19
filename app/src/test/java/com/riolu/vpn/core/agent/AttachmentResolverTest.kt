package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 附件解析来源标注与会话隔离回归：
 * 收件箱原件、本轮内存引用、历史影子、切片产物分别标注命中来源；
 * 跨会话与 default 上下文读不到真实会话记录。
 */
class AttachmentResolverTest {

    private fun tempRoot(): File =
        File(System.getProperty("java.io.tmpdir"), "attach-resolver-${System.nanoTime()}").apply { mkdirs() }

    private fun ref(messageId: String, attachmentId: String, name: String = "长截图.jpg") = ShadowRef(
        messageId = messageId,
        attachment = ChatAttachment(
            id = attachmentId,
            originalName = name,
            mainType = "image",
            mime = "image/jpeg",
            size = 4_300_000L,
            status = "partial",
        ),
    )

    @Test
    fun 收件箱记录标注来源且原件存在() {
        val inbox = AttachmentInbox(tempRoot())
        val record = inbox.ingest(
            conversationId = "conv-a",
            messageId = "m1",
            originalName = "photo.jpg",
            declaredMime = "image/jpeg",
            source = "x".toByteArray().inputStream(),
            workspaceId = "ws-1",
        )
        val resolver = AttachmentResolver(inbox)
        val resolved = resolver.resolve(record.id, "conv-a", emptyList(), emptyList())
        assertEquals("收件箱", resolved?.source)
        assertTrue(resolved?.fileExists == true)
    }

    @Test
    fun 本轮引用与历史影子分别标注且原件缺失() {
        val inbox = AttachmentInbox(tempRoot())
        val resolver = AttachmentResolver(inbox)
        val turn = ref("m1", "att-turn")
        val persisted = ref("m2", "att-old")

        val turnResolved = resolver.resolve("att-turn", "conv-a", listOf(turn), listOf(persisted))
        assertEquals("本轮引用", turnResolved?.source)
        assertFalse(turnResolved?.fileExists == true)

        val shadow = resolver.resolve("att-old", "conv-a", listOf(turn), listOf(persisted))
        assertEquals("历史影子", shadow?.source)
        assertFalse(shadow?.fileExists == true)
    }

    @Test
    fun 其他会话与default上下文读不到收件箱记录和本轮引用() {
        val inbox = AttachmentInbox(tempRoot())
        val record = inbox.ingest(
            conversationId = "conv-a",
            messageId = "m1",
            originalName = "photo.jpg",
            declaredMime = "image/jpeg",
            source = "x".toByteArray().inputStream(),
            workspaceId = "ws-1",
        )
        val resolver = AttachmentResolver(inbox)
        val turn = ref("m1", "att-turn")

        assertNull(resolver.resolve(record.id, "conv-b", emptyList(), emptyList()))
        assertNull(resolver.resolve("att-turn", "conv-b", emptyList(), emptyList()))
        assertNull(resolver.resolve(record.id, "default", emptyList(), emptyList()))
        assertNull(resolver.resolve("att-turn", "default", emptyList(), emptyList()))
    }

    @Test
    fun 列表合并收件箱本轮引用与历史影子并去重() {
        val inbox = AttachmentInbox(tempRoot())
        val record = inbox.ingest(
            conversationId = "conv-a",
            messageId = "m1",
            originalName = "photo.jpg",
            declaredMime = "image/jpeg",
            source = "x".toByteArray().inputStream(),
            workspaceId = "ws-1",
        )
        val resolver = AttachmentResolver(inbox)
        val turn = ref("m1", "att-turn")
        val persisted = ref("m2", "att-old")

        val list = resolver.list("conv-a", listOf(turn), listOf(persisted))
        assertEquals(3, list.size)
        assertEquals("收件箱", list.first { it.record.id == record.id }.source)
        assertEquals("本轮引用", list.first { it.record.id == "att-turn" }.source)
        assertEquals("历史影子", list.first { it.record.id == "att-old" }.source)
    }
}
