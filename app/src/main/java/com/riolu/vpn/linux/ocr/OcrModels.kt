package com.riolu.vpn.linux.ocr

/**
 * OCR 运行时与模型产物声明。
 *
 * 选型按“轻量档效果优先”：检测/识别优先 PP-OCRv6 small 级，后端使用可移植的 ONNX Runtime；
 * tiny 档作为备选，Tesseract 在中文截图、代码与表格上偏弱，仅作对照不入选。
 *
 * 真实 arm64 产物尚未在本环境构建，[sha256] 标记为 pending-build；产物构建完成后必须回填
 * 模型、字典、SHA-256 与许可证，不在缺少产物时编造校验值。
 */
data class OcrArtifact(
    val engine: String,
    val modelVersion: String,
    val detModel: String,
    val recModel: String,
    val dict: String,
    val sha256: String,
    val license: String,
    val sourceUrl: String,
    val arm64: Boolean,
)

object OcrModels {

    /** 首选：PP-OCRv6 small 级，ONNX Runtime CPU 后端 */
    val preferred: OcrArtifact = OcrArtifact(
        engine = "onnxruntime",
        modelVersion = "PP-OCRv6-small",
        detModel = "ch_PP-OCRv6_det_small.onnx",
        recModel = "ch_PP-OCRv6_rec_small.onnx",
        dict = "ppocr_keys_v1.txt",
        sha256 = "pending-build",
        license = "Apache-2.0 (PaddleOCR models); ONNX Runtime MIT",
        sourceUrl = "https://www.paddleocr.ai/main/en/version3.x/module_usage/text_detection.html",
        arm64 = true,
    )

    /** 备选：PP-OCRv6 tiny，体积更小，识别准确率低于 small 档 */
    val tiny: OcrArtifact = OcrArtifact(
        engine = "onnxruntime",
        modelVersion = "PP-OCRv6-tiny",
        detModel = "ch_PP-OCRv6_det_tiny.onnx",
        recModel = "ch_PP-OCRv6_rec_tiny.onnx",
        dict = "ppocr_keys_v1.txt",
        sha256 = "pending-build",
        license = "Apache-2.0 (PaddleOCR models); ONNX Runtime MIT",
        sourceUrl = "https://www.paddleocr.ai/main/en/version3.x/module_usage/text_detection.html",
        arm64 = true,
    )

    /** 候选顺序：效果优先，体积优先作为回退 */
    val candidates: List<OcrArtifact> = listOf(preferred, tiny)

    /** 真实产物 SHA-256 是否已回填；未回填时界面必须提示 OCR 模块未就绪 */
    fun sha256Resolved(artifact: OcrArtifact): Boolean =
        artifact.sha256.isNotBlank() && artifact.sha256 != "pending-build"
}
