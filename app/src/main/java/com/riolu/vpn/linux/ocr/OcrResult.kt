package com.riolu.vpn.linux.ocr

import org.json.JSONArray
import org.json.JSONObject

/** OCR 识别出的单行文本块：坐标为相对页面像素，页码从 1 开始 */
data class OcrLineBlock(
    val text: String,
    val confidence: Double,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val page: Int,
)

/** OCR 任务状态：完全识别、部分识别或失败 */
enum class OcrStatus {
    Ready,
    Partial,
    Failed,
}

/**
 * 一次 OCR 调用的结构化结果，对应受控 CLI 输出的 JSON。
 *
 * 字段覆盖全文、行块、置信度、坐标、页码、引擎与模型版本、耗时和失败项；
 * 不写入图片正文 base64 或任何凭证。
 */
data class OcrResult(
    val engine: String,
    val modelVersion: String,
    val language: String,
    val elapsedMs: Long,
    val blocks: List<OcrLineBlock>,
    val failures: List<String>,
    val status: OcrStatus,
) {
    /** 拼接全部识别文本，按行换行 */
    fun fullText(): String = blocks.joinToString("\n") { it.text }

    /** 行块平均置信度；没有块时返回 0 */
    fun averageConfidence(): Double =
        if (blocks.isEmpty()) 0.0 else blocks.map { it.confidence }.average()

    fun toJson(): JSONObject = JSONObject().apply {
        put("engine", engine)
        put("modelVersion", modelVersion)
        put("language", language)
        put("elapsedMs", elapsedMs)
        put("status", status.name)
        put("failures", JSONArray(failures))
        put("blocks", JSONArray(blocks.map { block ->
            JSONObject()
                .put("text", block.text)
                .put("confidence", block.confidence)
                .put("x", block.x)
                .put("y", block.y)
                .put("width", block.width)
                .put("height", block.height)
                .put("page", block.page)
        }))
    }

    companion object {
        fun fromJson(root: JSONObject): OcrResult {
            val failures = root.optJSONArray("failures")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }
            }.orEmpty()
            val blocks = root.optJSONArray("blocks")?.let { arr ->
                (0 until arr.length()).map { index ->
                    val item = arr.getJSONObject(index)
                    OcrLineBlock(
                        text = item.optString("text"),
                        confidence = item.optDouble("confidence", 0.0),
                        x = item.optInt("x", 0),
                        y = item.optInt("y", 0),
                        width = item.optInt("width", 0),
                        height = item.optInt("height", 0),
                        page = item.optInt("page", 1),
                    )
                }
            }.orEmpty()
            return OcrResult(
                engine = root.optString("engine"),
                modelVersion = root.optString("modelVersion"),
                language = root.optString("language", ""),
                elapsedMs = root.optLong("elapsedMs", 0L),
                blocks = blocks,
                failures = failures,
                status = runCatching { OcrStatus.valueOf(root.optString("status")) }
                    .getOrDefault(OcrStatus.Failed),
            )
        }
    }
}
