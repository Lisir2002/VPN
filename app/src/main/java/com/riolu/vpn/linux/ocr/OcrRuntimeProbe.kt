package com.riolu.vpn.linux.ocr

import org.json.JSONObject
import java.io.File

/** OCR 运行时核验结果：就绪状态、可读原因与安装标记 */
data class OcrRuntimeStatus(
    val ready: Boolean,
    val reason: String,
    val marker: JSONObject? = null,
)

/**
 * OCR 运行时文件核验与命令行拼装。
 *
 * OCR 模块安装在 rootfs 的 /var/lib/riolu/ocr，由可选组件管理器写入安装标记；
 * 只有产物 SHA-256 已回填、标记与清单一致且必需文件齐全可执行时才判定就绪，
 * 缺任何一项都如实返回未就绪原因，不猜测可用性。
 */
object OcrRuntimeProbe {

    const val MODULE_ID = "ocr"
    const val CONTAINER_DATA_DIR = "/var/lib/riolu/ocr"
    const val MARKER_NAME = ".riolu-module.json"

    fun runtimeDir(rootfsDir: File): File = File(rootfsDir, "var/lib/riolu/ocr")

    /** 运行时与模型必需文件，相对 /var/lib/riolu/ocr */
    fun requiredFiles(artifact: OcrArtifact): List<String> = listOf(
        "bin/ocr-runtime",
        "lib/ocr-runtime-bin",
        "models/" + artifact.detModel,
        "models/" + artifact.recModel,
        "dict/" + artifact.dict,
    )

    fun probe(rootfsDir: File, artifact: OcrArtifact): OcrRuntimeStatus {
        if (!OcrModels.sha256Resolved(artifact)) {
            return OcrRuntimeStatus(false, "OCR 模型产物尚未发布（SHA-256 未回填）")
        }
        val dir = runtimeDir(rootfsDir)
        if (!dir.isDirectory) {
            return OcrRuntimeStatus(false, "OCR 模块未安装，请在「我的 → Linux 环境」中安装可选组件")
        }
        val markerFile = File(dir, MARKER_NAME)
        if (!markerFile.isFile) {
            return OcrRuntimeStatus(false, "OCR 模块缺少安装标记，请重装组件")
        }
        val marker = runCatching { JSONObject(markerFile.readText()) }.getOrNull()
            ?: return OcrRuntimeStatus(false, "OCR 模块安装标记损坏，请重装组件")
        if (marker.optString("id") != MODULE_ID) {
            return OcrRuntimeStatus(false, "OCR 模块安装标记不属于 OCR 组件，请重装组件")
        }
        if (marker.optString("sha256") != artifact.sha256) {
            return OcrRuntimeStatus(false, "OCR 产物包校验值与清单不一致，请重装组件")
        }
        val missing = requiredFiles(artifact).filter { relative ->
            val file = File(dir, relative)
            !file.isFile || !file.canRead()
        }
        if (missing.isNotEmpty()) {
            return OcrRuntimeStatus(false, "OCR 运行时文件缺失：" + missing.joinToString("、"))
        }
        val runtime = File(dir, "bin/ocr-runtime")
        if (!runtime.canExecute()) {
            return OcrRuntimeStatus(false, "OCR 运行时不可执行，请重装组件")
        }
        return OcrRuntimeStatus(true, "OCR 运行时与模型已就绪", marker)
    }

    /** OCR 运行时识别一次任务的 argv；参数走独立数组，不经过 shell 拼接 */
    fun recognizeArgv(taskFile: String, dataDir: String = CONTAINER_DATA_DIR): List<String> = listOf(
        dataDir + "/bin/ocr-runtime",
        "--task",
        taskFile,
        "--workdir",
        dataDir,
    )

    /** 把 argv 拼成容器内 sh 可执行的一行命令，含特殊字符的参数逐个单引号转义 */
    fun shellCommand(argv: List<String>): String = argv.joinToString(" ") { shellQuote(it) }

    fun shellQuote(value: String): String {
        if (value.matches(Regex("[A-Za-z0-9_./:=@%+-]+"))) return value
        return "'" + value.replace("'", "'\\''") + "'"
    }
}
