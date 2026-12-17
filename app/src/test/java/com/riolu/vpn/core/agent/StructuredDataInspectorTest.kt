package com.riolu.vpn.core.agent

import com.riolu.vpn.core.agent.prompt.AgentPromptBuilder
import com.riolu.vpn.core.agent.prompt.AgentPromptContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

class StructuredDataInspectorTest {

    @Test
    fun 查看HTML内嵌脚本摘要并按路径提取字段() {
        val payload = """
            {"app":{"video":{"detail":{"id":"123","title":"测试视频","author":{"name":"小明"},"items":[{"name":"a"},{"name":"b"}]}}}}
        """.trimIndent()
        val encoded = URLEncoder.encode(payload, "UTF-8")
        val html = """
            <!DOCTYPE html><html><head>
            <script id="RENDER_DATA" type="application/json">$encoded</script>
            <script>window.__INIT_PROPS__ = {"page":"search"};</script>
            </head><body><div>页面</div></body></html>
        """.trimIndent()

        val (summary, summaryError) = StructuredDataInspector.inspect("page.html", html, "summary")
        assertFalse(summaryError)
        assertTrue(summary.contains("RENDER_DATA"))
        assertTrue(summary.contains("__INIT_PROPS__"))
        assertTrue(summary.contains("不要直接打印整段脚本"))

        val (value, valueError) = StructuredDataInspector.inspect(
            "page.html",
            html,
            "html_get",
            key = "app.video.detail.items.1.name",
            script = "RENDER_DATA",
        )
        assertFalse(valueError)
        assertTrue(value.contains("b"))

        val (nested, nestedError) = StructuredDataInspector.inspect(
            "page.html",
            html,
            "html_get",
            key = "app.video.detail",
            script = "RENDER_DATA",
        )
        assertFalse(nestedError)
        assertTrue(nested.contains("对象"))
        assertFalse(nested.contains("RENDER_DATA</script>"))

        val (page, pageError) = StructuredDataInspector.inspect(
            "page.html",
            html,
            "html_get",
            key = "page",
            script = "__INIT_PROPS__",
        )
        assertFalse(pageError)
        assertTrue(page.contains("search"))
    }

    @Test
    fun JSON摘要与数组分页且超大输出有明确截断提示() {
        val items = (0 until 80).joinToString(",") { index ->
            """{"id":$index,"title":"title-$index","desc":"${"x".repeat(80)}"}"""
        }
        val json = """{"code":0,"data":{"list":[$items]}}"""

        val (summary, summaryError) = StructuredDataInspector.inspect("data.json", json, "summary")
        assertFalse(summaryError)
        assertTrue(summary.contains("顶层类型：object"))
        assertTrue(summary.contains("data"))
        assertTrue(summary.contains("array"))

        val (selected, selectedError) = StructuredDataInspector.inspect(
            "data.json",
            json,
            "json_get",
            key = "data.list.0.title",
        )
        assertFalse(selectedError)
        assertTrue(selected.contains("title-0"))

        val (page, pageError) = StructuredDataInspector.inspect(
            "data.json",
            json,
            "json_get",
            key = "data.list",
            offset = 10,
            limit = 1200,
        )
        assertFalse(pageError)
        assertTrue(page.contains("数组共 80 项"))
        assertTrue(page.contains("title-10"))
        assertTrue(page.contains("输出已截断") || page.contains("offset="))
        assertTrue(page.length <= 1500)

        val (missing, missingError) = StructuredDataInspector.inspect("data.json", json, "json_get", key = "data.none")
        assertFalse(missingError)
        assertTrue(missing.contains("找不到路径"))
    }

    @Test
    fun 提示词包含大输出处理规则() {
        val prompt = AgentPromptBuilder().build(
            AgentPromptContext(
                model = "test-model",
                toolNames = setOf("shell", "extract_data", "scratch", "web_fetch"),
                scratchPath = "/root/.riolu/scratch/task-1",
            ),
        )
        assertTrue(prompt.sectionIds.contains("data-handling"))
        assertTrue(prompt.text.contains("输出已截断"))
        assertTrue(prompt.text.contains("extract_data"))
        assertTrue(prompt.text.contains("RENDER_DATA"))
        assertTrue(prompt.text.contains("不要把几 MB"))
    }
}