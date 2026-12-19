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

    /** 未就绪时的可读原因；就绪时返回空串 */
    fun unavailableReason(): String = ""

    /**
     * 对单张图片文件执行识别。
     *
     * @param imageFile 图片原件，位于附件缓存目录
     * @param language 语言标注；为空时由引擎按默认语言处理，不另起一套语言体系
     * @return 结构化结果：纯文本、行块坐标、置信度、页码、状态与失败项
     */
    suspend fun recognize(imageFile: File, language: String): OcrResult
}

/** 没有宿主环境或运行时不可用时的占位适配器：只报未就绪，不产出任何识别文本 */
private object UnavailableOcrAdapter : OcrAdapter {

    private const val REASON = "OCR 模块未安装或未就绪：运行时与模型产物尚未接入"

    override fun ready(): Boolean = false

    override fun unavailableReason(): String = REASON

    override suspend fun recognize(imageFile: File, language: String): OcrResult {
        val error = OcrErrorClassifier.classify(
            enginePresent = false,
            corrupted = false,
            encrypted = false,
            noTextLayer = false,
            pageLimit = false,
            cancelled = false,
            message = REASON,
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

/** 适配器工厂：有宿主环境时返回基于 Linux 模块的真实适配器；无宿主时退回未就绪适配器 */
object OcrAdapterFactory {

    /** 没有宿主上下文时使用的未就绪适配器（例如不支持容器的环境或测试） */
    fun create(): OcrAdapter = UnavailableOcrAdapter

    /** 基于宿主环境的真实 OCR 适配器；每次识别前都会重新核验模块与产物文件 */
    fun create(host: OcrHost, artifact: OcrArtifact = OcrModels.preferred): OcrAdapter =
        LinuxOcrAdapter(host, artifact)
}
