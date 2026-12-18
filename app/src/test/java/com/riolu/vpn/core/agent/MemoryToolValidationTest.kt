package com.riolu.vpn.core.agent

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class MemoryToolValidationTest {

    private fun registry(host: ToolHost) = CodeModeRegistry(AgentTools.registry(host))

    private fun recordingHost(calls: MutableList<String>): ToolHost = Proxy.newProxyInstance(
        ToolHost::class.java.classLoader,
        arrayOf(ToolHost::class.java),
    ) { _, method, args ->
        when (method.name) {
            "toString" -> "RecordingHost"
            "hashCode" -> 0
            "equals" -> false
            "memoryTool" -> {
                calls += "memoryTool:" + (args?.getOrNull(0) ?: "")
                ToolOutcome("ok")
            }
            "memorySchemaTool" -> {
                calls += "memorySchemaTool"
                ToolOutcome("schema-ok")
            }
            else -> ToolOutcome("ok")
        }
    } as ToolHost

    private fun runTool(host: ToolHost, name: String, args: JSONObject) = runBlocking {
        registry(host).tool(name)!!.run(args)
    }

    @Test
    fun 检索动作缺查询词时返回错误且不调用宿主() {
        val calls = mutableListOf<String>()
        val host = recordingHost(calls)
        val outcome = runTool(host, "memory_search", JSONObject().put("action", "search"))
        assertTrue(outcome.isError)
        assertTrue(outcome.output.contains("query"))
        assertTrue(calls.isEmpty())

        val blank = runTool(host, "memory_search", JSONObject().put("action", "search").put("query", "   "))
        assertTrue(blank.isError)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun 最近记忆与状态动作不强制查询词() {
        val calls = mutableListOf<String>()
        val host = recordingHost(calls)
        val recent = runTool(host, "memory_search", JSONObject().put("action", "recent"))
        assertFalse(recent.isError)
        assertTrue(calls.contains("memoryTool:recent"))

        val status = runTool(host, "memory_search", JSONObject().put("action", "status"))
        assertFalse(status.isError)
        assertTrue(calls.contains("memoryTool:status"))
    }

    @Test
    fun 保存记忆校验内容类型与作用域() {
        val calls = mutableListOf<String>()
        val host = recordingHost(calls)

        val emptyContent = runTool(host, "memory_save", JSONObject().put("content", "  "))
        assertTrue(emptyContent.isError)
        assertTrue(emptyContent.output.contains("content"))
        assertTrue(calls.isEmpty())

        val badKind = runTool(
            host,
            "memory_save",
            JSONObject().put("content", "一条偏好").put("kind", "not_a_kind"),
        )
        assertTrue(badKind.isError)
        assertTrue(badKind.output.contains("kind"))
        assertTrue(calls.isEmpty())

        val badScope = runTool(
            host,
            "memory_save",
            JSONObject().put("content", "一条偏好").put("scope", "outerspace"),
        )
        assertTrue(badScope.isError)
        assertTrue(badScope.output.contains("scope"))
        assertTrue(calls.isEmpty())

        val ok = runTool(
            host,
            "memory_save",
            JSONObject().put("content", "一条偏好").put("kind", "preference").put("scope", "workspace"),
        )
        assertFalse(ok.isError)
        assertTrue(calls.contains("memoryTool:store"))
    }

    @Test
    fun 空白作用域与类型仍走默认与推断() {
        val calls = mutableListOf<String>()
        val host = recordingHost(calls)
        val ok = runTool(
            host,
            "memory_save",
            JSONObject().put("content", "一条偏好").put("kind", "   ").put("scope", ""),
        )
        assertFalse(ok.isError)
        assertTrue(calls.contains("memoryTool:store"))
    }

    @Test
    fun 类型与作用域合法值集合可被纯函数判定() {
        assertFalse(MemoryRanking.isAllowedKind("not_a_kind"))
        assertTrue(MemoryRanking.isAllowedKind(""))
        assertTrue(MemoryRanking.isAllowedKind("偏好"))
        assertTrue(MemoryRanking.isAllowedKind("conclusion"))
        assertNull(MemoryScope.parseOrNull("outerspace"))
        assertEquals(MemoryScope.WORKSPACE, MemoryScope.parseOrNull("workspace"))
        assertEquals(MemoryScope.CONVERSATION, MemoryScope.parseOrNull("对话"))
    }

    @Test
    fun 整理记忆需要编号的动作必须带合法编号() {
        val calls = mutableListOf<String>()
        val host = recordingHost(calls)

        val approve = runTool(host, "memory_review", JSONObject().put("action", "approve"))
        assertTrue(approve.isError)
        assertTrue(approve.output.contains("id"))

        val delete = runTool(host, "memory_review", JSONObject().put("action", "delete").put("id", "abc"))
        assertTrue(delete.isError)
        assertTrue(calls.isEmpty())

        val pending = runTool(host, "memory_review", JSONObject().put("action", "pending"))
        assertFalse(pending.isError)
        assertTrue(calls.contains("memoryTool:pending"))

        val reject = runTool(host, "memory_review", JSONObject().put("action", "reject").put("id", "7"))
        assertFalse(reject.isError)
        assertTrue(calls.contains("memoryTool:reject"))
    }

    @Test
    fun 表结构工具只读注册并转发到宿主() {
        val calls = mutableListOf<String>()
        val host = recordingHost(calls)
        val tools = registry(host)
        val tool = tools.tool("memory_schema")
        assertTrue(tool != null)
        assertFalse(tool!!.needsApproval)
        assertNull(tool.approvalCheck)
        assertFalse(CodeModePolicy.isStateChange("memory_schema"))
        val meta = tools.meta("memory_schema")!!
        assertTrue(meta.readOnly)
        assertTrue(meta.keywords.any { it == "表结构" || it == "schema" })

        val outcome = runTool(host, "memory_schema", JSONObject())
        assertFalse(outcome.isError)
        assertEquals("schema-ok", outcome.output)
        assertTrue(calls.contains("memorySchemaTool"))
    }

    @Test
    fun 表结构查询只覆盖固定记忆表且不接收外部语句() {
        val columns = MemorySql.schemaColumns()
        assertTrue(columns.contains("riolu_memories"))
        assertTrue(columns.contains("riolu_memory_promotions"))
        assertTrue(columns.contains("information_schema.columns"))
        val indexes = MemorySql.schemaIndexes()
        assertTrue(indexes.contains("pg_indexes"))
        val extensions = MemorySql.schemaExtensions()
        assertTrue(extensions.contains("pg_extension"))
        val vectors = MemorySql.schemaVectorColumns()
        assertTrue(vectors.contains("pg_attribute"))
    }

    @Test
    fun 表结构报告解析字段索引扩展与向量维度() {
        val columns = listOf(
            MemorySchemaReport.parseColumn("riolu_memories\tembedding\tARRAY\tNO\t\tvector")!!,
            MemorySchemaReport.parseColumn("riolu_memories\tcontent\ttext\tNO\t\ttext")!!,
            MemorySchemaReport.parseColumn("riolu_memory_promotions\tstatus\ttext\tNO\t'pending'::text\ttext")!!,
        )
        val indexes = listOf(
            MemorySchemaReport.parseIndex("riolu_memories\triolu_memories_kind_idx\tCREATE INDEX ON riolu_memories(kind)")!!,
        )
        val extensions = listOf(MemorySchemaReport.parseExtension("vector\t0.8.7")!!)
        val vectors = listOf(MemorySchemaReport.parseVector("riolu_memories\tembedding\t260")!!)

        assertEquals(256, MemorySchemaReport.vectorDimension(260))
        val report = MemorySchemaReport.format(columns, indexes, extensions, vectors)
        assertTrue(report.contains("embedding"))
        assertTrue(report.contains("维度 256"))
        assertTrue(report.contains("riolu_memories_kind_idx"))
        assertTrue(report.contains("vector 版本 0.8.7"))
        assertTrue(report.contains("非空"))

        val empty = MemorySchemaReport.format(emptyList(), emptyList(), emptyList(), emptyList())
        assertTrue(empty.contains("未读取到列定义"))
    }

    @Test
    fun 中文无空格关键词能召回表结构与记忆状态工具() {
        val host = recordingHost(mutableListOf())
        val tools = registry(host)

        val schemaHits = tools.search("向量表结构")
        assertTrue(schemaHits.any { it.meta.name == "memory_schema" })

        val statusHits = tools.search("数据库连接状态", limit = 20)
        assertTrue(statusHits.any { it.meta.name == "memory_search" })
        assertTrue(statusHits.any { it.meta.name == "workspace_status" })

        val schemaRanked = tools.search("表结构字段索引", limit = 20)
        assertEquals("memory_schema", schemaRanked.first().meta.name)
    }

    @Test
    fun 搜索结果内联签名标记必填可选与枚举() {
        val host = recordingHost(mutableListOf())
        val tools = registry(host)

        val readSignature = CodeModeTools.parameterSignature(tools.tool("read_file")!!)
        assertTrue(readSignature.any { it == "path*: string" })
        assertTrue(readSignature.any { it == "offset?: integer" })
        assertTrue(readSignature.any { it == "limit?: integer" })

        val searchSignature = CodeModeTools.parameterSignature(tools.tool("memory_search")!!)
        assertTrue(searchSignature.any { it.startsWith("action*: string") && it.contains("enum=") })

        val visible = CodeModeTools.registry(tools)
        val searchTool = visible.first { it.spec.name == CodeModeTools.SEARCH }
        val outcome = runBlocking { searchTool.run(JSONObject().put("query", "读文件")) }
        assertFalse(outcome.isError)
        assertTrue(outcome.output.contains("参数："))
        assertFalse(outcome.output.contains("\"parameters\""))
    }
}
