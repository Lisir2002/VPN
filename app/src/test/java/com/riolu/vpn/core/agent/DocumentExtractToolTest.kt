package com.riolu.vpn.core.agent

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class DocumentExtractToolTest {

    private fun registry(host: ToolHost) = CodeModeRegistry(AgentTools.registry(host))

    private fun runTool(host: ToolHost, name: String, args: JSONObject) = runBlocking {
        registry(host).tool(name)!!.run(args)
    }

    private fun okHost(): ToolHost = Proxy.newProxyInstance(
        ToolHost::class.java.classLoader,
        arrayOf(ToolHost::class.java),
    ) { _, _, _ -> ToolOutcome("ok") } as ToolHost

    @Test
    fun registryContainsDocumentExtractWithExpectedParameters() {
        val tool = registry(okHost()).tool("document_extract")
        assertTrue(tool != null)
        val schema = tool!!.spec.parameters.toString()
        assertTrue(schema.contains("path"))
        assertTrue(schema.contains("id"))
        assertTrue(schema.contains("format"))
        assertTrue(schema.contains("offset"))
        assertTrue(schema.contains("limit"))
        assertTrue(schema.contains("file"))
    }

    @Test
    fun missingBothPathAndIdIsRejected() {
        val result = runTool(okHost(), "document_extract", JSONObject())
        assertTrue(result.isError)
        assertTrue(result.output.contains("path 或 id"))
    }

    @Test
    fun pathAndIdTogetherAreRejected() {
        val args = JSONObject().put("path", "/root/a.docx").put("id", "abc")
        val result = runTool(okHost(), "document_extract", args)
        assertTrue(result.isError)
        assertTrue(result.output.contains("只能二选一"))
    }

    @Test
    fun validCallForwardsDefaultsAndArguments() {
        val calls = mutableListOf<String>()
        val host = Proxy.newProxyInstance(
            ToolHost::class.java.classLoader,
            arrayOf(ToolHost::class.java),
        ) { _, method, args ->
            if (method.name == "documentExtract") {
                // Kotlin suspend 方法经动态代理调用时，末尾会附带 Continuation 参数
                val values = (args ?: emptyArray()).take(6).map { it?.toString() ?: "" }
                calls += values.joinToString("|")
            }
            ToolOutcome("ok")
        } as ToolHost
        val pathResult = runTool(
            host,
            "document_extract",
            JSONObject().put("path", "/root/a.docx").put("offset", 3).put("limit", 50),
        )
        assertEquals("ok", pathResult.output)
        assertEquals("/root/a.docx|||auto|3|50", calls.last())
        val idResult = runTool(host, "document_extract", JSONObject().put("id", "abc").put("format", "pptx"))
        assertEquals("ok", idResult.output)
        assertEquals("|abc||pptx|1|200", calls.last())
        val fileResult = runTool(
            host,
            "document_extract",
            JSONObject().put("id", "arc").put("file", "src/main.py").put("offset", 5),
        )
        assertEquals("ok", fileResult.output)
        assertEquals("|arc|src/main.py|auto|5|200", calls.last())
    }

    @Test
    fun detectorClassifiesOoxmlAsDocumentWithArchiveTag() {
        val pk = "PK".toByteArray()
        for (name in listOf("report.docx", "sheet.xlsx", "deck.pptx", "note.odt")) {
            val detection = AttachmentTypeDetector.detect(name, pk)
            assertEquals(AttachmentType.DOCUMENT, detection.mainType)
            assertTrue(detection.tags.contains(AttachmentType.ARCHIVE))
        }
        val plainZip = AttachmentTypeDetector.detect("data.zip", pk)
        assertEquals(AttachmentType.ARCHIVE, plainZip.mainType)
    }
}
