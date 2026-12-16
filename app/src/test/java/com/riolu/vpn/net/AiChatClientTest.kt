package com.riolu.vpn.net

import com.riolu.vpn.core.model.AiToolCall
import com.riolu.vpn.core.model.AiToolResult
import com.riolu.vpn.core.model.AiToolRound
import com.riolu.vpn.core.model.AiToolSpec
import com.riolu.vpn.core.model.AiTurn
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatRole
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiChatClientTest {

    private fun userMessage(text: String) = ChatMessage(
        id = "u1",
        role = ChatRole.User,
        createdAt = 1L,
        text = text,
    )

    private fun toolSpec() = AiToolSpec(
        name = "list_tools",
        title = "查看容器工具",
        description = "列出命令",
        parameters = JSONObject().put("type", "object").put("properties", JSONObject()),
    )

    @Test
    fun OpenAI多轮工具调用会回传思考内容() {
        val turn = AiTurn(
            history = listOf(userMessage("帮我写主页")),
            tools = listOf(toolSpec()),
            systemPrompt = "内置系统规则",
            rounds = listOf(
                AiToolRound(
                    text = "",
                    thinking = "先检查容器里有哪些命令，再写文件。",
                    calls = listOf(AiToolCall("c1", "list_tools", "{}")),
                    results = listOf(AiToolResult("c1", "list_tools", "可用工具：python3")),
                ),
                AiToolRound(
                    text = "继续下一步。",
                    thinking = "工具列表已经足够，现在创建文件。",
                    calls = listOf(AiToolCall("c2", "shell", "{\"command\":\"ls\"}")),
                    results = listOf(AiToolResult("c2", "shell", "index.html")),
                ),
            ),
        )
        val body = AiChatClient.buildOpenAiBody("mimo-v2.6-flash", turn)
        val messages = body.getJSONArray("messages")
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))

        val firstAssistant = messages.getJSONObject(2)
        assertEquals("assistant", firstAssistant.getString("role"))
        assertEquals("", firstAssistant.getString("content"))
        assertEquals("先检查容器里有哪些命令，再写文件。", firstAssistant.getString("reasoning_content"))
        assertEquals("c1", firstAssistant.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
        val firstTool = messages.getJSONObject(3)
        assertEquals("tool", firstTool.getString("role"))
        assertEquals("c1", firstTool.getString("tool_call_id"))
        assertTrue(firstTool.getString("content").contains("python3"))

        val secondAssistant = messages.getJSONObject(4)
        assertEquals("继续下一步。", secondAssistant.getString("content"))
        assertEquals("工具列表已经足够，现在创建文件。", secondAssistant.getString("reasoning_content"))
        assertEquals("c2", secondAssistant.getJSONArray("tool_calls").getJSONObject(0).getString("id"))
    }

    @Test
    fun 没有思考内容时不伪造reasoning字段() {
        val turn = AiTurn(
            history = listOf(userMessage("看看目录")),
            tools = listOf(toolSpec()),
            systemPrompt = "内置系统规则",
            rounds = listOf(
                AiToolRound(
                    calls = listOf(AiToolCall("c1", "list_tools", "{}")),
                    results = listOf(AiToolResult("c1", "list_tools", "可用工具")),
                ),
            ),
        )
        val body = AiChatClient.buildOpenAiBody("gpt-4o-mini", turn)
        val assistant = body.getJSONArray("messages").getJSONObject(2)
        assertFalse(assistant.has("reasoning_content"))
    }

    @Test
    fun MiMo响应接口也会保留推理内容() {
        val turn = AiTurn(
            history = listOf(userMessage("写主页")),
            tools = listOf(toolSpec()),
            systemPrompt = "内置系统规则",
            rounds = listOf(
                AiToolRound(
                    thinking = "先确认目录内容。",
                    calls = listOf(AiToolCall("c1", "list_tools", "{}")),
                    results = listOf(AiToolResult("c1", "list_tools", "目录")),
                ),
            ),
        )
        val body = AiChatClient.buildResponsesBody("mimo-v2.6-flash", turn)
        assertTrue(body.has("instructions"))
        val input = body.getJSONArray("input")
        val reasoning = (0 until input.length())
            .map { input.getJSONObject(it) }
            .firstOrNull { it.optString("type") == "reasoning" }
        assertTrue(reasoning != null)
        assertEquals("先确认目录内容。", reasoning!!.getJSONArray("content").getJSONObject(0).getString("text"))
        val call = (0 until input.length())
            .map { input.getJSONObject(it) }
            .firstOrNull { it.optString("type") == "function_call" }
        assertTrue(call != null)
        assertEquals("c1", call!!.getString("call_id"))
    }

    @Test
    fun 普通聊天传入系统提示时也会注入() {
        val turn = AiTurn(
            history = listOf(userMessage("你好")),
            systemPrompt = "你是手机内置容器里的助手",
        )
        val body = AiChatClient.buildOpenAiBody("mimo-v2.6-flash", turn)
        val messages = body.getJSONArray("messages")
        val first = messages.getJSONObject(0)
        assertEquals("system", first.getString("role"))
        assertEquals("你是手机内置容器里的助手", first.getString("content"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
    }

    @Test
    fun 未传系统提示时不注入系统消息() {
        val turn = AiTurn(history = listOf(userMessage("你好")))
        val body = AiChatClient.buildOpenAiBody("mimo-v2.6-flash", turn)
        val first = body.getJSONArray("messages").getJSONObject(0)
        assertEquals("user", first.getString("role"))
    }
}