package com.riolu.vpn.linux.ocr

import com.riolu.vpn.linux.module.ModuleHealth
import com.riolu.vpn.linux.module.ModuleLifecycle
import com.riolu.vpn.linux.module.ModuleManifest
import com.riolu.vpn.linux.module.ModuleResourceLimits
import com.riolu.vpn.linux.module.ModuleState
import java.io.File

/**
 * OCR 独立模块外壳。
 *
 * 运行时放在独立目录，依赖、数据、日志、版本与回滚与 PostgreSQL 模块隔离；
 * 除宿主适配器外不直接访问其他模块的数据目录。本外壳只声明生命周期与命令形态，
 * 真实引擎拉起由容器运行环境执行；引擎产物缺失时健康检查为未就绪，不伪造识别结果。
 */
class OcrModule(
    private val artifact: OcrArtifact = OcrModels.preferred,
    private var state: ModuleState = ModuleState.Stopped,
) : ModuleLifecycle {

    /** 模块独立数据与日志目录，不与 PG 数据目录混用 */
    val dataDir: String get() = OcrRuntimeProbe.CONTAINER_DATA_DIR

    override fun manifest(): ModuleManifest = ModuleManifest(
        id = "ocr",
        version = artifact.modelVersion,
        displayName = "本地 OCR 文字识别",
        dataDir = dataDir,
        logDir = "$dataDir/logs",
        socket = null,
        limits = ModuleResourceLimits(
            maxThreads = OcrLimits.Default.maxThreads,
            maxMemoryMb = OcrLimits.Default.maxMemoryMb,
            timeoutMs = OcrLimits.Default.timeoutMs,
        ),
        description = "离线图片与扫描页文字识别，输出行块、置信度与坐标；模型与字典随独立运行时打包。",
    )

    override fun state(): ModuleState = state

    override fun startCommand(): List<String> = listOf(
        "$dataDir/bin/ocr-runtime",
        "--check",
        "--workdir", dataDir,
        "--model", artifact.recModel,
        "--dict", artifact.dict,
    )

    /** 识别单个受控任务的命令行：任务内容写 JSON 文件，参数走独立数组 */
    fun recognizeCommand(taskFile: String): List<String> = OcrRuntimeProbe.recognizeArgv(taskFile, dataDir)

    override fun stopCommand(): List<String> = listOf(
        "$dataDir/bin/ocr-runtime",
        "--stop",
    )

    override fun healthCheck(readySignal: Boolean, reason: String): ModuleHealth = when {
        !OcrModels.sha256Resolved(artifact) ->
            ModuleHealth(false, "OCR 模型产物尚未就绪，缺少固定版本与 SHA-256")
        readySignal -> ModuleHealth(true, reason.ifBlank { "OCR 运行时已响应" })
        else -> ModuleHealth(false, reason.ifBlank { "OCR 运行时尚未就绪" })
    }

    /** 按磁盘上的模块文件与安装标记核验健康状态；未安装或产物缺失都如实返回未就绪 */
    fun probeHealth(rootfsDir: File): ModuleHealth {
        val status = OcrRuntimeProbe.probe(rootfsDir, artifact)
        return healthCheck(status.ready, status.reason)
    }

    override fun backupCommand(): List<String> = listOf(
        "cp", "-a", "$dataDir/models", "$dataDir/backups/models",
    )

    override fun rollbackCommand(): List<String> = listOf(
        "cp", "-a", "$dataDir/backups/models", "$dataDir/models",
    )

    override fun upgradeHook(): List<String> = listOf(
        "升级前校验独立目录内模型、字典与 SHA-256；不改动 PostgreSQL 数据目录，不共用依赖闭包。",
    )

    fun mark(next: ModuleState) {
        state = next
    }
}
