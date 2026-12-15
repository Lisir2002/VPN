package com.riolu.vpn.data

import com.riolu.vpn.core.model.AgentConversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationCodecTest {

    @Test
    fun roundTripsAllFields() {
        val list = listOf(
            AgentConversation(
                id = "a",
                title = "排查连接问题",
                preview = "先看一下日志里报了什么",
                updatedAt = 1765800000000L,
                pinned = true,
            ),
            AgentConversation(id = "b", title = "订阅节点推荐", updatedAt = 1765700000000L),
        )
        val encoded = ConversationCodec.encode(list)
        assertEquals(list, ConversationCodec.decode(encoded))
    }

    @Test
    fun sortPutsPinnedFirstThenLatestUpdated() {
        val list = listOf(
            AgentConversation(id = "old", title = "旧对话", updatedAt = 100L),
            AgentConversation(id = "new", title = "新对话", updatedAt = 300L),
            AgentConversation(id = "pin", title = "置顶对话", updatedAt = 50L, pinned = true),
            AgentConversation(id = "pinNew", title = "置顶新", updatedAt = 200L, pinned = true),
        )
        val sorted = ConversationCodec.sort(list)
        assertEquals(listOf("pinNew", "pin", "new", "old"), sorted.map { it.id })
    }

    @Test
    fun decodeFallsBackToEmptyOnBrokenJson() {
        assertTrue(ConversationCodec.decode(null).isEmpty())
        assertTrue(ConversationCodec.decode("").isEmpty())
        assertTrue(ConversationCodec.decode("{不是数组").isEmpty())
    }

    @Test
    fun decodeSkipsRowsWithoutIdAndFillsDefaultTitle() {
        val raw = """[
            {"id":"","title":"没有 id"},
            {"id":"ok","title":"   ","updatedAt":123},
            {"id":"two","title":"第二条","preview":"内容","updatedAt":456,"pinned":true}
        ]"""
        val list = ConversationCodec.decode(raw)
        assertEquals(2, list.size)
        assertEquals("ok", list[0].id)
        assertEquals(ConversationCodec.DEFAULT_TITLE, list[0].title)
        assertEquals(123L, list[0].updatedAt)
        assertEquals(false, list[0].pinned)
        assertEquals("第二条", list[1].title)
        assertEquals("内容", list[1].preview)
        assertTrue(list[1].pinned)
    }
}
