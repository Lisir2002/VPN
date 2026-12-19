package com.riolu.vpn.linux.ocr

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrModuleTest {

    @Test
    fun `OCR 结果 JSON 往返保留行块与失败项`() {
        val original = OcrResult(
            engine = "onnxruntime",
            modelVersion = "PP-OCRv6-small",
            language = "zh",
            elapsedMs = 1234L,
            blocks = listOf(
                OcrLineBlock("标题", 0.96, 10, 8, 120, 24, 1),
                OcrLineBlock("正文", 0.91, 10, 40, 200, 20, 1),
            ),
            failures = listOf("第 3 页未检出文字"),
            status = OcrStatus.Partial,
        )
        val restored = OcrResult.fromJson(original.toJson())
        assertEquals(original.engine, restored.engine)
        assertEquals(original.modelVersion, restored.modelVersion)
        assertEquals(original.language, restored.language)
        assertEquals(original.elapsedMs, restored.elapsedMs)
        assertEquals(original.status, restored.status)
        assertEquals(original.failures, restored.failures)
        assertEquals(2, restored.blocks.size)
        assertEquals("标题", restored.blocks.first().text)
        assertEquals(1, restored.blocks.first().page)
    }

    @Test
    fun `失败分类按信号归类`() {
        assertEquals(
            OcrErrorKind.EngineMissing,
            OcrErrorClassifier.classify(false, false, false, false, false, false, "").kind,
        )
        assertEquals(
            OcrErrorKind.Encrypted,
            OcrErrorClassifier.classify(true, false, true, false, false, false, "").kind,
        )
        assertEquals(
            OcrErrorKind.Corrupted,
            OcrErrorClassifier.classify(true, true, false, false, false, false, "").kind,
        )
        assertEquals(
            OcrErrorKind.PageLimit,
            OcrErrorClassifier.classify(true, false, false, false, true, false, "").kind,
        )
        assertEquals(
            OcrErrorKind.NoTextLayer,
            OcrErrorClassifier.classify(true, false, false, true, false, false, "").kind,
        )
        assertEquals(
            OcrErrorKind.Unknown,
            OcrErrorClassifier.classify(true, false, false, false, false, false, "").kind,
        )
    }

    @Test
    fun `取消优先级高于其他失败信号`() {
        val error = OcrErrorClassifier.classify(
            enginePresent = false, corrupted = true, encrypted = true,
            noTextLayer = true, pageLimit = true, cancelled = true, message = "",
        )
        assertEquals(OcrErrorKind.Cancelled, error.kind)
    }

    @Test
    fun `任务描述校验必填项与并发上限`() {
        var failed = false
        runCatching {
            OcrTask(inputs = emptyList(), limits = OcrLimits.Default, tempDir = "/tmp/o", taskFile = "/tmp/t.json")
        }.onFailure { failed = true }
        assertTrue(failed)

        failed = false
        runCatching {
            OcrTask(inputs = listOf("a.png"), limits = OcrLimits.Default, tempDir = "", taskFile = "/tmp/t.json")
        }.onFailure { failed = true }
        assertTrue(failed)

        failed = false
        runCatching {
            OcrTask(
                inputs = listOf("a.png"),
                limits = OcrLimits.Default.copy(concurrency = 0),
                tempDir = "/tmp/o", taskFile = "/tmp/t.json",
            )
        }.onFailure { failed = true }
        assertTrue(failed)
    }

    @Test
    fun `任务识别页数超限与取消标记`() {
        val limits = OcrLimits.Default.copy(maxPages = 2)
        val task = OcrTask(inputs = listOf("a.png", "b.png", "c.png"), limits = limits, tempDir = "/tmp/o", taskFile = "/tmp/t.json")
        assertTrue(task.exceedsPageLimit())
        assertFalse(task.cancelled)
        assertTrue(task.markCancelled().cancelled)
    }

    @Test
    fun `未回填 SHA-256 时 OCR 模块健康检查为未就绪`() {
        val module = OcrModule()
        assertEquals("ocr", module.manifest().id)
        assertEquals("/var/lib/riolu/ocr", module.manifest().dataDir)
        val health = module.healthCheck(readySignal = true, reason = "")
        assertFalse(health.healthy)
        assertTrue(health.reason.contains("SHA-256") || health.reason.contains("未就绪"))
    }

    @Test
    fun `产物校验值回填后健康检查按就绪信号判定`() {
        val resolved = OcrModels.preferred.copy(sha256 = "0123abcd")
        val module = OcrModule(artifact = resolved)
        assertTrue(module.healthCheck(true, "socket ready").healthy)
        assertFalse(module.healthCheck(false, "waiting").healthy)
        assertTrue(OcrModels.sha256Resolved(resolved))
        assertFalse(OcrModels.sha256Resolved(OcrModels.preferred))
    }

    @Test
    fun `清单 JSON 可被解析且包含模型与限制`() {
        val root = JSONObject(
            """{"engine":"onnxruntime","modelVersion":"PP-OCRv6-small","elapsedMs":10,"blocks":[],"failures":[],"status":"Ready"}""",
        )
        val result = OcrResult.fromJson(root)
        assertEquals(OcrStatus.Ready, result.status)
        assertTrue(result.blocks.isEmpty())
    }
}
