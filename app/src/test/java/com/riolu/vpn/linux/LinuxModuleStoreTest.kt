package com.riolu.vpn.linux

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class LinuxModuleStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var root: File
    private lateinit var rootfs: File
    private lateinit var modulesRoot: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        root = temp.newFolder("env")
        rootfs = File(root, "rootfs")
        File(rootfs, "bin").mkdirs()
        File(rootfs, "bin/busybox").writeText("busybox")
        modulesRoot = File(root, "modules")
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun moduleManifestParsesSourcesAndRequiredFiles() {
        val text = "{" +
            "\"schema\":1,\"modules\":[{" +
            "\"id\":\"ocr\",\"displayName\":\"OCR\",\"description\":\"d\",\"version\":\"1.0.0\"," +
            "\"sha256\":\"pending-build\",\"sizeBytes\":0," +
            "\"url\":\"https://example.com/ocr.tar.gz\"," +
            "\"mirrors\":[{\"name\":\"m1\",\"url\":\"https://mirror.example.com/ocr.tar.gz\"}," +
            "{\"name\":\"dup\",\"url\":\"https://example.com/ocr.tar.gz\"}]," +
            "\"requiredFiles\":[\"bin/ocr-runtime\",\"../evil\",\"/abs\"]}]}"
        val specs = LinuxModuleManifestParser.parse(text)
        assertEquals(1, specs.size)
        val spec = specs.first()
        assertEquals("ocr", spec.id)
        assertEquals("1.0.0", spec.version)
        assertFalse(spec.sha256Resolved())
        assertEquals(2, spec.sources.size)
        assertEquals("https://example.com/ocr.tar.gz", spec.sources.first().url)
        assertEquals(listOf("bin/ocr-runtime"), spec.requiredFiles)

        val bad = LinuxModuleManifestParser.parse("{\"modules\":[{\"id\":\"Bad Id\",\"displayName\":\"x\",\"version\":\"1\"}]}")
        assertTrue(bad.isEmpty())
    }

    @Test
    fun unpublishedModuleIsUnavailableWithoutNetworkRequest() = runBlocking {
        val spec = spec(sha = LinuxModuleSpec.PENDING_SHA, url = server.url("/ocr.tar.gz").toString())
        val store = LinuxModuleStore(modulesRoot, rootfs, listOf(spec))
        assertFalse(store.install("ocr"))
        assertTrue(store.states.value.getValue("ocr") is LinuxModuleState.Unavailable)
        assertEquals(0, server.requestCount)
        assertFalse(File(rootfs, "var/lib/riolu/ocr").exists())
    }

    @Test
    fun installVerifiesExtractsAndWritesMarker() = runBlocking {
        val archive = moduleArchive(includeRequired = true)
        val sha = sha256(archive)
        val spec = spec(sha = sha, size = archive.size.toLong(), url = server.url("/ocr.tar.gz").toString())
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(archive)))
        val store = LinuxModuleStore(modulesRoot, rootfs, listOf(spec))
        assertTrue(store.install("ocr"))
        val state = store.states.value.getValue("ocr")
        assertTrue(state is LinuxModuleState.Installed)
        assertEquals("1.0.0", (state as LinuxModuleState.Installed).version)
        val target = File(rootfs, "var/lib/riolu/ocr")
        assertTrue(File(target, "bin/ocr-runtime").isFile)
        assertTrue(File(target, "models/det.onnx").isFile)
        assertTrue(File(target, "dict/keys.txt").isFile)
        val marker = File(target, LinuxModuleStore.MARKER_NAME).readText()
        assertTrue(marker.contains("\"sha256\":\"" + sha + "\""))
        assertFalse(File(modulesRoot, "ocr/1.0.0.tar.gz.part").exists())
        val request = server.takeRequest()
        assertEquals("/ocr.tar.gz", request.path)
        assertTrue(store.isInstalled(spec))
        store.refresh()
        assertTrue(store.states.value.getValue("ocr") is LinuxModuleState.Installed)
    }

    @Test
    fun checksumMismatchFailsAndRemovesPartialFile() = runBlocking {
        val archive = moduleArchive(includeRequired = true)
        val spec = spec(sha = "deadbeef", size = archive.size.toLong(), url = server.url("/ocr.tar.gz").toString())
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(archive)))
        val store = LinuxModuleStore(modulesRoot, rootfs, listOf(spec))
        assertFalse(store.install("ocr"))
        val state = store.states.value.getValue("ocr")
        assertTrue(state is LinuxModuleState.Failed)
        assertTrue((state as LinuxModuleState.Failed).message.contains("校验"))
        assertFalse(File(modulesRoot, "ocr/1.0.0.tar.gz.part").exists())
        assertFalse(File(rootfs, "var/lib/riolu/ocr").exists())
    }

    @Test
    fun resumeFromPartialFileSendsRangeAndInstalls() = runBlocking {
        val archive = moduleArchive(includeRequired = true)
        val sha = sha256(archive)
        val split = archive.size / 2
        val spec = spec(sha = sha, size = archive.size.toLong(), url = server.url("/ocr.tar.gz").toString())
        val cache = File(modulesRoot, "ocr").apply { mkdirs() }
        File(cache, "1.0.0.tar.gz.part").writeBytes(archive.copyOfRange(0, split))
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setBody(Buffer().write(archive.copyOfRange(split, archive.size))),
        )
        val store = LinuxModuleStore(modulesRoot, rootfs, listOf(spec))
        assertTrue(store.states.value.getValue("ocr") is LinuxModuleState.Paused)
        assertTrue(store.install("ocr"))
        val request = server.takeRequest()
        assertEquals("bytes=" + split + "-", request.getHeader("Range"))
        assertTrue(store.states.value.getValue("ocr") is LinuxModuleState.Installed)
    }

    @Test
    fun missingRequiredFileFailsExtraction() = runBlocking {
        val archive = moduleArchive(includeRequired = false)
        val spec = spec(sha = sha256(archive), size = archive.size.toLong(), url = server.url("/ocr.tar.gz").toString())
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(archive)))
        val store = LinuxModuleStore(modulesRoot, rootfs, listOf(spec))
        assertFalse(store.install("ocr"))
        val state = store.states.value.getValue("ocr") as LinuxModuleState.Failed
        assertTrue(state.message.contains("缺少文件"))
        assertFalse(File(rootfs, "var/lib/riolu/ocr").exists())
    }

    @Test
    fun installRequiresRootfsEnvironment() = runBlocking {
        rootfs.deleteRecursively()
        val archive = moduleArchive(includeRequired = true)
        val spec = spec(sha = sha256(archive), size = archive.size.toLong(), url = server.url("/ocr.tar.gz").toString())
        val store = LinuxModuleStore(modulesRoot, rootfs, listOf(spec))
        assertFalse(store.install("ocr"))
        val state = store.states.value.getValue("ocr") as LinuxModuleState.Failed
        assertTrue(state.message.contains("Linux 环境"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun removeDeletesOnlyModuleDirectory() = runBlocking {
        val archive = moduleArchive(includeRequired = true)
        val spec = spec(sha = sha256(archive), size = archive.size.toLong(), url = server.url("/ocr.tar.gz").toString())
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(archive)))
        val store = LinuxModuleStore(modulesRoot, rootfs, listOf(spec))
        assertTrue(store.install("ocr"))
        assertTrue(store.remove("ocr"))
        assertFalse(File(rootfs, "var/lib/riolu/ocr").exists())
        assertTrue(File(rootfs, "bin/busybox").isFile)
        assertTrue(store.states.value.getValue("ocr") is LinuxModuleState.NotInstalled)
    }

    private fun spec(
        sha: String,
        size: Long = 0L,
        url: String,
    ): LinuxModuleSpec = LinuxModuleSpec(
        id = "ocr",
        displayName = "本地 OCR 文字识别",
        description = "test",
        version = "1.0.0",
        sha256 = sha,
        sizeBytes = size,
        sources = listOf(LinuxEnvSource("测试源", url)),
        requiredFiles = listOf("bin/ocr-runtime", "models/det.onnx", "dict/keys.txt"),
    )

    private fun moduleArchive(includeRequired: Boolean): ByteArray {
        val entries = LinkedHashMap<String, ByteArray>()
        entries["bin/ocr-runtime"] = "#!/bin/sh\n".toByteArray()
        if (includeRequired) {
            entries["models/det.onnx"] = "det".toByteArray()
            entries["dict/keys.txt"] = "a\nb\n".toByteArray()
        }
        return tarGz(entries)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun tarGz(entries: Map<String, ByteArray>): ByteArray {
        val raw = ByteArrayOutputStream()
        for ((name, data) in entries) {
            val header = ByteArray(512)
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            System.arraycopy(nameBytes, 0, header, 0, minOf(nameBytes.size, 100))
            writeOctal(header, 100, 8, 493L)
            writeOctal(header, 108, 8, 0L)
            writeOctal(header, 116, 8, 0L)
            writeOctal(header, 124, 12, data.size.toLong())
            writeOctal(header, 136, 12, 0L)
            header[156] = '0'.code.toByte()
            val magic = "ustar".toByteArray(Charsets.US_ASCII)
            System.arraycopy(magic, 0, header, 257, magic.size)
            header[263] = '0'.code.toByte()
            header[264] = '0'.code.toByte()
            raw.write(header)
            raw.write(data)
            val pad = (512 - (data.size % 512)) % 512
            if (pad > 0) raw.write(ByteArray(pad))
        }
        raw.write(ByteArray(1024))
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { it.write(raw.toByteArray()) }
        return compressed.toByteArray()
    }

    private fun writeOctal(header: ByteArray, offset: Int, length: Int, value: Long) {
        val text = java.lang.Long.toOctalString(value).padStart(length - 1, '0')
        val bytes = text.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, header, offset, minOf(bytes.size, length - 1))
        header[offset + length - 1] = 0
    }
}
