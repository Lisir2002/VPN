package com.riolu.vpn.linux.ocr

import org.json.JSONObject

/**
 * OCR 运行时与模型产物声明。
 *
 * 选型按“轻量档效果优先”：检测/识别优先 PP-OCRv6 small 级，后端使用可移植的 ONNX Runtime；
 * tiny 档作为备选，Tesseract 在中文截图、代码与表格上偏弱，仅作对照不入选。
 *
 * [sha256] 是运行时、模型与字典整包归档的 SHA-256，与可选组件清单 linux-modules.json 中
 * 的包校验值保持一致。真实 arm64 产物尚未在本环境构建，默认值标记为 pending-build；
 * 产物构建完成后由 scripts/ocr/build-ocr-runtime.sh --update-assets 回填到
 * assets/ocr/ocr-manifest.json，运行期再通过 OcrModels.fromManifestJson 读取。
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

    /**
     * 从 assets/ocr/ocr-manifest.json 的文本解析强度更高优先级的产物声明。
     * 缺少模型名或字典时返回 null，由调用方回退到默认声明而不是编造字段。
     */
    fun fromManifestJson(text: String): OcrArtifact? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val models = root.optJSONObject("models")
        val modelVersion = root.optString("modelVersion").trim()
        val det = root.optString("detModel").trim()
            .ifBlank { models?.optString("det").orEmpty().trim() }
        val rec = root.optString("recModel").trim()
            .ifBlank { models?.optString("rec").orEmpty().trim() }
        val dict = root.optString("dict").trim()
            .ifBlank { models?.optString("dict").orEmpty().trim() }
        if (modelVersion.isEmpty() || det.isEmpty() || rec.isEmpty() || dict.isEmpty()) return null
        val sha = root.optString("sha256").trim()
            .ifBlank { models?.optString("sha256").orEmpty().trim() }
        val engine = root.optString("engine").trim().ifBlank { "onnxruntime" }
        return OcrArtifact(
            engine = engine,
            modelVersion = modelVersion,
            detModel = det,
            recModel = rec,
            dict = dict,
            sha256 = sha,
            license = root.optString("license").trim(),
            sourceUrl = root.optString("sourceUrl").trim(),
            arm64 = root.optBoolean("arm64", true),
        )
    }
}
