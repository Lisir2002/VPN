package com.riolu.vpn.linux.ocr

import java.io.File

/**
 * 端侧 OCR 适配器契约。
 *
 * 实现侧负责加载模型与运行时并执行识别；宿主只拿结构化结果。引擎或模型产物未就绪时，
 * [ready] 必须为 false，[recognize] 必须返回失败状态与失败原因，不允许用占位文本、
 * 规则猜测或图片描述伪造识别结果。
 */
interface OcrAdapter {

    /** 引擎与模型产物是否就绪；模型 SHA-256 未回填、运行时缺失时返回 false */
    fun ready(): Boolean

    /**
     * 对单张图片文件执行识别。
     *
     * @param imageFile 图片原件，位于附件缓存目录
     * @param language 语言标注；为空时由引擎按默认语言处理，不另起一套语言体系
     * @return 结构化结果：纯文本、行块坐标、置信度、页码、状态与失败项
     */
    suspend fun recognize(imageFile: File, language: String): OcrResult
}

/** 未接入可离线验证后端时的占位适配器：只报未就绪，不产出任何识别文本 */
private object UnavailableOcrAdapter : OcrAdapter {

    override fun ready(): Boolean = false

    override suspend fun recognize(imageFile: File, language: String): OcrResult {
        val error = OcrErrorClassifier.classify(
            enginePresent = false,
            corrupted = false,
            encrypted = false,
            noTextLayer = false,
            pageLimit = false,
            cancelled = false,
            message = "",
        )
        return OcrResult(
            engine = "none",
            modelVersion = "",
            language = language,
            elapsedMs = 0L,
            blocks = emptyList(),
            failures = listOf(error.message),
            status = OcrStatus.Failed,
        )
    }
}

/** 适配器工厂：按模型清单与运行时可用性选择后端；当前只提供未就绪实现 */
object OcrAdapterFactory {

    /** 选择当前可用的 OCR 后端；模型产物未回填时返回未就绪适配器 */
    fun create(): OcrAdapter {
        val artifact = OcrModels.preferred
        if (!OcrModels.sha256Resolved(artifact)) return UnavailableOcrAdapter
        // 模型产物回填并接入 ONNX Runtime 后端后，在此返回对应的端侧适配器
        return UnavailableOcrAdapter
    }
}
