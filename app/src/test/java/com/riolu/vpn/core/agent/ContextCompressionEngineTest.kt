package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.model.ConversationContextSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompressionEngineTest {

    private fun msg(id: String, role: ChatRole, text: String) = ChatMessage(
        id = id,
        role = role,
        createdAt = id.hashCode().toLong(),
        text = text,
    )

    @Test
    fun 估算中文与英文token并计入消息开销() {
        assertTrue(ContextCompressionEngine.estimateTokens("你好世界") >= 4)
        assertTrue(ContextCompressionEngine.estimateTokens("hello world this is a test") > 0)
        assertEquals(0, ContextCompressionEngine.estimateTokens("   "))
        assertTrue(ContextCompressionEngine.estimateHistoryTokens(listOf(msg("1", ChatRole.User, "你好"))) > 6)
    }

    @Test
    fun 未达阈值时自动规划不触发() {
        val history = (1..6).map { msg("m$it", if (it % 2 == 0) ChatRole.Assistant else ChatRole.User, "普通对话内容第 $it 条") }
        assertNull(ContextCompressionEngine.plan(history, null))
    }

    @Test
    fun 消息数达到六十条自动触发并保留最近消息() {
        val history = (1..60).map { index ->
            msg(
                "m$index",
                if (index % 2 == 0) ChatRole.Assistant else ChatRole.User,
                if (index == 1) "我喜欢喝美式咖啡，请记住这个偏好。" else "第 $index 条讨论内容，已完成一部分工作。",
            )
        }
        val plan = ContextCompressionEngine.plan(history, null)
        assertNotNull(plan)
        plan!!
        assertTrue(plan.triggerReason.contains("60"))
        assertEquals(54, plan.compressedMessages)
        assertEquals(6, plan.history.size - 1)
        assertEquals(ContextCompressionEngine.SUMMARY_MESSAGE_ID, plan.history.first().id)
        assertTrue(plan.summary.contains("用户偏好与要求"))
        assertTrue(plan.summary.contains("美式咖啡"))
        assertTrue(plan.afterTokens < plan.beforeTokens)
    }

    @Test
    fun token达到阈值自动触发并压缩为结构化摘要() {
        val longText = "我们需要继续完成容器工具开发，已经完成 apk_tool 和 memory 工具，下一步检查上下文压缩阈值，注意保留用户偏好和关键路径 /var/lib/riolu/pgdata。".repeat(35)
        val history = (1..12).map { index ->
            msg("m$index", if (index % 2 == 0) ChatRole.Assistant else ChatRole.User, longText + " 分段$index")
        }
        val plan = ContextCompressionEngine.plan(history, null)
        assertNotNull(plan)
        plan!!
        assertTrue(plan.beforeTokens >= ContextCompressionEngine.AUTO_TRIGGER_TOKENS)
        assertTrue(plan.triggerReason.contains("token"))
        assertTrue(plan.summary.contains("【更早对话摘要】"))
        assertTrue(plan.summary.contains("用户偏好与要求") || plan.summary.contains("未决问题与下一步") || plan.summary.contains("已完成事项与产出"))
        assertTrue(ContextCompressionEngine.estimateTokens(plan.summary) <= ContextCompressionEngine.SUMMARY_MAX_TOKENS + 80)
    }

    @Test
    fun 主动调用可强制压缩并指定保留条数() {
        val history = (1..10).map { index ->
            msg(
                "m$index",
                if (index % 2 == 0) ChatRole.Assistant else ChatRole.User,
                "第 $index 条：用户希望保留中文回答，并且不要删除原始消息。",
            )
        }
        val plan = ContextCompressionEngine.plan(
            history = history,
            existing = null,
            focus = "中文回答",
            keepRecent = 2,
            force = true,
        )
        assertNotNull(plan)
        plan!!
        assertEquals("主动调用压缩工具", plan.triggerReason)
        assertEquals(8, plan.compressedMessages)
        assertEquals(2, plan.history.size - 1)
        assertTrue(plan.summary.contains("关注重点：中文回答"))
    }

    @Test
    fun 再次压缩会继承旧摘要与覆盖范围且不会重复摘要消息() {
        val first = (1..8).map { index ->
            msg("a$index", if (index % 2 == 0) ChatRole.Assistant else ChatRole.User, "第一轮内容 $index：我喜欢喝美式咖啡，已经完成登录模块。")
        }
        val plan1 = ContextCompressionEngine.plan(first, null, keepRecent = 2, force = true)
        assertNotNull(plan1)
        plan1!!
        val summary1 = ConversationContextSummary(
            text = plan1.summary,
            coveredIds = plan1.coveredIds,
            updatedAt = 1L,
            originalTokens = plan1.beforeTokens,
            compressedTokens = plan1.afterTokens,
        )
        val applied1 = ContextCompressionEngine.applySummary(first, summary1)
        assertEquals(1, applied1.count { it.id == ContextCompressionEngine.SUMMARY_MESSAGE_ID })
        val again = ContextCompressionEngine.applySummary(applied1, summary1)
        assertEquals(1, again.count { it.id == ContextCompressionEngine.SUMMARY_MESSAGE_ID })

        val extended = first + (9..14).map { index ->
            msg("b$index", if (index % 2 == 0) ChatRole.Assistant else ChatRole.User, "第二轮内容 $index：下一步修复终端输出，路径 /data/env/rootfs。")
        }
        val plan2 = ContextCompressionEngine.plan(extended, summary1, keepRecent = 2, force = true)
        assertNotNull(plan2)
        plan2!!
        assertTrue(plan2.coveredIds.size > summary1.coveredIds.size)
        assertTrue(plan2.summary.contains("既有背景摘要"))
        assertTrue(plan2.summary.contains("美式咖啡") || plan2.summary.contains("登录模块"))
    }

    @Test
    fun 消息太少时主动压缩返回空() {
        val short = listOf(
            msg("1", ChatRole.User, "你好"),
            msg("2", ChatRole.Assistant, "你好，有什么可以帮你？"),
        )
        assertNull(ContextCompressionEngine.plan(short, null, force = true))
        val three = short + msg("3", ChatRole.User, "再来一条消息")
        assertNull(ContextCompressionEngine.plan(three, null, force = true))
    }
}
