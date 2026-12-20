package com.riolu.vpn.linux.ocr

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LinuxOcrAdapterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val artifact: OcrArtifact = OcrModels.preferred.copy(sha256 = "pkg-sha-123")

    @Test
    fun runtimeProbeRequiresResolvedShaAndAllFiles() {
        val rootfs = temp.newFolder("rootfs")
        val pending = OcrRuntimeProbe.probe(rootfs, OcrModels.preferred)
        assertFalse(pending.ready)
        assertTrue(pending.reason.contains("SHA-256"))

        val missing = OcrRuntimeProbe.probe(rootfs, artifact)
        assertFalse(missing.ready)
        assertTrue(missing.reason.contains("未安装"))

        prepareRuntime(rootfs, artifact)
        val ready = OcrRuntimeProbe.probe(rootfs, artifact)
        assertTrue(ready.ready)
        assertNotNull(ready.marker)

        File(rootfs, "var/lib/riolu/ocr/models/" + artifact.recModel).delete()
        val broken = OcrRuntimeProbe.probe(rootfs, artifact)
        assertFalse(broken.ready)
        assertTrue(broken.reason.contains("缺失"))
    }

    @Test
    fun runtimeProbeRejectsMarkerShaMismatch() {
        val rootfs = temp.newFolder("rootfs-mismatch")
        prepareRuntime(rootfs, artifact, markerSha = "other-sha")
        val status = OcrRuntimeProbe.probe(rootfs, artifact)
        assertFalse(status.ready)
        assertTrue(status.reason.contains("校验值"))
    }

    @Test
    fun recognizeReturnsParsedResultAndCleansTempDir() = runBlocking {
        val rootfs = temp.newFolder("rootfs-ok")
        prepareRuntime(rootfs, artifact)
        val hostTmp = temp.newFolder("tmp-ok")
        val json = "{\"engine\":\"onnxruntime\",\"modelVersion\":\"PP-OCRv6-small\",\"language\":\"zh\",\"elapsedMs\":123," +
            "\"status\":\"Ready\",\"failures\":[],\"blocks\":[{\"text\":\"你好\",\"confidence\":0.98," +
            "\"x\":1,\"y\":2,\"width\":30,\"height\":12,\"page\":1}]}"
        val host = FakeHost(rootfs, hostTmp, result = OcrRunResult(json, 0))
        val image = File(temp.root, "page.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val adapter = LinuxOcrAdapter(host, artifact, OcrLimits.Default)
        assertTrue(adapter.ready())
        val result = adapter.recognize(image, "zh")
        assertEquals(OcrStatus.Ready, result.status)
        assertEquals(1, result.blocks.size)
        assertEquals("你好", result.fullText())
        assertEquals(0.98, result.averageConfidence(), 0.0001)
        assertEquals(123L, result.elapsedMs)
        assertTrue(host.inputObserved)
        val task = JSONObject(host.taskJson ?: error("task json missing"))
        assertEquals(1, task.getJSONArray("inputs").length())
        assertTrue(task.getJSONArray("inputs").getString(0).startsWith("/tmp/ocr/ocr-"))
        assertTrue(task.getString("tempDir").endsWith("/out"))
        assertEquals(2, task.getJSONObject("limits").getInt("maxThreads"))
        assertTrue(host.lastCommand.orEmpty().contains("/var/lib/riolu/ocr/bin/ocr-runtime --task /tmp/ocr/ocr-"))
        assertTrue(host.lastCommand.orEmpty().contains("--workdir /var/lib/riolu/ocr"))
        assertEquals(60_000L, host.lastTimeoutMs)
        val left = File(hostTmp, "ocr").listFiles()
        assertTrue(left == null || left.isEmpty())
    }

    @Test
    fun nonzeroExitWithReadyJsonBecomesPartial() = runBlocking {
        val rootfs = temp.newFolder("rootfs-partial")
        prepareRuntime(rootfs, artifact)
        val hostTmp = temp.newFolder("tmp-partial")
        val json = "{\"engine\":\"onnxruntime\",\"modelVersion\":\"v\",\"language\":\"\",\"elapsedMs\":0," +
            "\"status\":\"Ready\",\"failures\":[],\"blocks\":[{\"text\":\"A\",\"confidence\":0.9," +
            "\"x\":0,\"y\":0,\"width\":1,\"height\":1,\"page\":1}]}"
        val host = FakeHost(rootfs, hostTmp, result = OcrRunResult(json, 7))
        val image = File(temp.root, "p.png").apply { writeBytes(byteArrayOf(9)) }
        val result = LinuxOcrAdapter(host, artifact).recognize(image, "en")
        assertEquals(OcrStatus.Partial, result.status)
        assertTrue(result.failures.any { it.contains("退出码 7") })
        assertEquals("en", result.language)
        assertTrue(result.elapsedMs >= 0L)
    }

    @Test
    fun invalidJsonAndTimeoutReturnFailedWithoutBlocks() = runBlocking {
        val rootfs = temp.newFolder("rootfs-fail")
        prepareRuntime(rootfs, artifact)
        val hostTmp = temp.newFolder("tmp-fail")
        val image = File(temp.root, "bad.jpg").apply { writeBytes(byteArrayOf(1)) }

        val badHost = FakeHost(rootfs, hostTmp, result = OcrRunResult("boom", 2))
        val bad = LinuxOcrAdapter(badHost, artifact).recognize(image, "")
        assertEquals(OcrStatus.Failed, bad.status)
        assertTrue(bad.blocks.isEmpty())
        assertTrue(bad.failures.first().contains("退出码 2"))
        assertEquals(artifact.engine, bad.engine)

        val textHost = FakeHost(rootfs, hostTmp, result = OcrRunResult("not json", 0))
        val text = LinuxOcrAdapter(textHost, artifact).recognize(image, "zh")
        assertEquals(OcrStatus.Failed, text.status)
        assertTrue(text.failures.first().contains("JSON"))

        val timeoutHost = FakeHost(rootfs, hostTmp, result = OcrRunResult("", -1))
        val timeout = LinuxOcrAdapter(timeoutHost, artifact).recognize(image, "zh")
        assertEquals(OcrStatus.Failed, timeout.status)
        assertTrue(timeout.failures.first().contains("超时"))
    }

    @Test
    fun notReadyDoesNotExecuteCommand() = runBlocking {
        val rootfs = temp.newFolder("rootfs-not-ready")
        val hostTmp = temp.newFolder("tmp-not-ready")
        val host = FakeHost(rootfs, hostTmp, result = OcrRunResult("{}", 0))
        val image = File(temp.root, "x.png").apply { writeBytes(byteArrayOf(1)) }
        val adapter = LinuxOcrAdapter(host, artifact)
        assertFalse(adapter.ready())
        assertTrue(adapter.unavailableReason().contains("未安装"))
        val result = adapter.recognize(image, "zh")
        assertEquals(OcrStatus.Failed, result.status)
        assertEquals("none", result.engine)
        assertTrue(result.blocks.isEmpty())
        assertEquals(null, host.lastCommand)
    }

    @Test
    fun taskJsonSerializesInputsLimitsAndTempDir() {
        val limits = OcrLimits.Default.copy(maxThreads = 3, maxPages = 5, concurrency = 2)
        val task = OcrTask(
            inputs = listOf("/tmp/ocr/a/input.png"),
            limits = limits,
            tempDir = "/tmp/ocr/a/out",
            taskFile = "/tmp/ocr/a/task.json",
        )
        val json = task.toJson()
        assertEquals("/tmp/ocr/a/input.png", json.getJSONArray("inputs").getString(0))
        assertEquals(3, json.getJSONObject("limits").getInt("maxThreads"))
        assertEquals(5, json.getJSONObject("limits").getInt("maxPages"))
        assertEquals(2, json.getJSONObject("limits").getInt("concurrency"))
        assertEquals("/tmp/ocr/a/out", json.getString("tempDir"))
        assertFalse(json.getBoolean("cancelled"))
    }

    @Test
    fun extractJsonObjectHandlesLeadingLogLines() {
        val root = LinuxOcrAdapter.extractJsonObject("warning: low memory\n{\"status\":\"Failed\",\"failures\":[\"x\"]}\n")
        assertNotNull(root)
        assertEquals("Failed", root?.getString("status"))
        assertEquals(null, LinuxOcrAdapter.extractJsonObject("plain text"))
    }

    @Test
    fun manifestJsonParsesArtifactAndRejectsIncomplete() {
        val text = "{\"engine\":\"onnxruntime\",\"modelVersion\":\"PP-OCRv6-small\"," +
            "\"models\":{\"det\":\"d.onnx\",\"rec\":\"r.onnx\",\"dict\":\"k.txt\",\"sha256\":\"sha-1\"}," +
            "\"license\":\"Apache-2.0\"}"
        val parsed = OcrModels.fromManifestJson(text)
        assertNotNull(parsed)
        assertEquals("d.onnx", parsed?.detModel)
        assertEquals("r.onnx", parsed?.recModel)
        assertEquals("k.txt", parsed?.dict)
        assertEquals("sha-1", parsed?.sha256)
        assertTrue(OcrModels.sha256Resolved(parsed ?: artifact))
        assertEquals(null, OcrModels.fromManifestJson("{\"modelVersion\":\"x\"}"))
        assertEquals(null, OcrModels.fromManifestJson("not json"))
    }

    @Test
    fun moduleProbeHealthUsesDiskMarkerAndFiles() {
        val rootfs = temp.newFolder("rootfs-module-health")
        val module = OcrModule(artifact)
        assertFalse(module.probeHealth(rootfs).healthy)
        prepareRuntime(rootfs, artifact)
        assertTrue(module.probeHealth(rootfs).healthy)
        assertTrue(module.startCommand().contains("--check"))
        assertTrue(module.recognizeCommand("/tmp/task.json").contains("--task"))
    }

    @Test
    fun packagedManifestHasResolvedShaAndRuntimeBinary() {
        val candidates = listOf(
            File("src/main/assets/ocr/ocr-manifest.json"),
            File("app/src/main/assets/ocr/ocr-manifest.json"),
        )
        val manifest = candidates.firstOrNull { it.isFile } ?: error("找不到 ocr-manifest.json")
        val parsed = OcrModels.fromManifestJson(manifest.readText())
        assertNotNull(parsed)
        assertTrue(OcrModels.sha256Resolved(parsed!!))
        assertEquals("PP-OCRv6-small", parsed.modelVersion)
        assertTrue(parsed.detModel.endsWith(".onnx"))
        assertTrue(parsed.recModel.endsWith(".onnx"))
        assertTrue(parsed.dict.endsWith(".txt"))

        val modulesCandidates = listOf(
            File("src/main/assets/linux-modules.json"),
            File("app/src/main/assets/linux-modules.json"),
        )
        val modules = modulesCandidates.firstOrNull { it.isFile } ?: error("找不到 linux-modules.json")
        val text = modules.readText()
        assertFalse(text.contains("pending-build"))
        assertTrue(text.contains("lib/ocr-runtime-bin"))
        assertTrue(text.contains(parsed.sha256))
    }

    private fun prepareRuntime(rootfs: File, artifact: OcrArtifact, markerSha: String = artifact.sha256) {
        val dir = File(rootfs, "var/lib/riolu/ocr")
        File(dir, "bin").mkdirs()
        val runtime = File(dir, "bin/ocr-runtime").apply { writeText("#!/bin/sh\nexit 0\n") }
        runtime.setExecutable(true, false)
        File(dir, "lib").mkdirs()
        File(dir, "lib/ocr-runtime-bin").apply { writeText("bin") }.setExecutable(true, false)
        File(dir, "models").mkdirs()
        File(dir, "models/" + artifact.detModel).writeText("det")
        File(dir, "models/" + artifact.recModel).writeText("rec")
        File(dir, "dict").mkdirs()
        File(dir, "dict/" + artifact.dict).writeText("keys")
        File(dir, ".riolu-module.json").writeText(
            "{\"id\":\"ocr\",\"version\":\"1.0.0\",\"sha256\":\"" + markerSha + "\",\"installedAt\":1,\"sizeBytes\":1}",
        )
    }

    private class FakeHost(
        private val rootfs: File,
        private val tmp: File,
        var installed: Boolean = true,
        var result: OcrRunResult = OcrRunResult("", 0),
    ) : OcrHost {
        var lastCommand: String? = null
        var lastTimeoutMs: Long? = null
        var taskJson: String? = null
        var inputObserved: Boolean = false

        override fun isRootfsInstalled(): Boolean = installed

        override fun rootfsDir(): File = rootfs

        override suspend fun sharedTmpDir(): File = tmp

        override suspend fun execute(command: String, timeoutMs: Long): OcrRunResult {
            lastCommand = command
            lastTimeoutMs = timeoutMs
            val ocrDir = File(tmp, "ocr")
            val taskDir = ocrDir.listFiles()?.firstOrNull { it.isDirectory }
            if (taskDir != null) {
                val taskFile = File(taskDir, "task.json")
                taskJson = if (taskFile.isFile) taskFile.readText() else null
                inputObserved = taskDir.listFiles()?.any { it.name.startsWith("input.") } == true
            }
            return result
        }
    }
}
