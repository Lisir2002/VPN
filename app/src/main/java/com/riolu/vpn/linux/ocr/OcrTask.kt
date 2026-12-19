package com.riolu.vpn.linux.ocr

import org.json.JSONArray
import org.json.JSONObject

/** OCR 运行限制：线程、内存、超时、页数与并发上限；超限由引擎侧拒绝或截断 */
data class OcrLimits(
    val maxThreads: Int,
    val maxMemoryMb: Int,
    val timeoutMs: Long,
    val maxPages: Int,
    val concurrency: Int,
) {
    companion object {
        /** 保守默认值，避免在真机上占用过多内存与 CPU */
        val Default: OcrLimits = OcrLimits(
            maxThreads = 2,
            maxMemoryMb = 512,
            timeoutMs = 60_000L,
            maxPages = 20,
            concurrency = 1,
        )
    }
}

/**
 * 一次受控 OCR 任务描述。
 *
 * 输入走 argv 数组或受控任务文件，不拼接 shell 字符串；临时目录按任务隔离，
 * 完成后由调用方清理。[taskFile] 为任务清单文件路径，[inputs] 为待识别页面或图片路径。
 */
data class OcrTask(
    val inputs: List<String>,
    val limits: OcrLimits,
    val tempDir: String,
    val taskFile: String,
    val cancelled: Boolean = false,
) {
    init {
        require(inputs.isNotEmpty()) { "OCR 任务至少需要一个输入页面或图片" }
        require(tempDir.isNotBlank()) { "OCR 临时目录不能为空" }
        require(taskFile.isNotBlank()) { "OCR 任务清单文件路径不能为空" }
        require(limits.concurrency >= 1) { "OCR 并发上限不能小于 1" }
        require(limits.maxPages >= 1) { "OCR 页数上限不能小于 1" }
    }

    /** 页数是否超过本版上限；超出部分不送识别 */
    fun exceedsPageLimit(): Boolean = inputs.size > limits.maxPages

    /** 取消标记的不可变副本，供并发检查使用 */
    fun markCancelled(): OcrTask = copy(cancelled = true)

    /** 写成受控任务 JSON：运行时按 inputs、limits、tempDir 执行，不接收拼接的 shell 字符串 */
    fun toJson(): JSONObject = JSONObject().apply {
        put("inputs", JSONArray(inputs))
        put(
            "limits",
            JSONObject().apply {
                put("maxThreads", limits.maxThreads)
                put("maxMemoryMb", limits.maxMemoryMb)
                put("timeoutMs", limits.timeoutMs)
                put("maxPages", limits.maxPages)
                put("concurrency", limits.concurrency)
            },
        )
        put("tempDir", tempDir)
        put("cancelled", cancelled)
    }
}
