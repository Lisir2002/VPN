package com.riolu.vpn.core.agent

import com.riolu.vpn.core.agent.multimodal.EncodedMedia
import com.riolu.vpn.core.agent.multimodal.MediaKind
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class CodeModeTest {

    private val registry = CodeModeRegistry(AgentTools.registry(fakeHost()))

    @Test
    fun 无直连工具且全部能力工具都已注册元信息() {
        val visible = CodeModeTools.registry(registry)
        assertEquals(CodeModeTools.VISIBLE_NAMES, visible.map { it.spec.name }.toSet())
        assertEquals(setOf("code_search", "code_describe", "code_execute"), visible.map { it.spec.name }.toSet())
        val capabilities = registry.names.toSet()
        assertTrue(
            capabilities.containsAll(
                listOf(
                    "shell", "read_file", "write_file", "web_search", "scratch", "ask_user", "context_compress",
                    "memory_search", "memory_save", "memory_review", "task_memory", "workspace_status",
                ),
            ),
        )
        assertTrue(capabilities.any { it == "extract_data" })
        assertEquals(capabilities, CodeModeRegistry.METADATA.keys)
        // 已拆分或收口的旧工具不再暴露
        listOf("memory", "workspace", "search_and_fetch").forEach { oldName ->
            assertNull("旧工具 $oldName 不应再注册", registry.tool(oldName))
        }
        assertFalse(registry.tool("memory_review")!!.spec.parameters.getJSONObject("properties")
            .getJSONObject("action").getJSONArray("enum").let { arr ->
                (0 until arr.length()).any { arr.optString(it) == "search" || arr.optString(it) == "store" }
            })
        assertFalse(registry.tool("checkpoint")!!.spec.parameters.getJSONObject("properties")
            .getJSONObject("action").getJSONArray("enum").let { arr ->
                (0 until arr.length()).any { arr.optString(it) == "diff" }
            })
        assertTrue(visible.none { it.spec.name in capabilities })
        assertEquals(capabilities.size, registry.tools.size)
    }

    @Test
    fun 检索能按中文与英文关键词命中并返回精简摘要() {
        val web = registry.search("搜索网页")
        assertTrue(web.isNotEmpty())
        assertTrue(web.any { it.meta.name == "web_search" })
        assertTrue(registry.search("写文件").any { it.meta.name == "write_file" })
        assertTrue(registry.search("shell").first().meta.name == "shell")
        assertTrue(registry.search("临时记忆").any { it.meta.name == "task_memory" })
        assertTrue(registry.search("全部", group = "文件").all { it.meta.group.contains("文件") })

        val tools = CodeModeTools.registry(registry)
        val search = tools.first { it.spec.name == CodeModeTools.SEARCH }
        val found = runBlocking { search.run(JSONObject().put("query", "临时记忆")) }
        assertFalse(found.isError)
        assertTrue(found.output.contains("task_memory"))
        assertFalse(found.output.contains("\"parameters\""))
        assertTrue(found.output.contains("参数："))
        val listed = runBlocking { search.run(JSONObject().put("query", "")) }
        assertFalse(listed.isError)
        assertTrue(listed.output.contains("read_file"))
        assertTrue(listed.output.contains("shell"))

        val describe = tools.first { it.spec.name == CodeModeTools.DESCRIBE }
        val desc = runBlocking { describe.run(JSONObject().put("names", JSONArray().put("read_file").put("shell"))) }
        assertFalse(desc.isError)
        assertTrue(desc.output.contains("## read_file"))
        assertTrue(desc.output.contains("offset"))
        assertTrue(desc.output.contains("只读，无需审批"))
        assertTrue(desc.output.contains("每次调用都需要用户审批"))
        val missing = runBlocking { describe.run(JSONObject().put("name", "not_a_tool")) }
        assertTrue(missing.output.contains("未找到工具"))
    }

    @Test
    fun 沙箱可执行同步脚本并调用宿主工具() {
        val calls = mutableListOf<String>()
        val result = run(
            """
            var a = tools.read_file({path: "a.txt", offset: 2});
            console.log("got " + a);
            return JSON.stringify({len: a.length, via: "read_file"});
            """.trimIndent(),
            invoke = { name, args ->
                calls += name + ":" + args.optString("path") + ":" + args.optInt("offset")
                ToolOutcome("hello ok")
            },
        )
        assertFalse(result.isError)
        assertTrue(result.output.contains("got hello ok"))
        assertTrue(result.output.contains("\"len\":8"))
        assertEquals(listOf("read_file:a.txt:2"), calls)
        assertEquals(1, result.toolCalls)

        val generic = run(
            """return tools.call("list_dir", {path: "src"});""",
            invoke = { name, args -> ToolOutcome(name + ":" + args.optString("path")) },
        )
        assertFalse(generic.isError)
        assertEquals("list_dir:src", generic.output.trim())
    }

    @Test
    fun 工具返回的图片全部随脚本结果带出() {
        val images = (1..10).map { index ->
            EncodedMedia(
                id = "shot-s$index",
                originalName = "shot.jpg",
                mimeType = "image/jpeg",
                base64 = "QUJD",
                kind = MediaKind.IMAGE,
                width = 800,
                height = 1200,
            )
        }
        val result = run(
            """var out = tools.image_slice({id: "att-1"}); return "sliced";""",
            invoke = { _, _ -> ToolOutcome("已生成 10 块切片", false, images) },
        )
        assertFalse(result.isError)
        assertEquals("sliced", result.output.lines().first())
        assertEquals(10, result.media.size)
        assertEquals("shot-s1", result.media.first().id)
        assertEquals("shot-s10", result.media.last().id)
        assertTrue(result.output.contains("工具本轮返回 10 张图片，已全部随本次结果附上"))
        assertFalse(result.output.contains("未附"))
    }

    @Test
    fun 工具失败会抛出脚本错误并可被捕获() {
        var attempts = 0
        val caught = run(
            """
            var outcome = "none";
            try {
              tools.shell({command: "rm -rf /"});
            } catch (e) {
              outcome = "blocked:" + e.message;
            }
            return outcome;
            """.trimIndent(),
            invoke = { _, _ ->
                attempts++
                ToolOutcome("权限不足", true)
            },
        )
        assertFalse(caught.isError)
        assertTrue(caught.output.contains("blocked:权限不足"))
        assertEquals(1, attempts)

        val uncaught = run("""tools.write_file({path: "a.txt", content: "x"});""",
            invoke = { _, _ -> ToolOutcome("磁盘只读", true) })
        assertTrue(uncaught.isError)
        assertTrue(uncaught.output.contains("磁盘只读"))
    }

    @Test
    fun 自动兼容代码围栏和async箭头并去掉await() {
        val result = run(
            "```javascript\nasync () => {\n  const r = await tools.list_dir({path: \".\"});\n  console.log(r);\n}\n```",
            invoke = { _, _ -> ToolOutcome("dir-ok") },
        )
        assertFalse(result.isError)
        assertTrue(result.output.contains("dir-ok"))

        val strings = run("console.log(\"await x\"); // await y\nreturn \"ok\";")
        assertFalse(strings.isError)
        assertTrue(strings.output.contains("await x"))
        assertTrue(strings.output.contains("ok"))
        val normalized = normalizeCodeModeScript("(async () => { const v = await f(); return v; })()")
        assertFalse(normalized.contains("async"))
        assertFalse(normalized.contains("await"))
        assertTrue(normalized.contains("const v = f();"))
    }

    @Test
    fun 沙箱隐藏Java对象并禁止导入网络与宿主能力() {
        listOf(
            "Packages", "java", "javax", "org", "com", "importPackage", "importClass",
            "load", "readFile", "require", "fetch", "XMLHttpRequest", "process", "JavaAdapter",
        ).forEach { name ->
            val result = run("return typeof $name;")
            assertFalse(result.isError)
            assertEquals(name, "undefined", result.output.trim())
        }
        val blocked = run("""try { return String(java.lang.System.getenv("PATH")); } catch (e) { return "blocked"; }""")
        assertFalse(blocked.isError)
        assertTrue(blocked.output.contains("blocked"))

        val noArgs = run("return typeof console.log;")
        assertEquals("function", noArgs.output.trim())
    }

    @Test
    fun 纯本地计算过久会挂起而不是按步数或CPU中止() {
        val tracker = CodeProgressTracker(stallMs = 1, longComputeMs = 1, graceMs = 0)
        val sandbox = CodeModeSandbox(stallMs = 1, longComputeMs = 1, graceMs = 0)
        val result = sandbox.execute("while (true) {}", registry, tracker, null) { _, _ -> ToolOutcome("ok") }
        assertEquals(CodeExecutionState.SUSPENDED, result.state)
        assertNotNull(result.evidence)
        assertEquals(CodeProgressReason.LONG_COMPUTE.name, result.evidence!!.reasonCode)
        assertTrue(result.output.contains("长时间本地计算"))
    }

    @Test
    fun 进展判定区分副作用新数据与重复空结果重复报错() {
        val clock = mutableListOf(0L)
        val tracker = CodeProgressTracker(stallMs = 1_000, longComputeMs = 1_000, graceMs = 0) { clock.first() }

        val writeArgs = JSONObject().put("path", "a.txt")
        val writeProgress = tracker.recordCall(
            "write_file",
            writeArgs,
            ToolOutcome("written"),
            CodeModePolicy.isStateChange("write_file"),
        )
        assertTrue(writeProgress)
        assertEquals(1, tracker.stateChanges)

        val writeRepeat = tracker.recordCall(
            "write_file",
            writeArgs,
            ToolOutcome("written"),
            CodeModePolicy.isStateChange("write_file"),
        )
        assertFalse(writeRepeat)

        val readArgs = JSONObject().put("path", "a.txt")
        assertTrue(tracker.recordCall("read_file", readArgs, ToolOutcome("line1"), false))
        assertFalse(tracker.recordCall("read_file", readArgs, ToolOutcome(""), false))
        assertFalse(tracker.recordCall("read_file", readArgs, ToolOutcome("失败", true), false))

        val dataChanged = tracker.recordCall(
            "read_file",
            JSONObject().put("path", "b.txt"),
            ToolOutcome("line2"),
            false,
        )
        assertTrue(dataChanged)
    }

    @Test
    fun 停滞与长计算按时间分类宽限内不挂起() {
        val clock = mutableListOf(0L)
        val grace = 5_000L
        val tracker = CodeProgressTracker(stallMs = 18_000, longComputeMs = 60_000, graceMs = grace) { clock.first() }
        assertNull(tracker.reasonAt())

        clock[0] = 6_000
        tracker.recordCall("read_file", JSONObject(), ToolOutcome(""), false)
        assertNull(tracker.reasonAt())

        clock[0] = 25_000
        assertEquals(CodeProgressReason.STALL, tracker.reasonAt())

        val localTracker = CodeProgressTracker(stallMs = 1_000L, longComputeMs = 10L, graceMs = 0L)
        Thread.sleep(20)
        assertEquals(CodeProgressReason.LONG_COMPUTE, localTracker.reasonAt())
    }

    @Test
    fun 阶段账本回放已完成调用且脚本变化后作废() {
        val store = InMemoryCodeStageStore()
        val script = "return tools.write_file({path: \"a.txt\", content: \"x\"});"
        val hash = CodeProgressTracker.scriptHash(script)
        val ledger = CodeStageLedger(store, "stage-1", hash)
        val args = JSONObject().put("path", "a.txt")
        ledger.recordEntry("write_file", args, ToolOutcome("written"), true)

        val replay = ledger.replay("write_file", args)
        assertNotNull(replay)
        assertEquals("written", replay!!.output)
        assertNull(ledger.replay("write_file", JSONObject().put("path", "b.txt")))

        val errorArgs = JSONObject().put("path", "c.txt")
        ledger.recordEntry("write_file", errorArgs, ToolOutcome("失败", true), true)
        assertNull(ledger.replay("write_file", errorArgs))

        ledger.complete("final-output")
        assertEquals("final-output", ledger.completedReplayOutput())

        val changed = CodeStageLedger(store, "stage-1", CodeProgressTracker.scriptHash("other"))
        assertNull(changed.completedReplayOutput())
        assertNull(changed.replay("write_file", args))
    }

    @Test
    fun 续跑时已落账调用不重复回宿主执行() {
        val store = InMemoryCodeStageStore()
        val ledger = CodeStageLedger(store, "stage-2", CodeProgressTracker.scriptHash("x"))
        var invokeCount = 0
        val first = run(
            """tools.write_file({path: "a.txt", content: "x"}); return "done";""",
            invoke = { _, _ -> invokeCount++; ToolOutcome("written") },
            ledger = ledger,
        )
        assertFalse(first.isError)
        assertEquals(1, invokeCount)

        val second = run(
            """tools.write_file({path: "a.txt", content: "x"}); return "done";""",
            invoke = { _, _ -> invokeCount++; ToolOutcome("written") },
            ledger = ledger,
        )
        assertFalse(second.isError)
        assertEquals(1, invokeCount)
        assertTrue(second.output.contains("done"))
    }

    @Test
    fun 静态提示标记无退出循环与自递归但不阻断() {
        val loop = CodeModePolicy.staticHints("while (true) { }")
        assertTrue(loop.any { it.contains("无退出条件") })

        val recursion = CodeModePolicy.staticHints("function f(n) { return f(n + 1); }")
        assertTrue(recursion.any { it.contains("自递归") })

        val plain = CodeModePolicy.staticHints("function f(n) { return n; }")
        assertTrue(plain.isEmpty())

        val normal = CodeModePolicy.staticHints("for (var i = 0; i < 3; i++) { console.log(i); }")
        assertTrue(normal.isEmpty())
    }

    @Test
    fun 脚本内高风险工具逐次审批且拒绝后不执行() {
        val shell = registry.tool("shell")!!
        assertTrue(CodeModePolicy.needsApproval(shell, JSONObject().put("command", "echo hi"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(shell, JSONObject().put("command", "echo hi"), setOf("shell")))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("read_file")!!, JSONObject().put("path", "a"), emptySet()))
        assertTrue(CodeModePolicy.needsApproval(registry.tool("scratch")!!, JSONObject().put("action", "clear"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("scratch")!!, JSONObject().put("action", "status"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("workspace_status")!!, JSONObject(), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("task_memory")!!, JSONObject().put("action", "write"), emptySet()))
        // 记忆检索与保存分开：检索只读免审批，写入工作区与对话免审批、写入全局必须审批
        assertFalse(CodeModePolicy.needsApproval(registry.tool("memory_search")!!, JSONObject().put("action", "search"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("memory_save")!!, JSONObject().put("content", "x").put("scope", "workspace"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("memory_save")!!, JSONObject().put("content", "x").put("scope", "conversation"), emptySet()))
        assertTrue(CodeModePolicy.needsApproval(registry.tool("memory_save")!!, JSONObject().put("content", "x").put("scope", "global"), emptySet()))
        // 待审批提升与删除：批准写入全局和删除需要审批，查看与留回工作区免审批
        assertTrue(CodeModePolicy.needsApproval(registry.tool("memory_review")!!, JSONObject().put("action", "delete").put("id", 1), emptySet()))
        assertTrue(CodeModePolicy.needsApproval(registry.tool("memory_review")!!, JSONObject().put("action", "approve").put("id", 1), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("memory_review")!!, JSONObject().put("action", "pending"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("memory_review")!!, JSONObject().put("action", "keep_local").put("id", 1), emptySet()))
        // 副作用分类按新工具粒度判定，只读检索不再算改状态
        assertFalse(CodeModePolicy.isStateChange("memory_search"))
        assertTrue(CodeModePolicy.isStateChange("memory_save"))
        assertTrue(CodeModePolicy.isStateChange("memory_review"))
        assertFalse(CodeModePolicy.isStateChange("workspace_status"))
        assertTrue(CodeModePolicy.isStateChange("task_memory"))

        var approvals = 0
        val executed = mutableListOf<String>()
        val decisions = ArrayDeque(listOf(true, false))
        val result = run(
            """
            var a = tools.shell({command: "echo 1"});
            var b = "skipped";
            try { tools.shell({command: "echo 2"}); } catch (e) { b = "denied"; }
            return a + "|" + b;
            """.trimIndent(),
            invoke = { name, args ->
                val tool = registry.tool(name)!!
                if (CodeModePolicy.needsApproval(tool, args, emptySet())) {
                    approvals++
                    if (!decisions.removeFirst()) {
                        CodeModePolicy.deniedOutcome(name)
                    } else {
                        executed += args.optString("command")
                        ToolOutcome("ran:" + args.optString("command"))
                    }
                } else {
                    executed += args.optString("command")
                    ToolOutcome("ran:" + args.optString("command"))
                }
            },
        )
        assertFalse(result.isError)
        assertTrue(result.output.contains("ran:echo 1|denied"))
        assertEquals(2, approvals)
        assertEquals(listOf("echo 1"), executed)
    }

    @Test
    fun 未知工具在脚本内抛错() {
        val unknown = run("""tools.call("not_exist", {});""")
        assertTrue(unknown.isError)
        assertTrue(unknown.output.contains("没有名为"))
        val typo = run("""tools.not_exist({});""")
        assertTrue(typo.isError)
    }

    private fun run(
        code: String,
        invoke: (String, JSONObject) -> ToolOutcome = { _, _ -> ToolOutcome("ok") },
        sandbox: CodeModeSandbox = CodeModeSandbox(),
        tracker: CodeProgressTracker = CodeProgressTracker(),
        ledger: CodeStageLedger? = null,
    ): CodeExecutionResult = sandbox.execute(code, registry, tracker, ledger, invoke)

    @Test
    fun 拆分后的工具按职责转发到对应宿主操作() = runBlocking {
        val calls = mutableListOf<String>()
        val host = Proxy.newProxyInstance(
            ToolHost::class.java.classLoader,
            arrayOf(ToolHost::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "toString" -> "RecordingHost"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> false
                else -> {
                    calls += method.name + ":" + (args?.firstOrNull()?.toString() ?: "")
                    ToolOutcome("ok")
                }
            }
        } as ToolHost
        val tools = CodeModeRegistry(AgentTools.registry(host))
        tools.tool("memory_search")!!.run(JSONObject().put("action", "search").put("query", "偏好"))
        tools.tool("memory_save")!!.run(JSONObject().put("content", "记住偏好").put("scope", "workspace"))
        tools.tool("memory_review")!!.run(JSONObject().put("action", "pending"))
        tools.tool("task_memory")!!.run(JSONObject().put("action", "write").put("goal", "完成审计"))
        tools.tool("task_memory")!!.run(JSONObject().put("action", "read"))
        tools.tool("scratch")!!.run(JSONObject().put("action", "status"))
        tools.tool("workspace_status")!!.run(JSONObject())
        assertTrue(calls.contains("memoryTool:search"))
        assertTrue(calls.contains("memoryTool:store"))
        assertTrue(calls.contains("memoryTool:pending"))
        assertTrue(calls.contains("scratchTool:write_memory"))
        assertTrue(calls.contains("scratchTool:read_memory"))
        assertTrue(calls.contains("scratchTool:status"))
        assertTrue(calls.any { it.startsWith("workspaceStatus:") })
    }

    private fun fakeHost(): ToolHost = Proxy.newProxyInstance(
        ToolHost::class.java.classLoader,
        arrayOf(ToolHost::class.java),
    ) { proxy, method, _ ->
        when (method.name) {
            "toString" -> "FakeHost"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> false
            else -> ToolOutcome("ok")
        }
    } as ToolHost
}
