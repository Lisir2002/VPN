package com.riolu.vpn.core.agent

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        assertTrue(capabilities.containsAll(listOf("shell", "read_file", "write_file", "web_search", "scratch", "ask_user", "context_compress")))
        assertTrue(capabilities.any { it == "extract_data" })
        assertEquals(capabilities, CodeModeRegistry.METADATA.keys)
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
        assertTrue(registry.search("临时记忆").any { it.meta.name == "scratch" })
        assertTrue(registry.search("全部", group = "文件").all { it.meta.group == "文件" })

        val tools = CodeModeTools.registry(registry)
        val search = tools.first { it.spec.name == CodeModeTools.SEARCH }
        val found = runBlocking { search.run(JSONObject().put("query", "临时记忆")) }
        assertFalse(found.isError)
        assertTrue(found.output.contains("scratch"))
        assertFalse(found.output.contains("\"parameters\""))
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

        val uncaught = run(
            """tools.write_file({path: "a.txt", content: "x"});""",
            invoke = { _, _ -> ToolOutcome("磁盘只读", true) },
        )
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
    fun 沙箱限制指令数超时调用次数输出与代码长度() {
        val loop = run("while (true) {}", sandbox = CodeModeSandbox(maxInstructions = 50_000))
        assertTrue(loop.isError)
        assertTrue(loop.output.contains("指令数") || loop.output.contains("超时"))

        val timeout = run("while (true) {}", sandbox = CodeModeSandbox(maxInstructions = 100_000_000, timeoutMs = 20))
        assertTrue(timeout.isError)
        assertTrue(timeout.output.contains("超时") || timeout.output.contains("指令数"))

        val recursion = run("function f(n){ return f(n + 1); } return f(1);")
        assertTrue(recursion.isError)

        val manyCalls = run(
            "for (var i = 0; i < 3; i++) { tools.scratch({action: \"status\"}); }",
            invoke = { _, _ -> ToolOutcome("ok") },
            sandbox = CodeModeSandbox(maxToolCalls = 2),
        )
        assertTrue(manyCalls.isError)
        assertTrue(manyCalls.output.contains("最多"))

        val big = run("console.log(\"x\".repeat(200));", sandbox = CodeModeSandbox(maxOutputChars = 50))
        assertFalse(big.isError)
        assertTrue(big.output.contains("已截断"))

        val tooLong = run("var s = \"" + "a".repeat(100) + "\";", sandbox = CodeModeSandbox(maxCodeChars = 30))
        assertTrue(tooLong.isError)
        assertTrue(tooLong.output.contains("过长"))

        val unknown = run("""tools.call("not_exist", {});""")
        assertTrue(unknown.isError)
        assertTrue(unknown.output.contains("没有名为"))
        val typo = run("""tools.not_exist({});""")
        assertTrue(typo.isError)
    }

    @Test
    fun 脚本内高风险工具逐次审批且拒绝后不执行() {
        val shell = registry.tool("shell")!!
        assertTrue(CodeModePolicy.needsApproval(shell, JSONObject().put("command", "echo hi"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(shell, JSONObject().put("command", "echo hi"), setOf("shell")))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("read_file")!!, JSONObject().put("path", "a"), emptySet()))
        assertTrue(CodeModePolicy.needsApproval(registry.tool("scratch")!!, JSONObject().put("action", "clear"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("scratch")!!, JSONObject().put("action", "status"), emptySet()))
        assertTrue(CodeModePolicy.needsApproval(registry.tool("workspace")!!, JSONObject().put("action", "rollback"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("workspace")!!, JSONObject().put("action", "memory"), emptySet()))
        assertTrue(CodeModePolicy.needsApproval(registry.tool("memory")!!, JSONObject().put("action", "delete"), emptySet()))
        assertFalse(CodeModePolicy.needsApproval(registry.tool("memory")!!, JSONObject().put("action", "search"), emptySet()))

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

    private fun run(
        code: String,
        invoke: (String, JSONObject) -> ToolOutcome = { _, _ -> ToolOutcome("ok") },
        sandbox: CodeModeSandbox = CodeModeSandbox(),
    ): CodeExecutionResult = sandbox.execute(code, registry, invoke)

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