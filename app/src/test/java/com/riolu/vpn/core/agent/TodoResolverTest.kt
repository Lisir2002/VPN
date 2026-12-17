package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatBlock
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatOp
import com.riolu.vpn.core.model.ChatOpState
import com.riolu.vpn.core.model.ChatRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TodoResolverTest {

    private val items = listOf(
        TodoItem("调研方案", "completed"),
        TodoItem("实现卡片", "in_progress"),
        TodoItem("补测试", "pending"),
    )

    private fun todoOp(state: ChatOpState = ChatOpState.Done, output: String? = null): ChatOp {
        val args = """
            {"action":"write","explanation":"拆成三步","items":[
              {"content":"调研方案","status":"completed"},
              {"content":"实现卡片","status":"in_progress"},
              {"content":"补测试","status":"pending"}
            ]}
        """.trimIndent()
        return ChatOp(
            id = "op-1",
            name = "todo",
            state = state,
            args = args,
            output = output ?: ("任务清单已更新。\n" + TodoList.render(items, "拆成三步")),
        )
    }

    private fun assistantMessage(vararg ops: ChatOp): ChatMessage = ChatMessage(
        id = "msg-1",
        role = ChatRole.Assistant,
        blocks = listOf(ChatBlock.Operations(id = "ops-1", items = ops.toList())),
    )

    @Test
    fun 从已完成调用还原清单() {
        val state = TodoResolver.stateForOp(todoOp())
        assertNotNull(state)
        assertEquals(items, state!!.items)
        assertEquals("拆成三步", state.explanation)
    }

    @Test
    fun 执行中调用可用写入参数即时预览() {
        val state = TodoResolver.stateForOp(todoOp(state = ChatOpState.Running, output = ""))
        assertNotNull(state)
        assertEquals(3, state!!.items.size)
        assertEquals("in_progress", state.items[1].status)
    }

    @Test
    fun 失败调用不覆盖上一份有效清单() {
        val good = assistantMessage(todoOp())
        val failed = assistantMessage(
            todoOp(state = ChatOpState.Failed, output = "items 不合法"),
        ).copy(id = "msg-2")
        val state = TodoResolver.latest(listOf(good, failed))
        assertNotNull(state)
        assertEquals(items, state!!.items)
    }

    @Test
    fun 新一轮开始时旧完成清单不再挂在输入框上方() {
        val doneItems = listOf(
            TodoItem("调研", "completed"),
            TodoItem("实现", "completed"),
        )
        val doneOp = todoOp().copy(
            output = "任务清单已更新。\n" + TodoList.render(doneItems, ""),
        )
        val history = listOf(
            assistantMessage(doneOp),
            ChatMessage(id = "user-2", role = ChatRole.User, text = "新任务"),
            ChatMessage(id = "assistant-2", role = ChatRole.Assistant, blocks = emptyList()),
        )
        assertNull(TodoResolver.forComposer(history, generating = true))
        // 空闲时仍保留最后一次清单供回看
        assertNotNull(TodoResolver.forComposer(history, generating = false))
    }

    @Test
    fun 未完成清单在新一轮等待期间继续显示() {
        val history = listOf(
            assistantMessage(todoOp()),
            ChatMessage(id = "user-2", role = ChatRole.User, text = "继续"),
            ChatMessage(id = "assistant-2", role = ChatRole.Assistant, blocks = emptyList()),
        )
        val state = TodoResolver.forComposer(history, generating = true)
        assertNotNull(state)
        assertEquals(3, state!!.items.size)
    }
}
