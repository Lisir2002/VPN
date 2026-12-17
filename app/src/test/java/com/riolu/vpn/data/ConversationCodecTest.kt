package com.riolu.vpn.data

import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.core.model.WorkspaceDefaults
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
                order = 3L,
            ),
            AgentConversation(id = "b", title = "订阅节点推荐", updatedAt = 1765700000000L, order = -2L),
            AgentConversation(id = "c", title = "项目二", updatedAt = 1765600000000L, order = 1L, workspaceId = "ws-2"),
        )
        val encoded = ConversationCodec.encode(list)
        assertEquals(list, ConversationCodec.decode(encoded))
    }

    @Test
    fun sortPutsPinnedFirstThenManualOrder() {
        val list = listOf(
            AgentConversation(id = "p2", title = "置顶二", updatedAt = 10L, pinned = true, order = 5L),
            AgentConversation(id = "plain2", title = "普通二", updatedAt = 30L, order = 2L),
            AgentConversation(id = "p1", title = "置顶一", updatedAt = 20L, pinned = true, order = 1L),
            AgentConversation(id = "plain1", title = "普通一", updatedAt = 40L, order = 0L),
        )
        val sorted = ConversationCodec.sort(list)
        assertEquals(listOf("p1", "p2", "plain1", "plain2"), sorted.map { it.id })
    }

    @Test
    fun sortFallsBackToUpdatedAtWhenOrderTies() {
        val older = AgentConversation(id = "old", title = "旧", updatedAt = 100L, order = 1L)
        val newer = AgentConversation(id = "new", title = "新", updatedAt = 200L, order = 1L)
        assertEquals(listOf("new", "old"), ConversationCodec.sort(listOf(older, newer)).map { it.id })
    }

    @Test
    fun decodeFallsBackToEmptyOnBrokenJson() {
        assertTrue(ConversationCodec.decode(null).isEmpty())
        assertTrue(ConversationCodec.decode("").isEmpty())
        assertTrue(ConversationCodec.decode("{不是数组").isEmpty())
    }

    @Test
    fun decodeSkipsRowsWithoutIdAndFillsDefaults() {
        val raw = """[
            {"id":"","title":"没有 id"},
            {"id":"ok","title":"   ","updatedAt":123},
            {"id":"two","title":"第二条","preview":"内容","updatedAt":456,"pinned":true,"order":7}
        ]"""
        val list = ConversationCodec.decode(raw)
        assertEquals(2, list.size)
        assertEquals("ok", list[0].id)
        assertEquals(ConversationCodec.DEFAULT_TITLE, list[0].title)
        assertEquals(123L, list[0].updatedAt)
        assertEquals(false, list[0].pinned)
        // 没有 order 的老数据按更新时间倒序还原：order = -updatedAt
        assertEquals(-123L, list[0].order)
        assertEquals(WorkspaceDefaults.DEFAULT_ID, list[0].workspaceId)
        assertEquals("第二条", list[1].title)
        assertEquals("内容", list[1].preview)
        assertTrue(list[1].pinned)
        assertEquals(7L, list[1].order)
    }

    @Test
    fun reorderRewritesOrdersByGivenSequence() {
        val list = listOf(
            AgentConversation(id = "a", title = "甲", updatedAt = 1L, order = 0L),
            AgentConversation(id = "b", title = "乙", updatedAt = 2L, order = 1L),
            AgentConversation(id = "c", title = "丙", updatedAt = 3L, order = 2L),
            AgentConversation(id = "hidden", title = "未参与", updatedAt = 4L, order = 9L),
        )
        val reordered = ConversationCodec.reorder(list, listOf("c", "a", "b"))
        val orders = reordered.associate { it.id to it.order }
        assertEquals(mapOf("c" to 0L, "a" to 1L, "b" to 2L, "hidden" to 9L), orders)
    }
}
