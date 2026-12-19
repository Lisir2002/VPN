package com.riolu.vpn.core.agent

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Proxy

class AttachmentBridgeTest {

    private fun registry(host: ToolHost) = CodeModeRegistry(AgentTools.registry(host))

    private fun okHost(): ToolHost = Proxy.newProxyInstance(
        ToolHost::class.java.classLoader,
        arrayOf(ToolHost::class.java),
    ) { _, _, _ -> ToolOutcome("ok") } as ToolHost

    private fun runTool(host: ToolHost, name: String, args: JSONObject) = runBlocking {
        registry(host).tool(name)!!.run(args)
    }

    @Test
    fun `魔数识别 PNG 为图像`() {
        val header = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val result = AttachmentTypeDetector.detect("photo.png", header)
        assertEquals(AttachmentType.IMAGE, result.mainType)
        assertTrue(result.tags.contains(AttachmentType.IMAGE))
    }

    @Test
    fun `魔数识别 PDF 为文档`() {
        val result = AttachmentTypeDetector.detect("book.pdf", "%PDF".toByteArray())
        assertEquals(AttachmentType.DOCUMENT, result.mainType)
    }

    @Test
    fun `魔数识别 Zip 为压缩包`() {
        val result = AttachmentTypeDetector.detect("data.zip", "PK".toByteArray())
        assertEquals(AttachmentType.ARCHIVE, result.mainType)
    }

    @Test
    fun `APK 同时标记安装包与压缩包`() {
        val result = AttachmentTypeDetector.detect("app.apk", "PK".toByteArray())
        assertEquals(AttachmentType.ARCHIVE, result.mainType)
        assertTrue(result.tags.contains(AttachmentType.PACKAGE))
        assertTrue(result.tags.contains(AttachmentType.ARCHIVE))
    }

    @Test
    fun `SVG 同时标记图像与文本`() {
        val result = AttachmentTypeDetector.detect("icon.svg", "<svg>".toByteArray())
        assertEquals(AttachmentType.IMAGE, result.mainType)
        assertTrue(result.tags.contains(AttachmentType.IMAGE))
        assertTrue(result.tags.contains(AttachmentType.TEXT))
    }

    @Test
    fun `无法识别的扩展名归为未知二进制`() {
        val result = AttachmentTypeDetector.detect("mystery.xyz", ByteArray(0))
        assertEquals(AttachmentType.UNKNOWN, result.mainType)
    }

    @Test
    fun `展示名清洗控制字符并兜底空名`() {
        assertEquals("readme", AttachmentFiles.sanitizeDisplayName("read\u0001me"))
        assertEquals("未命名附件", AttachmentFiles.sanitizeDisplayName("   \n\t "))
    }

    @Test
    fun `存储名使用 UUID 与清洗后的扩展名`() {
        val storage = AttachmentFiles.safeStorageName("报表.PDF", "uuid-1")
        assertTrue(storage.startsWith("uuid-1."))
        assertTrue(storage.endsWith("pdf"))
    }

    private fun tempRoot(): File =
        File(System.getProperty("java.io.tmpdir"), "att-test-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun `路径穿越被拒绝`() {
        val root = File(tempRoot(), "inbox")
        root.mkdirs()
        assertNull(AttachmentFiles.resolveChildSafe(root, "../escape.txt"))
        assertNull(AttachmentFiles.resolveChildSafe(root, "/etc/passwd"))
        assertNotNull(AttachmentFiles.resolveChildSafe(root, "normal.txt"))
    }

