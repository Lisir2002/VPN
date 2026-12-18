package com.riolu.vpn.linux.ocr

/** OCR 失败分类；用于界面提示与后续重试决策，不把损坏文件伪装成无文本 */
enum class OcrErrorKind {
    /** OCR 引擎或模型产物缺失，模块未就绪 */
    EngineMissing,

    /** 图片或页面损坏、无法解码 */
    Corrupted,

    /** 文档加密或有访问口令 */
    Encrypted,

    /** 页面存在但没有可识别文本层，也未检出文字块 */
    NoTextLayer,

    /** 页数超出本版上限 */
    PageLimit,

    /** 任务被取消 */
    Cancelled,

    /** 其余无法归类的失败 */
    Unknown,
}

/** 一次 OCR 失败的归类结果与可读原因 */
data class OcrError(
    val kind: OcrErrorKind,
    val message: String,
)

/**
 * 按信号归类 OCR 失败。
 *
 * 判定优先级：取消 > 引擎缺失 > 加密 > 损坏 > 页数超限 > 无文本层 > 未知；
 * 信号由解码、渲染与引擎调用侧给出，分类器不猜测图片内容。
 */
object OcrErrorClassifier {

    fun classify(
        enginePresent: Boolean,
        corrupted: Boolean,
        encrypted: Boolean,
        noTextLayer: Boolean,
        pageLimit: Boolean,
        cancelled: Boolean,
        message: String,
    ): OcrError = when {
        cancelled -> OcrError(OcrErrorKind.Cancelled, message.ifBlank { "OCR 任务已取消" })
        !enginePresent -> OcrError(
            OcrErrorKind.EngineMissing,
            message.ifBlank { "OCR 模块未安装或未就绪，请先准备 OCR 运行时" },
        )
        encrypted -> OcrError(OcrErrorKind.Encrypted, message.ifBlank { "文档已加密或需要口令，无法识别" })
        corrupted -> OcrError(OcrErrorKind.Corrupted, message.ifBlank { "图片或页面损坏，无法解码" })
        pageLimit -> OcrError(OcrErrorKind.PageLimit, message.ifBlank { "页数超出本版 OCR 上限" })
        noTextLayer -> OcrError(OcrErrorKind.NoTextLayer, message.ifBlank { "页面未检出可识别文本" })
        else -> OcrError(OcrErrorKind.Unknown, message.ifBlank { "OCR 处理失败" })
    }
}
