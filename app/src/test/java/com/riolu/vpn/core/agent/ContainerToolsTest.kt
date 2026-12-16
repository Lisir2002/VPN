package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

class ContainerToolsTest {

    @Test
    fun 容器路径解析限制在工作目录内() {
        assertEquals("/root/note.txt", ContainerFiles.resolveWorkPath("note.txt"))
        assertEquals("/root/dir/a.txt", ContainerFiles.resolveWorkPath("./dir//a.txt"))
        assertEquals("/root/a.txt", ContainerFiles.resolveWorkPath("/root/dir/../a.txt"))
        assertNull(ContainerFiles.resolveWorkPath("../etc/passwd"))
        assertNull(ContainerFiles.resolveWorkPath("/etc/passwd"))
        assertNull(ContainerFiles.resolveWorkPath("/root/../etc/passwd"))
        assertNull(ContainerFiles.resolveWorkPath("a\nb"))
        assertEquals("/etc/os-release", ContainerFiles.resolveReadPath("/etc/os-release"))
        assertNull(ContainerFiles.resolveReadPath("../etc/passwd"))
    }

    @Test
    fun 写入命令使用分块base64并自动创建父目录() {
        val big = "你好'$(whoami)\n".repeat(5000)
        val commands = ContainerFiles.writeCommands("/root/sub/a.txt", big, append = false)
        assertTrue(commands.first().contains("/bin/mkdir -p -- '/root/sub'"))
        assertTrue(commands.any { it.startsWith(": > '/root/sub/a.txt'") })
        assertTrue(commands.size > 2)
        assertTrue(commands.drop(2).all { it.contains("| /bin/base64 -d >> '/root/sub/a.txt'") })
        val appendCommands = ContainerFiles.writeCommands("/root/a.txt", "x", append = true)
        assertFalse(appendCommands.any { it.startsWith(": > ") })
    }

    @Test
    fun 文件操作命令正确转义单引号() {
        val quoted = ContainerFiles.quote("it's ok")
        assertEquals("'it'\\''s ok'", quoted)
        val delete = ContainerFiles.deleteCommand("/root/it's.txt", recursive = false)
        assertTrue(delete.contains("/bin/rm -- '/root/it'\\''s.txt'"))
        val move = ContainerFiles.moveCommand("/root/a b", "/root/c d")
        assertTrue(move.contains("/bin/mv -- '/root/a b' '/root/c d'"))
        val copy = ContainerFiles.copyCommand("/root/dir", "/root/new", recursive = true)
        assertTrue(copy.contains("/bin/cp -a -- '/root/dir' '/root/new'"))
        assertTrue(copy.contains("/bin/mkdir -p -- '/root'"))
    }

    @Test
    fun 容器HTTP命令包含wget请求与结果标记() {
        val script = ContainerHttp.buildCommand(
            url = "https://example.com/search?q=a b",
            method = "POST",
            body = "{\"hello\":\"世界\"}",
            headers = mapOf("Content-Type" to "application/json", "User-Agent" to "RioluVPN"),
        )
        assertTrue(script.contains("/usr/bin/wget -S"))
        assertTrue(script.contains("/usr/bin/curl"))
        assertTrue(script.contains("--post-file"))
        assertTrue(script.contains("--data-binary"))
        assertTrue(script.contains("--header 'Content-Type: application/json'"))
        assertTrue(script.contains("mktemp -d"))
        assertTrue(script.contains("__RIOLU_STATUS__"))
        assertTrue(script.contains("head -c"))
        assertNotNull(ContainerHttp.validateHeaders(mapOf("X-Test" to "a\r\nb")))
        assertNotNull(ContainerHttp.validateHeaders(mapOf("Bad Header" to "x")))
        assertNull(ContainerHttp.validateHeaders(mapOf("X-Test" to "ok")))
    }

    @Test
    fun 解析容器HTTP输出与错误标记() {
        val raw = "__RIOLU_STATUS__302\n__RIOLU_LOCATION__https://example.com/next\n__RIOLU_BODY__\nhello"
        val parsed = ContainerHttp.parseOutput(raw)
        assertNotNull(parsed)
        assertEquals(302, parsed!!.status)
        assertEquals("https://example.com/next", parsed.location)
        assertEquals("hello", parsed.body)
        assertNull(ContainerHttp.parseOutput("__RIOLU_ERROR__\nwget: bad address"))
        assertNull(ContainerHttp.parseOutput("__RIOLU_BODY__\nno status"))
    }

    @Test
    fun 工具清单包含容器内文件管理工具与审批标记() {
        val host = object : ToolHost {
            override suspend fun listContainerTools() = ToolOutcome("")
            override suspend fun runShell(command: String) = ToolOutcome("")
            override suspend fun readFile(path: String) = ToolOutcome("")
            override suspend fun writeFile(path: String, content: String, append: Boolean) = ToolOutcome("")
            override suspend fun listDir(path: String) = ToolOutcome("")
            override suspend fun makeDir(path: String) = ToolOutcome("")
            override suspend fun copyPath(source: String, destination: String, recursive: Boolean) = ToolOutcome("")
            override suspend fun movePath(source: String, destination: String) = ToolOutcome("")
            override suspend fun deletePath(path: String, recursive: Boolean) = ToolOutcome("")
            override suspend fun httpRequest(url: String, method: String, body: String?, headers: Map<String, String>) = ToolOutcome("")
            override suspend fun apkTool(action: String, packages: String) = ToolOutcome("")
            override suspend fun memoryTool(action: String, content: String, query: String, id: Long, limit: Int, kind: String, minScore: Double) = ToolOutcome("")
            override suspend fun memoryStoreBatch(drafts: List<MemoryDraft>) = ToolOutcome("")
            override suspend fun webSearch(query: String, engine: String, limit: Int) = ToolOutcome("")
        }
        val tools = AgentTools.registry(host).associateBy { it.spec.name }
        val fileTools = listOf("list_dir", "make_dir", "copy_path", "move_path", "delete_path")
        fileTools.forEach { name -> assertTrue("缺少工具 $name", tools.containsKey(name)) }
        listOf("make_dir", "copy_path", "move_path", "delete_path", "write_file").forEach { name ->
            assertTrue("$name 需要审批", tools[name]!!.requiresApproval(JSONObject()))
        }
        assertFalse(tools["read_file"]!!.requiresApproval(JSONObject()))
        assertFalse(tools["list_dir"]!!.requiresApproval(JSONObject("{\"path\":\".\"}")))
        val http = tools["http_request"]!!
        val props = http.spec.parameters.getJSONObject("properties")
        assertTrue(props.has("headers"))
        assertTrue(http.requiresApproval(JSONObject()))
    }
}
