package com.riolu.vpn.linux.ocr

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 真实 OCR 适配器：通过宿主在 Linux 环境内调用独立 OCR 运行时。
 *
 * 识别前核验模块文件与安装标记；识别时把图片复制到容器 /tmp 下的任务目录，
 * 写受控任务 JSON 后以 argv 方式调用 ocr-runtime，解析 stdout 的 JSON 结果并清理临时文件。
 * 运行时缺失、输出非法或执行失败都返回 Failed 与可读原因，绝不编造识别文本。
 */
class LinuxOcrAdapter(
    private val host: OcrHost,
    private val artifact: OcrArtifact = OcrModels.preferred,
    private val limits: OcrLimits = OcrLimits.Default,
) : OcrAdapter {

    override fun ready(): Boolean = status().ready

    override fun unavailableReason(): String = status().reason

    private fun status(): OcrRuntimeStatus {
        if (!host.isRootfsInstalled()) {
            return OcrRuntimeStatus(false, "本地 Linux 环境尚未安装，请先在「我的 → Linux 环境」中安装环境")
        }
        return OcrRuntimeProbe.probe(host.rootfsDir(), artifact)
    }

    override suspend fun recognize(imageFile: File, language: String): OcrResult {
        val startedAt = System.currentTimeMillis()
        val current = status()
        if (!current.ready) {
            return failed(current.reason, startedAt, language, enginePresent = false)
        }
        if (!imageFile.isFile) {
            return failed("图片原件不存在，无法 OCR", startedAt, language)
        }
        val workId = "ocr-" + UUID.randomUUID().toString().replace("-", "").take(12)
        val hostTaskDir = File(File(host.sharedTmpDir(), "ocr"), workId)
        if (!hostTaskDir.isDirectory && !hostTaskDir.mkdirs()) {
            return failed("无法创建 OCR 临时目录", startedAt, language)
        }
        try {
            val ext = safeExtension(imageFile.name)
            val hostImage = File(hostTaskDir, "input." + ext)
            val hostOut = File(hostTaskDir, "out")
            hostTaskDir.setReadable(true, false)
            hostTaskDir.setExecutable(true, false)
            hostOut.mkdirs()
            hostOut.setReadable(true, false)
            hostOut.setWritable(true, false)
            hostOut.setExecutable(true, false)
            imageFile.copyTo(hostImage, overwrite = true)
            hostImage.setReadable(true, false)
            val containerDir = "/tmp/ocr/" + workId
            val containerTask = containerDir + "/task.json"
            val task = OcrTask(
                inputs = listOf(containerDir + "/input." + ext),
                limits = limits,
                tempDir = containerDir + "/out",
                taskFile = containerTask,
            )
            val taskFile = File(hostTaskDir, "task.json")
            taskFile.writeText(task.toJson().toString())
            taskFile.setReadable(true, false)
            val command = OcrRuntimeProbe.shellCommand(OcrRuntimeProbe.recognizeArgv(containerTask))
            val result = host.execute(command, limits.timeoutMs)
            return parseOutput(result, startedAt, language)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            return failed("OCR 处理失败：" + (error.message ?: error.javaClass.simpleName), startedAt, language)
        } finally {
            runCatching { hostTaskDir.deleteRecursively() }
        }
    }

    private fun parseOutput(result: OcrRunResult, startedAt: Long, language: String): OcrResult {
        val root = extractJsonObject(result.output)
        if (root != null) {
            var parsed = OcrResult.fromJson(root)
            val failures = parsed.failures.toMutableList()
            if (result.exitCode != 0) {
                failures.add("OCR 运行时退出码 " + result.exitCode)
                if (parsed.status == OcrStatus.Ready) {
                    parsed = parsed.copy(status = OcrStatus.Partial)
                }
            }
            if (result.truncated) {
                failures.add("OCR 运行时输出被截断，结果可能不完整")
            }
            if (parsed.engine.isBlank()) parsed = parsed.copy(engine = artifact.engine)
            if (parsed.modelVersion.isBlank()) parsed = parsed.copy(modelVersion = artifact.modelVersion)
            if (parsed.language.isBlank()) parsed = parsed.copy(language = language)
            if (parsed.elapsedMs <= 0L) parsed = parsed.copy(elapsedMs = System.currentTimeMillis() - startedAt)
            if (parsed.status == OcrStatus.Failed && failures.isEmpty()) {
                failures.add("OCR 运行时返回失败")
            }
            return parsed.copy(failures = failures)
        }
        val tail = result.output.trim().takeLast(300)
        val message = when {
            result.exitCode == -1 -> "OCR 处理超时（" + limits.timeoutMs + "ms）"
            result.exitCode != 0 -> "OCR 运行时执行失败（退出码 " + result.exitCode + "）：" +
                tail.ifBlank { "无输出" }
            result.output.isBlank() -> "OCR 运行时没有输出结果"
            else -> "OCR 运行时输出不是合法 JSON：" + result.output.trim().take(200)
        }
        return failed(message, startedAt, language)
    }

    private fun failed(
        message: String,
        startedAt: Long,
        language: String,
        enginePresent: Boolean = true,
    ): OcrResult {
        val error = OcrErrorClassifier.classify(
            enginePresent = enginePresent,
            corrupted = false,
            encrypted = false,
            noTextLayer = false,
            pageLimit = false,
            cancelled = false,
            message = message,
        )
        return OcrResult(
            engine = if (enginePresent) artifact.engine else "none",
            modelVersion = if (enginePresent) artifact.modelVersion else "",
            language = language,
            elapsedMs = System.currentTimeMillis() - startedAt,
            blocks = emptyList(),
            failures = listOf(error.message),
            status = OcrStatus.Failed,
        )
    }

    companion object {

        private val ALLOWED_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif")

        private fun safeExtension(name: String): String {
            val raw = name.substringAfterLast('.', "").lowercase()
            return if (raw in ALLOWED_EXTENSIONS) raw else "img"
        }

        /** 从运行时输出中提取 JSON 对象：优先整段，其次逐行与首尾花括号之间 */
        internal fun extractJsonObject(output: String): JSONObject? {
            val trimmed = output.trim()
            if (trimmed.isEmpty()) return null
            val candidates = mutableListOf<String>()
            candidates.add(trimmed)
            output.lines().asReversed().forEach { line ->
                val text = line.trim()
                if (text.startsWith("{") && text.endsWith("}")) candidates.add(text)
            }
            val first = trimmed.indexOf('{')
            val last = trimmed.lastIndexOf('}')
            if (first >= 0 && last > first) {
                candidates.add(trimmed.substring(first, last + 1))
            }
            for (candidate in candidates.distinct()) {
                val obj = runCatching { JSONObject(candidate) }.getOrNull() ?: continue
                if (obj.has("status") || obj.has("blocks") || obj.has("failures")) return obj
            }
            return null
        }
    }
}
