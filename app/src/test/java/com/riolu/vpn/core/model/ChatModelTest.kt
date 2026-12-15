package com.riolu.vpn.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatModelTest {

    @Test
    fun 演示对话包含完整过程与正式回复() {
        assertEquals("对话流演示", DemoConversation.conversation.title)
        assertTrue(DemoConversation.conversation.builtIn)
        assertTrue(DemoConversation.conversation.pinned)
        val assistant = DemoConversation.messages.last { it.role == ChatRole.Assistant }
        val segments = assistant.blocks.filterIsInstance<ChatBlock.Segment>()
        assertEquals(3, segments.size)
        assertEquals(2, assistant.blocks.filterIsInstance<ChatBlock.Operations>().size)
        assertEquals(ChatReplyKind.Intermediate, segments[0].reply?.kind)
        assertEquals(ChatReplyKind.Intermediate, segments[1].reply?.kind)
        val finalReply = segments.last().reply!!
        assertEquals(ChatReplyKind.Final, finalReply.kind)
        assertTrue(finalReply.text.contains("\$\$"))
        assertTrue(finalReply.text.contains("```python"))
        assertTrue(finalReply.text.contains("\$I"))
    }

    @Test
    fun 选出第一家已启用且选好默认模型的供应商() {
        val providers = listOf(
            AiProvider(id = "a", name = "停用", enabled = false, defaultModel = "m1"),
            AiProvider(id = "b", name = "未选模型", enabled = true),
            AiProvider(id = "c", name = "可用", enabled = true, defaultModel = "  gpt-4o  "),
        )
        val active = activeAiChat(providers)
        assertEquals("c", active?.provider?.id)
        assertEquals("gpt-4o", active?.model)
        assertNull(activeAiChat(providers.take(2)))
    }

    @Test
    fun 正式回复优先取最后一段Final() {
        val message = ChatMessage(
            id = "a",
            role = ChatRole.Assistant,
            blocks = listOf(
                ChatBlock.Segment(id = "s1", reply = ChatReply("中间", ChatReplyKind.Intermediate)),
                ChatBlock.Segment(id = "s2", reply = ChatReply("最终", ChatReplyKind.Final)),
            ),
        )
        assertEquals("最终", message.finalReplyText())
    }
}