    @Test
    fun `空文件 SHA-256 与已知摘要一致`() {
        val empty = File(tempRoot(), "empty")
        empty.writeBytes(ByteArray(0))
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            AttachmentFiles.sha256(empty),
        )
    }

    @Test
    fun `记录可在收件箱存储中往返`() {
        val root = File(tempRoot(), "conv")
        val store = AttachmentStore(root)
        val record = AttachmentRecord(
            id = "r1",
            originalName = "note.txt",
            storageName = "r1.txt",
            relativePath = "files/r1.txt",
            mime = "text/plain",
            mainType = AttachmentType.TEXT,
        )
        store.upsert(record)
        val loaded = store.get("r1")
        assertNotNull(loaded)
        assertEquals("note.txt", loaded!!.originalName)
        assertTrue(store.remove("r1"))
        assertNull(store.get("r1"))
    }

    @Test
    fun `流接收后落盘识别并持久化`() {
        val root = tempRoot()
        val inbox = AttachmentInbox(root)
        val bytes = "hello inbox".toByteArray(Charsets.UTF_8)
        val record = inbox.ingest(
            conversationId = "conv-1",
            messageId = "m1",
            originalName = "note.txt",
            declaredMime = "text/plain",
            source = bytes.inputStream(),
            workspaceId = "ws-1",
        )
        assertEquals(AttachmentStatus.IDENTIFIED, record.status)
        assertEquals(AttachmentType.TEXT, record.mainType)
        assertEquals(bytes.size.toLong(), record.size)
        assertTrue(record.sha256.isNotBlank())
        assertTrue(inbox.sourceFile("conv-1", record).isFile)
        assertNotNull(inbox.get("conv-1", record.id))
    }

    @Test
    fun `终态状态集合覆盖失败与取消`() {
        assertTrue(AttachmentStatus.TERMINAL.contains(AttachmentStatus.FAILED))
        assertTrue(AttachmentStatus.TERMINAL.contains(AttachmentStatus.CANCELLED))
        assertTrue(AttachmentStatus.TERMINAL.contains(AttachmentStatus.UNDERSTANDABLE))
        assertFalse(AttachmentStatus.TERMINAL.contains(AttachmentStatus.RECEIVING))
    }

    @Test
    fun `查看与提取缺少附件编号返回错误`() {
        val host = okHost()
        val inspectErr = runTool(host, "attachment_inspect", JSONObject())
        assertTrue(inspectErr.isError)
        assertTrue(inspectErr.output.contains("参数名必须是 id"))
        val extractErr = runTool(host, "attachment_extract", JSONObject())
        assertTrue(extractErr.isError)
        assertTrue(extractErr.output.contains("参数名必须是 id"))
        assertTrue(runTool(host, "attachment_import", JSONObject()).isError)
    }

    @Test
    fun `导入工作区需要审批`() {
        val tool = registry(okHost()).tool("attachment_import")!!
        assertNotNull(tool.approvalCheck)
        assertTrue(tool.approvalCheck!!.invoke(JSONObject()))
    }

    @Test
    fun `注册表工具与元信息条目一一对应`() {
        val registry = registry(okHost())
        val names = registry.tools.map { it.spec.name }.toSet()
        val metadata = registry.metadataNames()
        assertEquals(names, metadata)
        assertTrue(names.contains("attachment_list"))
        assertTrue(names.contains("attachment_inspect"))
        assertTrue(names.contains("attachment_extract"))
        assertTrue(names.contains("attachment_import"))
    }

    @Test
    fun `image_slice 已登记为只读附件工具并带切片参数`() {        val registry = registry(okHost())
        val tool = registry.tool("image_slice")
        assertNotNull(tool)
        val meta = registry.meta("image_slice")
        assertNotNull(meta)
        assertEquals("附件与文件", meta!!.group)
        assertTrue(meta.readOnly)
        assertFalse(tool!!.requiresApproval(JSONObject()))
        val props = tool.spec.parameters.getJSONObject("properties")
        assertTrue(props.has("id"))
        assertTrue(props.has("region"))
        assertTrue(props.has("block_height"))
        assertTrue(props.has("overlap"))
        val region = props.getJSONObject("region").getJSONObject("properties")
        listOf("x", "y", "w", "h").forEach { assertTrue(region.has(it)) }
    }

    @Test
    fun `切片产物合成为可编码图像记录并保留源附件信息`() {
        val slice = SliceRecord(
            id = "att-1-s1",
            sourceAttachmentId = "att-1",
            sourceMessageId = "m1",
            sourceOriginalName = "长截图.jpg",
            index = 1,
            x = 0,
            y = 0,
            width = 720,
            height = 1600,
            overlapTop = 0,
            overlapBottom = 80,
            sourceWidth = 720,
            sourceHeight = 3200,
            mime = "image/jpeg",
            size = 220_000L,
            relativePath = "slices/att-1/att-1-s1.jpg",
            createdAt = System.currentTimeMillis(),
        )
        val record = slice.asAttachmentRecord("conv-a")
        assertEquals("att-1-s1", record.id)
        assertEquals("长截图.jpg", record.originalName)
        assertEquals(AttachmentType.IMAGE, record.mainType)
        assertEquals("conv-a", record.conversationId)
        assertEquals("m1", record.messageId)
        assertFalse(record.missing)
        assertTrue(record.extractable)
        assertEquals("slices/att-1/att-1-s1.jpg", record.relativePath)
    }

    @Test
    fun `切片计划参数包含分页游标与返回上限`() {
        val props = registry(okHost()).tool("image_slice")!!.spec.parameters.getJSONObject("properties")
        assertTrue(props.has("cursor"))
        assertTrue(props.has("limit"))
        assertTrue(props.has("block_height"))
    }

    @Test
    fun `切片记录持久化保留坐标映射字段并可换算回源图`() {
        val root = File(tempRoot(), "slice-store")
        val store = SliceStore(root)
        val record = SliceRecord(
            id = "att-1-abc123-b3",
            sourceAttachmentId = "att-1",
            sourceMessageId = "m1",
            sourceOriginalName = "长截图.jpg",
            index = 3,
            x = 0,
            y = 1600,
            width = 1080,
            height = 1536,
            overlapTop = 80,
            overlapBottom = 80,
            sourceWidth = 1080,
            sourceHeight = 32360,
            mime = "image/jpeg",
            size = 180_000L,
            relativePath = "slices/att-1/att-1-abc123-b3.jpg",
            createdAt = 1L,
            outputWidth = 1080,
            outputHeight = 1536,
            scale = 1f,
            planTag = "abc123",
            totalBlocks = 23,
        )
        store.upsertAll(listOf(record))
        val loaded = store.get(record.id)
        assertNotNull(loaded)
        assertEquals(record, loaded)
        val mapping = loaded!!.mapping()
        assertEquals(0, mapping.sourceX)
        assertEquals(1600, mapping.sourceY)
        assertEquals(1080, mapping.sourceWidth)
        assertEquals(32360, mapping.sourceHeight)
        assertEquals(1080, mapping.sourceRegionWidth)
        assertEquals(1536, mapping.sourceRegionHeight)
        assertEquals(1f, mapping.scale, 0.0001f)
        assertTrue(mapping.partial)
        assertTrue(mapping.formula().contains("+ 1600"))
    }

    @Test
    fun `旧切片记录缺少输出字段时退回源区域尺寸`() {
        val legacy = JSONObject(
            "{\"id\":\"old-s1\",\"sourceAttachmentId\":\"att-1\",\"sourceMessageId\":\"m1\"," +
                "\"sourceOriginalName\":\"a.jpg\",\"index\":1,\"x\":10,\"y\":20,\"width\":400," +
                "\"height\":800,\"sourceWidth\":400,\"sourceHeight\":800," +
                "\"relativePath\":\"slices/att-1/old-s1.jpg\",\"createdAt\":1}",
        )
        val record = SliceRecord.decode(legacy)
        assertEquals(400, record.effectiveOutputWidth)
        assertEquals(800, record.effectiveOutputHeight)
        assertEquals(1f, record.scale, 0.0001f)
        assertEquals(1f, record.mapping().scale, 0.0001f)
        assertTrue(record.planTag.isEmpty())
        assertEquals(0, record.totalBlocks)
    }

    @Test
    fun `接收流失败时保留 FAILED 记录并归属指定会话`() {
        val inbox = AttachmentInbox(tempRoot())
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("读取失败")
        }
        val record = inbox.ingest(
            conversationId = "conv-1",
            messageId = "m1",
            originalName = "broken.jpg",
            declaredMime = "image/jpeg",
            source = broken,
            workspaceId = "ws-1",
        )
        assertEquals(AttachmentStatus.FAILED, record.status)
        assertEquals("conv-1", record.conversationId)
        assertEquals("ws-1", record.workspaceId)
        assertNotNull(inbox.get("conv-1", record.id))
        assertTrue(inbox.get("conv-1", record.id)!!.error.isNotBlank())
    }
}
