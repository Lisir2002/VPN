package com.riolu.vpn.net

import com.riolu.vpn.core.agent.multimodal.EncodedMedia
import com.riolu.vpn.core.agent.multimodal.MediaKind
import com.riolu.vpn.core.agent.multimodal.MediaMapping
import com.riolu.vpn.core.agent.multimodal.MediaTier
import com.riolu.vpn.core.model.AiToolCall
import com.riolu.vpn.core.model.AiToolResult
import com.riolu.vpn.core.model.AiToolRound
import com.riolu.vpn.core.model.AiToolSpec
import com.riolu.vpn.core.model.AiTurn
import com.riolu.vpn.core.model.ChatAttachment
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatRole
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import com.riolu.vpn.core.model.AiProtocol
import com.riolu.vpn.core.model.AiProvider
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
    fun Responses流式工具调用沿用call_id并在下一轮回传() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "event: response.output_item.added\n" +
                        "data: {\"type\":\"response.output_item.added\",\"item\":{\"id\":\"fc_item_1\",\"type\":\"function_call\",\"call_id\":\"call_real_1\",\"name\":\"write_file\",\"arguments\":\"\"}}\n\n" +
                        "event: response.function_call_arguments.delta\n" +
                        "data: {\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc_item_1\",\"delta\":\"{\\\"path\\\":\\\"index.html\\\"}\"}\n\n" +
                        "event: response.output_item.done\n" +
                        "data: {\"type\":\"response.output_item.done\",\"item\":{\"id\":\"fc_item_1\",\"type\":\"function_call\",\"call_id\":\"call_real_1\",\"name\":\"write_file\",\"arguments\":\"{\\\"path\\\":\\\"index.html\\\"}\"}}\n\n" +
                        "event: response.completed\n" +
                        "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"resp_1\",\"status\":\"completed\"}}\n\n",
                ),
        )
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "event: response.output_text.delta\n" +
                        "data: {\"type\":\"response.output_text.delta\",\"delta\":\"完成\"}\n\n" +
                        "event: response.completed\n" +
                        "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"resp_2\",\"status\":\"completed\"}}\n\n",
                ),
        )
        server.start()
        try {
            val provider = AiProvider(
                id = "mimo",
                name = "MiMo",
                apiKey = "test-key",
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                responseApi = true,
            )
            val baseTurn = AiTurn(
                history = listOf(userMessage("写主页")),
                systemPrompt = "规则",
            )
            val events = AiChatClient.stream(provider, "mimo-v2.6-flash", baseTurn).toList()
            val call = events.filterIsInstance<AiChatEvent.ToolCall>().single().call
            assertEquals("call_real_1", call.id)
            val progress = events.filterIsInstance<AiChatEvent.ToolCallProgress>().filter { it.name == "write_file" }
            assertTrue(progress.isNotEmpty())
            assertEquals("index.html", progress.last().pathHint)
            assertTrue(progress.last().argumentsLength > 0)
            assertTrue(events.indexOf(progress.first()) < events.indexOfFirst { it is AiChatEvent.ToolCall })
            server.takeRequest()

            val second = AiTurn(
                history = baseTurn.history,
                systemPrompt = "规则",
                rounds = listOf(
                    AiToolRound(
                        thinking = "先写文件。",
                        calls = listOf(call),
                        results = listOf(AiToolResult(call.id, call.name, "已写入")),
                    ),
                ),
            )
            AiChatClient.stream(provider, "mimo-v2.6-flash", second).toList()
            val body = JSONObject(server.takeRequest().body.readUtf8())
            val input = body.getJSONArray("input")
            val itemCall = (0 until input.length()).map { input.getJSONObject(it) }
                .first { it.optString("type") == "function_call" }
            val itemOutput = (0 until input.length()).map { input.getJSONObject(it) }
                .first { it.optString("type") == "function_call_output" }
            assertEquals("call_real_1", itemCall.getString("call_id"))
            assertEquals("call_real_1", itemOutput.getString("call_id"))
        } finally {
            server.shutdown()
        }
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

    @Test
    fun Responses完成事件缺少调用ID时不会覆盖已有call_id() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "event: response.output_item.added\n" +
                        "data: {\"type\":\"response.output_item.added\",\"item\":{\"id\":\"fc_item_2\",\"type\":\"function_call\",\"call_id\":\"call_real_2\",\"name\":\"write_file\",\"arguments\":\"\"}}\n\n" +
                        "event: response.function_call_arguments.delta\n" +
                        "data: {\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc_item_2\",\"delta\":\"{\\\"path\\\":\\\"a.html\\\"}\"}\n\n" +
                        "event: response.output_item.done\n" +
                        "data: {\"type\":\"response.output_item.done\",\"item\":{\"id\":\"fc_item_2\",\"type\":\"function_call\",\"name\":\"write_file\",\"arguments\":\"{\\\"path\\\":\\\"a.html\\\"}\"}}\n\n" +
                        "event: response.completed\n" +
                        "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"resp_2\",\"status\":\"completed\"}}\n\n",
                ),
        )
        server.start()
        try {
            val provider = AiProvider(
                id = "mimo2",
                name = "MiMo",
                apiKey = "test-key",
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                responseApi = true,
            )
            val events = AiChatClient.stream(
                provider,
                "mimo-v2.6-flash",
                AiTurn(history = listOf(userMessage("写页面")), systemPrompt = "规则"),
            ).toList()
            val call = events.filterIsInstance<AiChatEvent.ToolCall>().single().call
            assertEquals("call_real_2", call.id)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun Responses完成事件输出是工具调用与推理原文的权威来源() = runBlocking {
        val server = MockWebServer()
        val reasoningJson = "{\"id\":\"rs_1\",\"type\":\"reasoning\",\"summary\":[{\"type\":\"summary_text\",\"text\":\"思考\"}],\"content\":[{\"type\":\"reasoning_text\",\"text\":\"想一下\"}]}"
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "event: response.output_item.added\n" +
                        "data: {\"type\":\"response.output_item.added\",\"item\":{\"id\":\"fc_item_3\",\"type\":\"function_call\",\"call_id\":\"call_real_3\",\"name\":\"write_file\",\"arguments\":\"\"}}\n\n" +
                        "event: response.function_call_arguments.delta\n" +
                        "data: {\"type\":\"response.function_call_arguments.delta\",\"item_id\":\"fc_item_3\",\"delta\":\"{}\"}\n\n" +
                        "event: response.completed\n" +
                        "data: {\"type\":\"response.completed\",\"response\":{\"id\":\"resp_3\",\"status\":\"completed\",\"output\":[" +
                        reasoningJson + "," +
                        "{\"id\":\"fc_item_3\",\"type\":\"function_call\",\"call_id\":\"call_real_3\",\"name\":\"write_file\",\"arguments\":\"{\\\"path\\\":\\\"b.html\\\",\\\"content\\\":\\\"Hi\\\"}\"}]}}\n\n",
                ),
        )
        server.start()
        try {
            val provider = AiProvider(
                id = "mimo3",
                name = "MiMo",
                apiKey = "test-key",
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                responseApi = true,
            )
            val events = AiChatClient.stream(
                provider,
                "mimo-v2.6-flash",
                AiTurn(history = listOf(userMessage("写页面")), systemPrompt = "规则"),
            ).toList()
            val calls = events.filterIsInstance<AiChatEvent.ToolCall>()
            assertEquals(1, calls.size)
            assertEquals("call_real_3", calls.single().call.id)
            assertEquals("{\"path\":\"b.html\",\"content\":\"Hi\"}", calls.single().call.arguments)
            val reasoning = events.filterIsInstance<AiChatEvent.ReasoningItem>().last()
            assertEquals("rs_1", JSONObject(reasoning.raw).getString("id"))

            val turn = AiTurn(
                history = listOf(userMessage("写页面")),
                systemPrompt = "规则",
                rounds = listOf(
                    AiToolRound(
                        thinking = "想一下",
                        calls = listOf(calls.single().call),
                        results = listOf(AiToolResult(calls.single().call.id, "write_file", "已写入")),
                        reasoningItemJson = reasoning.raw,
                    ),
                ),
            )
            val body = AiChatClient.buildResponsesBody("mimo-v2.6-flash", turn)
            val input = body.getJSONArray("input")
            val itemReasoning = (0 until input.length())
                .map { input.getJSONObject(it) }
                .firstOrNull { it.optString("type") == "reasoning" }
            assertTrue(itemReasoning != null)
            assertEquals("rs_1", itemReasoning!!.getString("id"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun Anthropic思考块带签名原样回传() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody(
                    "event: content_block_start\n" +
                        "data: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"\"}}\n\n" +
                        "event: content_block_delta\n" +
                        "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"先写文件\"}}\n\n" +
                        "event: content_block_delta\n" +
                        "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\",\"signature\":\"sig_abc\"}}\n\n" +
                        "event: content_block_stop\n" +
                        "data: {\"type\":\"content_block_stop\",\"index\":0}\n\n" +
                        "event: content_block_start\n" +
                        "data: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"write_file\",\"input\":{}}}\n\n" +
                        "event: content_block_delta\n" +
                        "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"path\\\":\\\"index.html\\\"}\"}}\n\n" +
                        "event: content_block_stop\n" +
                        "data: {\"type\":\"content_block_stop\",\"index\":1}\n\n" +
                        "event: message_stop\n" +
                        "data: {\"type\":\"message_stop\"}\n\n",
                ),
        )
        server.start()
        try {
            val provider = AiProvider(
                id = "anth",
                name = "MiMo Anthropic",
                apiKey = "test-key",
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                protocol = AiProtocol.Anthropic,
            )
            val events = AiChatClient.stream(
                provider,
                "mimo-v2.6-flash",
                AiTurn(history = listOf(userMessage("写页面")), systemPrompt = "规则"),
            ).toList()
            val call = events.filterIsInstance<AiChatEvent.ToolCall>().single().call
            assertEquals("toolu_1", call.id)
            val block = events.filterIsInstance<AiChatEvent.ThinkingBlock>().single().raw
            assertEquals("sig_abc", JSONObject(block).getString("signature"))

            val body = AiChatClient.buildAnthropicBody(
                "mimo-v2.6-flash",
                AiTurn(
                    history = listOf(userMessage("写页面")),
                    systemPrompt = "规则",
                    rounds = listOf(
                        AiToolRound(
                            thinking = "先写文件",
                            calls = listOf(call),
                            results = listOf(AiToolResult(call.id, "write_file", "已写入")),
                            thinkingBlocksJson = "[" + block + "]",
                        ),
                    ),
                ),
            )
            val assistant = body.getJSONArray("messages").getJSONObject(1)
            val content = assistant.getJSONArray("content")
            assertEquals("thinking", content.getJSONObject(0).getString("type"))
            assertEquals("先写文件", content.getJSONObject(0).getString("thinking"))
            assertEquals("sig_abc", content.getJSONObject(0).getString("signature"))
            assertEquals("tool_use", content.getJSONObject(1).getString("type"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun OpenAI流式写文件参数期间持续推送进度() = runBlocking {
        val server = MockWebServer()
        val chunks = buildString {
            append("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_w1\",\"type\":\"function\",\"function\":{\"name\":\"write_file\",\"arguments\":\"{\\\"path\\\":\\\"index.html\\\",\\\"content\\\":\\\"\"}}]}}]}\n\n")
            repeat(5) { index ->
                append("data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"<section>段落$index 内容占位符占位符占位符</section>\"}}]}}]}\n\n")
            }
            append("data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n")
        }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(chunks))
        server.start()
        try {
            val provider = AiProvider(
                id = "relay",
                name = "Relay",
                apiKey = "k",
                baseUrl = server.url("/v1").toString().trimEnd('/'),
            )
            val events = AiChatClient.stream(
                provider,
                "mimo-v2.6-pro",
                AiTurn(history = listOf(userMessage("写主页")), systemPrompt = "规则"),
            ).toList()
            val progress = events.filterIsInstance<AiChatEvent.ToolCallProgress>()
            assertTrue(progress.size >= 2)
            assertEquals("write_file", progress.first().name)
            assertTrue(progress.any { it.pathHint == "index.html" })
            assertTrue(progress.zipWithNext().all { (a, b) -> b.argumentsLength >= a.argumentsLength })
            assertTrue(progress.last().argumentsLength > progress.first().argumentsLength)
            assertEquals(1, events.filterIsInstance<AiChatEvent.ToolCall>().size)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun 流式缺失工具调用ID时每次生成不同ID() = runBlocking {
        val server = MockWebServer()
        repeat(2) {
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(
                        "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"type\":\"function\",\"function\":{\"name\":\"write_file\",\"arguments\":\"{}\"}}]}}]}\n\n" +
                            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n",
                    ),
            )
        }
        server.start()
        try {
            val provider = AiProvider(
                id = "noid",
                name = "Relay",
                apiKey = "k",
                baseUrl = server.url("/v1").toString().trimEnd('/'),
            )
            val first = AiChatClient.stream(
                provider,
                "mimo-v2.6-flash",
                AiTurn(history = listOf(userMessage("一")), systemPrompt = "规则"),
            ).toList().filterIsInstance<AiChatEvent.ToolCall>().single().call.id
            val second = AiChatClient.stream(
                provider,
                "mimo-v2.6-flash",
                AiTurn(history = listOf(userMessage("二")), systemPrompt = "规则"),
            ).toList().filterIsInstance<AiChatEvent.ToolCall>().single().call.id
            assertTrue(first.isNotBlank())
            assertTrue(second.isNotBlank())
            assertTrue(first != second)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun MiMo空思考时仍回传reasoning_content字段() {
        val body = AiChatClient.buildOpenAiBody(
            "mimo-v2.6-pro",
            AiTurn(
                history = listOf(userMessage("写页面")),
                systemPrompt = "规则",
                rounds = listOf(
                    AiToolRound(
                        calls = listOf(AiToolCall("c1", "write_file", "{}")),
                        results = listOf(AiToolResult("c1", "write_file", "ok")),
                    ),
                ),
            ),
        )
        val assistant = body.getJSONArray("messages").getJSONObject(2)
        assertTrue(assistant.has("reasoning_content"))
        assertEquals("", assistant.getString("reasoning_content"))
    }

    @Test
    fun 工具切片与历史图片全部保留不限制图片总数() {
        val history = ChatMessage(
            id = "u1",
            role = ChatRole.User,
            createdAt = 1L,
            text = "看长图",
            attachments = listOf(ChatAttachment("att-1", "shot.jpg", "image", "image/jpeg", 1000L)),
        )
        val round = AiToolRound(
            calls = listOf(AiToolCall("c1", "code_execute", "{}")),
            results = listOf(
                AiToolResult(
                    "c1",
                    "code_execute",
                    "已切八块",
                    media = (1..8).map { toolImage("shot-s$it") },
                ),
            ),
        )
        val turn = AiTurn(
            history = listOf(history),
            tools = listOf(toolSpec()),
            systemPrompt = "规则",
            rounds = listOf(round),
            media = listOf(toolImage("att-1")),
        )
        val messages = AiChatClient.buildOpenAiBody("mimo-v2.6-flash", turn).getJSONArray("messages")
        var imageCount = 0
        for (i in 0 until messages.length()) {
            val content = messages.getJSONObject(i).optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                if (content.getJSONObject(j).optString("type") == "image_url") imageCount++
            }
        }
        assertEquals(9, imageCount)
        val lastUser = (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .last { it.optString("role") == "user" }
        val caption = lastUser.getJSONArray("content").getJSONObject(0).getString("text")
        assertTrue(caption.contains("shot-s8"))
        assertFalse(caption.contains("att-1"))
        val historyContent = messages.getJSONObject(1).getJSONArray("content")
        var historyImages = 0
        for (j in 0 until historyContent.length()) {
            if (historyContent.getJSONObject(j).optString("type") == "image_url") historyImages++
        }
        assertEquals(1, historyImages)
    }

    @Test
    fun 四协议请求都会附带工具结果里的切片图像() {
        val round = AiToolRound(
            calls = listOf(AiToolCall("c1", "code_execute", "{}")),
            results = listOf(
                AiToolResult(
                    "c1",
                    "code_execute",
                    "已切两块",
                    media = listOf(toolImage("shot-s1"), toolImage("shot-s2")),
                ),
            ),
        )
        val turn = AiTurn(
            history = listOf(userMessage("看这张长图")),
            tools = listOf(toolSpec()),
            systemPrompt = "规则",
            rounds = listOf(round),
        )

        val chatMessages = AiChatClient.buildOpenAiBody("mimo-v2.6-flash", turn).getJSONArray("messages")
        val chatUser = (0 until chatMessages.length())
            .map { chatMessages.getJSONObject(it) }
            .last { it.optString("role") == "user" }
        val chatBlocks = chatUser.getJSONArray("content")
        assertEquals(2, (0 until chatBlocks.length()).count { chatBlocks.getJSONObject(it).optString("type") == "image_url" })

        val responses = AiChatClient.buildResponsesBody("mimo-v2.6-flash", turn).getJSONArray("input")
        val responseContent = (0 until responses.length())
            .map { responses.getJSONObject(it) }
            .mapNotNull { it.optJSONArray("content") }
            .first { content -> (0 until content.length()).any { content.getJSONObject(it).optString("type") == "input_image" } }
        assertEquals(2, (0 until responseContent.length()).count { responseContent.getJSONObject(it).optString("type") == "input_image" })

        val anthropicMessages = AiChatClient.buildAnthropicBody("mimo-v2.6-flash", turn).getJSONArray("messages")
        val anthropicUser = (0 until anthropicMessages.length())
            .map { anthropicMessages.getJSONObject(it) }
            .last { it.optString("role") == "user" }
        val resultBlock = anthropicUser.getJSONArray("content").getJSONObject(0)
        assertEquals("tool_result", resultBlock.getString("type"))
        val resultContent = resultBlock.getJSONArray("content")
        assertEquals(2, (0 until resultContent.length()).count { resultContent.getJSONObject(it).optString("type") == "image" })

        val geminiContents = AiChatClient.buildGeminiBody("gemini-2.5-flash", turn).getJSONArray("contents")
        val geminiUser = (0 until geminiContents.length())
            .map { geminiContents.getJSONObject(it) }
            .last { it.optString("role") == "user" }
        val parts = geminiUser.getJSONArray("parts")
        val functionIndex = (0 until parts.length()).first { parts.getJSONObject(it).has("functionResponse") }
        val firstImageIndex = (0 until parts.length()).first { parts.getJSONObject(it).has("inlineData") }
        assertTrue(firstImageIndex > functionIndex)
        assertEquals(2, (0 until parts.length()).count { parts.getJSONObject(it).has("inlineData") })
        assertTrue(parts.toString().contains("shot-s1"))
    }

    @Test
    fun 长图首屏预览在图注中标注为部分预览并给出续取指引() {
        val history = ChatMessage(
            id = "u1",
            role = ChatRole.User,
            createdAt = 1L,
            text = "看这张长截图",
            attachments = listOf(ChatAttachment("att-long", "长截图.jpg", "image", "image/jpeg", 8000L)),
        )
        val cover = EncodedMedia(
            id = "att-long",
            originalName = "长截图.jpg",
            mimeType = "image/jpeg",
            base64 = "QUJD",
            kind = MediaKind.IMAGE,
            width = 1080,
            height = 1536,
            tier = MediaTier.COVER,
            mapping = MediaMapping(1080, 32360, 0, 0, 1080, 1536, 1f, partial = true),
        )
        val turn = AiTurn(
            history = listOf(history),
            tools = listOf(toolSpec()),
            systemPrompt = "规则",
            rounds = emptyList(),
            media = listOf(cover),
        )
        val messages = AiChatClient.buildOpenAiBody("mimo-v2.6-flash", turn).getJSONArray("messages")
        val user = (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .first { it.optString("role") == "user" }
        val text = user.getJSONArray("content").getJSONObject(0).getString("text")
        assertTrue(text.contains("长图首屏预览说明（部分预览，不是完整原图）"))
        assertTrue(text.contains("原图 1080x32360"))
        assertTrue(text.contains("输出 1080x1536"))
        assertTrue(text.contains("next_cursor"))
        assertTrue(text.contains("image_slice"))
        assertTrue(text.contains("attachment_inspect"))
    }

    @Test
    fun 工具切片图注包含原图坐标缩放与换算公式() {
        val slice = toolImage("att-long-roi-0-1536-1080x1536").copy(
            width = 1080,
            height = 1536,
            tier = MediaTier.SLICE,
            mapping = MediaMapping(1080, 32360, 0, 1536, 1080, 1536, 1f, partial = true),
        )
        val round = AiToolRound(
            calls = listOf(AiToolCall("c1", "image_slice", "{}")),
            results = listOf(AiToolResult("c1", "image_slice", "切片完成", media = listOf(slice))),
        )
        val turn = AiTurn(
            history = listOf(userMessage("看长图")),
            tools = listOf(toolSpec()),
            systemPrompt = "规则",
            rounds = listOf(round),
        )
        val messages = AiChatClient.buildOpenAiBody("mimo-v2.6-flash", turn).getJSONArray("messages")
        val lastUser = (0 until messages.length())
            .map { messages.getJSONObject(it) }
            .last { it.optString("role") == "user" }
        val caption = lastUser.getJSONArray("content").getJSONObject(0).getString("text")
        assertTrue(caption.contains("[att-long-roi-0-1536-1080x1536]"))
        assertTrue(caption.contains("原图坐标 (0, 1536) 1080x1536 → 输出 1080x1536"))
        assertTrue(caption.contains("scale 1.000"))
        assertTrue(caption.contains("原图 1080x32360"))
        assertTrue(caption.contains("映射 source_x = x / 1.000 + 0, source_y = y / 1.000 + 1536"))
    }

    @Test
    fun 切片上下文清单标明可见滑出与未返回块() {
        val total = 16
        val round1 = AiToolRound(
            calls = listOf(AiToolCall("c1", "image_slice", "{}")),
            results = listOf(
                AiToolResult(
                    "c1",
                    "image_slice",
                    "本次取回第 1-8 块",
                    media = (1..8).map { sliceImage("att-1-p1-b$it", it, total) },
                ),
            ),
        )
        val round2 = AiToolRound(
            calls = listOf(AiToolCall("c2", "image_slice", "{}")),
            results = listOf(
                AiToolResult(
                    "c2",
                    "image_slice",
                    "本次取回第 9-12 块",
                    media = (9..12).map { sliceImage("att-1-p1-b$it", it, total) },
                ),
            ),
        )
        val turn = AiTurn(
            history = listOf(userMessage("把长图完整读一遍")),
            tools = listOf(toolSpec()),
            systemPrompt = "规则",
            rounds = listOf(round1, round2),
        )
        val messages = AiChatClient.buildOpenAiBody("mimo-v2.6-flash", turn).getJSONArray("messages")
        val list = (0 until messages.length()).map { messages.getJSONObject(it) }
        val toolTexts = list.filter { it.optString("role") == "tool" }.map { it.getString("content") }
        assertFalse(toolTexts[0].contains("未附带在当前上下文"))
        assertTrue(toolTexts[0].contains("本次取回第 1-8 块"))
        assertTrue(toolTexts[1].contains("本次取回第 9-12 块"))
        val userCaptions = list.filter { it.optString("role") == "user" }
            .drop(1)
            .map { it.getJSONArray("content").getJSONObject(0).getString("text") }
        assertTrue(userCaptions.isNotEmpty())
        val caption = userCaptions.last()
        assertTrue(caption.contains("第 12/16 块"))
        assertTrue(caption.contains("切片上下文清单（本次请求）"))
        assertTrue("实际图注：\n$caption", caption.contains("当前请求可见 第 1-12 块（12 张）"))
        assertTrue("实际图注：\n$caption", caption.contains("已返回但已滑出上下文 无（0 张）"))
        assertTrue("实际图注：\n$caption", caption.contains("尚未返回 第 13-16 块"))
        assertTrue(caption.contains("attachment_inspect"))
    }

    private fun sliceImage(id: String, index: Int, total: Int) = EncodedMedia(
        id = id,
        originalName = "长截图.jpg",
        mimeType = "image/jpeg",
        base64 = "QUJD",
        kind = MediaKind.IMAGE,
        width = 1080,
        height = 1536,
        tier = MediaTier.SLICE,
        mapping = MediaMapping(1080, 32360, 0, (index - 1) * 1536, 1080, 1536, 1f, partial = true),
        sourceAttachmentId = "att-1",
        sliceIndex = index,
        totalBlocks = total,
        planTag = "p1",
    )

    private fun toolImage(id: String) = EncodedMedia(
        id = id,
        originalName = "shot.jpg",
        mimeType = "image/jpeg",
        base64 = "QUJD",
        kind = MediaKind.IMAGE,
        width = 800,
        height = 1200,
    )
}
