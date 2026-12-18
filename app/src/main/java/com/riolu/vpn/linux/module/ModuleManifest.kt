package com.riolu.vpn.linux.module

import org.json.JSONObject

/** 模块运行状态：覆盖从启动到健康检查再到停止的完整生命周期 */
enum class ModuleState {
    Stopped,
    Starting,
    Running,
    Healthy,
    Failed,
    Stopping,
}

/** 单个模块的资源限制声明；当前只记录上限，强制执行由容器运行环境负责 */
data class ModuleResourceLimits(
    val maxThreads: Int,
    val maxMemoryMb: Int,
    val timeoutMs: Long,
)

/**
 * 模块清单：统一描述模块身份、版本、独立目录、socket 与资源限制。
 *
 * 清单只做声明与校验，不直接访问其他模块的数据目录；模块间除宿主适配器和显式声明的
 * Unix socket 外，不得直接读写对方目录或内部二进制。
 */
data class ModuleManifest(
    val id: String,
    val version: String,
    val displayName: String,
    val dataDir: String,
    val logDir: String,
    val socket: String?,
    val limits: ModuleResourceLimits,
    val description: String,
) {
    companion object {
        /** 从 JSON 解析清单；缺少必填字段或目录为空时抛出 IllegalArgumentException */
        fun fromJson(root: JSONObject): ModuleManifest {
            val id = root.optString("id").trim()
            val version = root.optString("version").trim()
            val displayName = root.optString("displayName").trim()
            val dataDir = root.optString("dataDir").trim()
            val logDir = root.optString("logDir").trim()
            require(id.isNotEmpty()) { "模块清单缺少 id" }
            require(version.isNotEmpty()) { "模块 $id 缺少 version" }
            require(displayName.isNotEmpty()) { "模块 $id 缺少 displayName" }
            require(dataDir.isNotEmpty()) { "模块 $id 缺少 dataDir" }
            require(logDir.isNotEmpty()) { "模块 $id 缺少 logDir" }
            val limitsJson = root.optJSONObject("limits")
            val limits = ModuleResourceLimits(
                maxThreads = limitsJson?.optInt("maxThreads", 1) ?: 1,
                maxMemoryMb = limitsJson?.optInt("maxMemoryMb", 256) ?: 256,
                timeoutMs = limitsJson?.optLong("timeoutMs", 30_000L) ?: 30_000L,
            )
            return ModuleManifest(
                id = id,
                version = version,
                displayName = displayName,
                dataDir = dataDir,
                logDir = logDir,
                socket = root.optString("socket").trim().ifBlank { null },
                limits = limits,
                description = root.optString("description").trim(),
            )
        }
    }
}

/** 健康检查结论：就绪、未就绪或检查失败，附带可读原因 */
data class ModuleHealth(
    val healthy: Boolean,
    val reason: String,
)
