package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 当前轮内存附件引用的会话隔离回归：
 * 本轮引用只对绑定会话可见，其他会话读不到；会话标识为空时不对外透出。
 */
class TurnRefsTest {

    private fun ref(messageId: String, attachmentId: String) = ShadowRef(
        messageId = messageId,
        attachment = ChatAttachment(
            id = attachmentId,
            originalName = "长截图.jpg",
            mainType = "image",
            mime = "image/jpeg",
            size = 4_300_000L,
            status = "partial",
        ),
    )

    @Test
    fun 绑定会话内能看到本轮引用() {
        val turn = TurnRefs("conv-a", listOf(ref("m1", "att-1")))
        val visible = turn.visibleTo("conv-a")
        assertEquals(1, visible.size)
        assertEquals("att-1", visible.first().attachment.id)
    }

    @Test
    fun 其他会话读不到本轮引用() {
        val turn = TurnRefs("conv-a", listOf(ref("m1", "att-1")))
        assertTrue(turn.visibleTo("conv-b").isEmpty())
        assertTrue(turn.visibleTo("default").isEmpty())
    }

    @Test
    fun 会话标识为空时引用不对外透出() {
        val turn = TurnRefs("", listOf(ref("m1", "att-1")))
        assertTrue(turn.visibleTo("conv-a").isEmpty())
    }
}
