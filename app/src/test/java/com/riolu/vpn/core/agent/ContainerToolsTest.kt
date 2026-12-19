package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.net.InetAddress
import org.junit.Test
import org.json.JSONObject
import com.riolu.vpn.core.agent.multimodal.PixelRect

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
    fun 容器HTTP命令包含curl请求和固定地址与结果标记() {
        val script = ContainerHttp.buildCommand(
            url = "https://example.com/search?q=a%20b",
            method = "POST",
            body = "{\"hello\":\"世界\"}",
            headers = mapOf("Content-Type" to "application/json", "User-Agent" to "RioluVPN"),
            pinnedAddresses = listOf(InetAddress.getByName("93.184.216.34")),
        )
        assertTrue(script.contains("/usr/bin/curl"))
        assertFalse(script.contains("/usr/bin/wget"))
        assertTrue(script.contains("--resolve 'example.com:443:93.184.216.34'"))
        assertTrue(script.contains("--proto '=http,https'"))
        assertTrue(script.contains("--max-redirs 0"))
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
            override suspend fun readFile(path: String, offset: Int, limit: Int) = ToolOutcome("")
            override suspend fun documentExtract(path: String, id: String, file: String, format: String, offset: Int, limit: Int) = ToolOutcome("")
            override suspend fun writeFile(path: String, content: String, append: Boolean) = ToolOutcome("")
            override suspend fun editFile(path: String, oldText: String, newText: String, replaceAll: Boolean) = ToolOutcome("")
            override suspend fun listDir(path: String, recursive: Boolean, maxDepth: Int, limit: Int) = ToolOutcome("")
            override suspend fun makeDir(path: String) = ToolOutcome("")
            override suspend fun copyPath(source: String, destination: String, recursive: Boolean) = ToolOutcome("")
            override suspend fun movePath(source: String, destination: String) = ToolOutcome("")
            override suspend fun deletePath(path: String, recursive: Boolean) = ToolOutcome("")
            override suspend fun searchFiles(pattern: String, path: String, glob: String, regex: Boolean, ignoreCase: Boolean, includeHidden: Boolean, maxResults: Int) = ToolOutcome("")
            override suspend fun findFiles(pattern: String, path: String, type: String, maxDepth: Int, includeHidden: Boolean, maxResults: Int) = ToolOutcome("")
            override suspend fun statPath(path: String) = ToolOutcome("")
            override suspend fun applyPatch(patch: String) = ToolOutcome("")
            override suspend fun chmodPath(path: String, mode: String, recursive: Boolean) = ToolOutcome("")
            override suspend fun downloadFile(url: String, path: String, overwrite: Boolean) = ToolOutcome("")
            override suspend fun httpRequest(url: String, method: String, body: String?, headers: Map<String, String>) = ToolOutcome("")
            override suspend fun apkTool(action: String, packages: String) = ToolOutcome("")
            override suspend fun memoryTool(action: String, content: String, query: String, id: Long, limit: Int, kind: String, minScore: Double, scope: String) = ToolOutcome("")
            override suspend fun memoryStoreBatch(drafts: List<MemoryDraft>) = ToolOutcome("")
            override suspend fun memorySchemaTool() = ToolOutcome("")
            override suspend fun attachmentList() = ToolOutcome("")
            override suspend fun attachmentInspect(id: String) = ToolOutcome("")
            override suspend fun attachmentExtract(id: String) = ToolOutcome("")
            override suspend fun attachmentImport(id: String, targetPath: String) = ToolOutcome("")
            override suspend fun attachmentRead(id: String, startLine: Int, endLine: Int) = ToolOutcome("")
            override suspend fun imageSlice(id: String, region: PixelRect?, blockHeight: Int, overlapY: Int, cursor: Int, limit: Int) = ToolOutcome("")
            override suspend fun videoFrames(id: String, intervalSeconds: Int, startSeconds: Int, endSeconds: Int, cursor: Int, limit: Int) = ToolOutcome("")
            override suspend fun webSearch(query: String, engine: String, limit: Int, site: String, fetchTop: Int, timeRange: String) = ToolOutcome("")
            override suspend fun webFetch(url: String, query: String, offset: Int, maxChars: Int) = ToolOutcome("")
            override suspend fun jobTool(action: String, command: String, id: String, offset: Long, lines: Int) = ToolOutcome("")
            override suspend fun checkpointTool(action: String, id: String, note: String) = ToolOutcome("")
            override suspend fun todoTool(action: String, items: List<TodoItem>, explanation: String) = ToolOutcome("")
            override suspend fun workspaceStatus() = ToolOutcome("")
            override suspend fun scratchTool(action: String, memory: ScratchMemory) = ToolOutcome("")
            override suspend fun extractDataTool(path: String, action: String, key: String, script: String, offset: Int, limit: Int) = ToolOutcome("")
            override suspend fun diffFile(path: String, other: String, checkpoint: String, context: Int, offset: Int, maxLines: Int) = ToolOutcome("")
        }
        val tools = AgentTools.registry(host).associateBy { it.spec.name }
        val fileTools = listOf(
            "list_dir", "make_dir", "copy_path", "move_path", "delete_path", "edit_file", "apply_patch",
            "search_files", "find_files", "stat_path", "chmod_path", "download_file",
        )
        fileTools.forEach { name -> assertTrue("缺少工具 $name", tools.containsKey(name)) }
        listOf(
            "make_dir", "copy_path", "move_path", "delete_path", "write_file", "edit_file",
            "apply_patch", "chmod_path", "download_file",
        ).forEach { name ->
            assertTrue("$name 需要审批", tools[name]!!.requiresApproval(JSONObject()))
        }
        listOf("search_files", "find_files", "stat_path").forEach { name ->
            assertFalse("$name 不应需要审批", tools[name]!!.requiresApproval(JSONObject()))
        }
        val extractData = tools["extract_data"]!!
        val extractProps = extractData.spec.parameters.getJSONObject("properties")
        listOf("action", "path", "key", "script", "offset", "limit").forEach { key ->
            assertTrue("extract_data 缺少参数 $key", extractProps.has(key))
        }
        assertFalse("extract_data 只读不应需要审批", extractData.requiresApproval(JSONObject("{\"action\":\"summary\",\"path\":\"a.json\"}")))
        val readProps = tools["read_file"]!!.spec.parameters.getJSONObject("properties")
        assertTrue(readProps.has("offset"))
        assertTrue(readProps.has("limit"))
        val listProps = tools["list_dir"]!!.spec.parameters.getJSONObject("properties")
        listOf("recursive", "max_depth", "limit").forEach { assertTrue("list_dir 缺少参数 $it", listProps.has(it)) }
        val searchFileProps = tools["search_files"]!!.spec.parameters.getJSONObject("properties")
        listOf("pattern", "path", "glob", "regex", "ignore_case", "include_hidden", "max_results").forEach {
            assertTrue("search_files 缺少参数 $it", searchFileProps.has(it))
        }
        val findProps = tools["find_files"]!!.spec.parameters.getJSONObject("properties")
        listOf("pattern", "path", "type", "max_depth", "include_hidden", "max_results").forEach {
            assertTrue("find_files 缺少参数 $it", findProps.has(it))
        }
        assertFalse(tools["read_file"]!!.requiresApproval(JSONObject()))
        assertFalse(tools["list_dir"]!!.requiresApproval(JSONObject("{\"path\":\".\"}")))
        val editProps = tools["edit_file"]!!.spec.parameters.getJSONObject("properties")
        listOf("path", "old_text", "new_text", "replace_all").forEach { key ->
            assertTrue("edit_file 缺少参数 $key", editProps.has(key))
        }
        val http = tools["http_request"]!!
        val props = http.spec.parameters.getJSONObject("properties")
        assertTrue(props.has("headers"))
        assertTrue(http.requiresApproval(JSONObject()))
        val searchProps = tools["web_search"]!!.spec.parameters.getJSONObject("properties")
        assertTrue(searchProps.has("site"))
        assertTrue(searchProps.has("fetch_top"))
        val fetchTool = tools["web_fetch"]!!
        val fetchProps = fetchTool.spec.parameters.getJSONObject("properties")
        listOf("url", "query", "offset", "max_chars").forEach { key ->
            assertTrue("web_fetch 缺少参数 $key", fetchProps.has(key))
        }
        assertFalse(fetchTool.requiresApproval(JSONObject()))
        val job = tools["job"]!!
        val jobProps = job.spec.parameters.getJSONObject("properties")
        listOf("action", "command", "id", "offset", "lines").forEach { key ->
            assertTrue("job 缺少参数 $key", jobProps.has(key))
        }
        assertTrue("job start 需要审批", job.requiresApproval(JSONObject("{\"action\":\"start\"}")))
        assertFalse("job logs 不应需要审批", job.requiresApproval(JSONObject("{\"action\":\"logs\"}")))
        val checkpoint = tools["checkpoint"]!!
        val checkpointProps = checkpoint.spec.parameters.getJSONObject("properties")
        listOf("action", "id", "note").forEach { key ->
            assertTrue("checkpoint 缺少参数 $key", checkpointProps.has(key))
        }
        assertTrue("checkpoint restore 需要审批", checkpoint.requiresApproval(JSONObject("{\"action\":\"restore\"}")))
        assertFalse("checkpoint create 不应需要审批", checkpoint.requiresApproval(JSONObject("{\"action\":\"create\"}")))
        val todo = tools["todo"]!!
        val todoProps = todo.spec.parameters.getJSONObject("properties")
        listOf("action", "items", "explanation").forEach { key ->
            assertTrue("todo 缺少参数 $key", todoProps.has(key))
        }
        assertFalse("todo 不应需要审批", todo.requiresApproval(JSONObject("{\"action\":\"write\"}")))
        val scratch = tools["scratch"]!!
        val scratchProps = scratch.spec.parameters.getJSONObject("properties")
        assertEquals(setOf("action"), scratchProps.keyNames())
        assertFalse("scratch status 不应需要审批", scratch.requiresApproval(JSONObject("{\"action\":\"status\"}")))
        assertTrue("scratch clear 需要审批", scratch.requiresApproval(JSONObject("{\"action\":\"clear\"}")))
        val taskMemory = tools["task_memory"]!!
        val taskMemoryProps = taskMemory.spec.parameters.getJSONObject("properties")
        listOf("action", "goal", "status", "notes", "facts", "next", "artifacts").forEach { key ->
            assertTrue("task_memory 缺少参数 $key", taskMemoryProps.has(key))
        }
        assertFalse("task_memory 不应需要审批", taskMemory.requiresApproval(JSONObject("{\"action\":\"write\"}")))
        val workspace = tools["workspace_status"]!!
        assertEquals(setOf("type", "properties"), workspace.spec.parameters.keyNames())
        assertFalse("workspace_status 不应需要审批", workspace.requiresApproval(JSONObject()))
        // 记忆工具拆成检索、保存、整理三件，各自只带相关参数
        val memorySearch = tools["memory_search"]!!
        val memorySearchProps = memorySearch.spec.parameters.getJSONObject("properties")
        assertEquals(setOf("action", "query", "limit", "kind", "min_score"), memorySearchProps.keyNames())
        assertFalse("memory_search 不应需要审批", memorySearch.requiresApproval(JSONObject("{\"action\":\"search\"}")))
        val memorySave = tools["memory_save"]!!
        val memorySaveProps = memorySave.spec.parameters.getJSONObject("properties")
        assertEquals(setOf("content", "kind", "scope"), memorySaveProps.keyNames())
        assertFalse("工作区记忆保存免审批", memorySave.requiresApproval(JSONObject("{\"content\":\"x\",\"scope\":\"workspace\"}")))
        assertTrue("全局记忆保存需审批", memorySave.requiresApproval(JSONObject("{\"content\":\"x\",\"scope\":\"global\"}")))
        val memoryReview = tools["memory_review"]!!
        val memoryReviewProps = memoryReview.spec.parameters.getJSONObject("properties")
        assertEquals(setOf("action", "id", "limit"), memoryReviewProps.keyNames())
        assertTrue("批准全局记忆需审批", memoryReview.requiresApproval(JSONObject("{\"action\":\"approve\",\"id\":1}")))
        assertTrue("删除记忆需审批", memoryReview.requiresApproval(JSONObject("{\"action\":\"delete\",\"id\":1}")))
        assertFalse("查看待审批免审批", memoryReview.requiresApproval(JSONObject("{\"action\":\"pending\"}")))
        val diffFile = tools["diff_file"]!!
        val diffProps = diffFile.spec.parameters.getJSONObject("properties")
        listOf("path", "other", "checkpoint", "context", "offset", "max_lines").forEach { key ->
            assertTrue("diff_file 缺少参数 $key", diffProps.has(key))
        }
        assertFalse("diff_file 不应需要审批", diffFile.requiresApproval(JSONObject("{\"path\":\"a.txt\"}")))
        val askUser = tools["ask_user"]!!
        val askProps = askUser.spec.parameters.getJSONObject("properties")
        assertTrue("ask_user 缺少 questions", askProps.has("questions"))
        assertFalse("ask_user 不应走审批", askUser.requiresApproval(JSONObject("{\"questions\":[]}")))
        listOf("search_and_fetch", "memory", "workspace").forEach { removed ->
            assertFalse("工具 $removed 应已移除或拆分", tools.containsKey(removed))
        }
    }

    @Test
    fun 编辑工具精确替换并校验唯一性() {
        val unique = ContainerFiles.applyEdit("第一行\nhello world\n最后一行", "hello world", "hello Kotlin", false)
        assertEquals(1, unique.count)
        assertEquals("第一行\nhello Kotlin\n最后一行", unique.content)

        val duplicated = ContainerFiles.applyEdit("foo foo foo", "foo", "bar", false)
        assertEquals(3, duplicated.count)
        assertNotNull(duplicated.error)

        val all = ContainerFiles.applyEdit("foo foo foo", "foo", "bar", true)
        assertEquals(3, all.count)
        assertEquals("bar bar bar", all.content)

        val missing = ContainerFiles.applyEdit("abc", "not-found", "x", false)
        assertTrue(missing.error != null)
        val same = ContainerFiles.applyEdit("abc", "abc", "abc", false)
        assertTrue(same.error != null)
        val command = ContainerFiles.editReadCommand("/root/note.txt")
        assertTrue(command.contains("/bin/base64"))
        assertTrue(command.contains("EDIT_MAX_BYTES") || command.contains(ContainerFiles.EDIT_MAX_BYTES.toString()))
    }

    private fun JSONObject.keyNames(): Set<String> = keys().asSequence().toSet()
}
