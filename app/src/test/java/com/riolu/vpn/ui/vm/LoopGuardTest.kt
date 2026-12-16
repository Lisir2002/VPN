package com.riolu.vpn.ui.vm

import com.riolu.vpn.core.model.AiToolCall
import com.riolu.vpn.core.model.AiToolResult
import com.riolu.vpn.core.model.AiToolRound
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.model.ConversationContextSummary
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoopGuardTest {

    private fun write(path: String, content: String) = AiToolCall("c", "write_file", "{}") to
        JSONObject().put("path", path).put("content", content)

    @Test
    fun 同一路径重复写入被拦截() {
        val guard = LoopState()
        val (call, args) = write("/root/index.html", "<html><body>页面内容页面内容页面内容</body></html>")
        assertNull(guard.check(call, args))
        guard.record(call, args)
        assertNotNull(guard.check(call, args))
    }

    @Test
    fun 换路径写入高度相似页面被拦截而不同文件正常() {
        val guard = LoopState()
        val html = "<!doctype html><html><head><meta charset=utf-8><title>个人主页</title><style>body{margin:0;font-family:system-ui;background:#111;color:#eee}</style></head><body><header><h1>你好，欢迎来到我的个人主页</h1></header><main><p>这是个人介绍页面内容，展示我的作品、经历和联系方式。</p></main></body></html>"
        val (call, args) = write("/root/index.html", html)
        guard.record(call, args)

        val (similarCall, similarArgs) = write("/root/site/index.html", html.replace("个人主页", "我的主页"))
        assertNotNull(guard.check(similarCall, similarArgs))

        val (cssCall, cssArgs) = write("/root/site/style.css", "body { margin: 0; font-family: system-ui; background: #111; color: #f5f5f5; }")
        assertNull(guard.check(cssCall, cssArgs))
    }

    @Test
    fun 连续环境探测命令被拦截() {
        val guard = LoopState()
        val call = AiToolCall("c", "shell", "{}")
        val first = JSONObject().put("command", "which python3 node git")
        val second = JSONObject().put("command", "command -v python3")
        val third = JSONObject().put("command", "which python3")
        assertNull(guard.check(call, first))
        guard.record(call, first)
        assertNull(guard.check(call, second))
        guard.record(call, second)
        assertNotNull(guard.check(call, third))
    }

    @Test
    fun 进度摘要包含已写入文件并提示不要重复() {
        val rounds = listOf(
            AiToolRound(
                calls = listOf(AiToolCall("c1", "write_file", "{\"path\":\"/root/index.html\",\"content\":\"<html></html>\"}")),
                results = listOf(AiToolResult("c1", "write_file", "已在容器内写入 /root/index.html")),
            ),
        )
        val summary = buildProgressSummary(rounds)
        assertTrue(summary.contains("write_file"))
        assertTrue(summary.contains("/root/index.html"))
        assertTrue(summary.contains("成功"))
        assertTrue(summary.contains("不要再次调用"))
    }

    @Test
    fun 上下文压缩后工具轮次列表不会被别名清空() {
        val history = listOf(
            ChatMessage(
                id = "u1",
                role = ChatRole.User,
                createdAt = 1L,
                text = "写一个 HTML 个人主页",
            ),
        )
        val round = AiToolRound(
            thinking = "先写文件",
            calls = listOf(AiToolCall("c1", "write_file", "{\"path\":\"index.html\",\"content\":\"<html></html>\"}")),
            results = listOf(AiToolResult("c1", "write_file", "已在容器内写入 index.html")),
        )
        val toolRounds = mutableListOf(round)
        val (_, remaining) = resolveContextCompression(history, toolRounds, null)
        assertTrue(remaining !== toolRounds)
        val kept = remaining.toList()
        toolRounds.clear()
        toolRounds.addAll(kept)
        assertEquals(1, toolRounds.size)
        assertEquals("c1", toolRounds.single().calls.single().id)
        assertEquals("先写文件", toolRounds.single().thinking)
    }

    @Test
    fun 长上下文压缩仍保留最近两轮结构化工具调用() {
        val history = (1..70).map { i ->
            ChatMessage(
                id = "m$i",
                role = if (i % 2 == 0) ChatRole.Assistant else ChatRole.User,
                createdAt = i.toLong(),
                text = "历史消息 $i " + "内容".repeat(120),
            )
        }
        val rounds = (1..4).map { i ->
            AiToolRound(
                thinking = "思考 $i",
                calls = listOf(AiToolCall("c$i", "write_file", "{\"path\":\"f$i.html\",\"content\":\"<html>$i</html>\"}")),
                results = listOf(AiToolResult("c$i", "write_file", "已写入 f$i.html")),
            )
        }
        val existing = ConversationContextSummary(
            text = "旧摘要",
            coveredIds = listOf("old1"),
            updatedAt = 1L,
            originalTokens = 1000,
            compressedTokens = 100,
        )
        var saved: Any? = null
        val (_, remaining) = resolveContextCompression(history, rounds, existing) { saved = it }
        assertTrue(saved != null)
        assertEquals(2, remaining.size)
        assertEquals("c3", remaining.first().calls.single().id)
        assertEquals("c4", remaining.last().calls.single().id)
        assertEquals("思考 4", remaining.last().thinking)
    }

    @Test
    fun 原始JSON数组编码保留对象结构() {
        val encoded = encodeRawJsonArray(
            listOf(
                "{\"type\":\"thinking\",\"thinking\":\"先写文件\",\"signature\":\"sig_abc\"}",
            ),
        )
        val array = org.json.JSONArray(encoded)
        assertEquals("thinking", array.getJSONObject(0).getString("type"))
        assertEquals("sig_abc", array.getJSONObject(0).getString("signature"))
    }
}
