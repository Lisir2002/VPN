package com.riolu.vpn.linux.ocr

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** OCR 适配器未就绪时必须明确报错，不产出占位文本 */
class OcrAdapterTest {

    @Test
    fun 未就绪适配器标记不可用且结果为失败空块() = runBlocking {
        val adapter = OcrAdapterFactory.create()
        assertEquals(false, adapter.ready())
        val result = adapter.recognize(File(System.getProperty("java.io.tmpdir"), "missing.png"), "")
        assertEquals(OcrStatus.Failed, result.status)
        assertTrue(result.blocks.isEmpty())
        assertTrue(result.fullText().isEmpty())
        assertTrue(result.failures.isNotEmpty())
        assertEquals(OcrErrorKind.EngineMissing, OcrErrorClassifier.classify(
            enginePresent = false,
            corrupted = false,
            encrypted = false,
            noTextLayer = false,
            pageLimit = false,
            cancelled = false,
            message = "",
        ).kind)
    }

    @Test
    fun 结果JSON保留语言与失败项() {
        val result = OcrResult(
            engine = "none",
            modelVersion = "",
            language = "zh",
            elapsedMs = 0L,
            blocks = emptyList(),
            failures = listOf("OCR 运行时与模型产物尚未就绪，无法识别文字"),
            status = OcrStatus.Failed,
        )
        val restored = OcrResult.fromJson(result.toJson())
        assertEquals("zh", restored.language)
        assertEquals(1, restored.failures.size)
        assertEquals(OcrStatus.Failed, restored.status)
    }
}
