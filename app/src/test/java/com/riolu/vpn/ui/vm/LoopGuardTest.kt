package com.riolu.vpn.ui.vm

import com.riolu.vpn.core.model.AiToolCall
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
