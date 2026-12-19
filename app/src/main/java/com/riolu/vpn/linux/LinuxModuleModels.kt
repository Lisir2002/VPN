package com.riolu.vpn.linux

import org.json.JSONObject

/**
 * 可选组件包声明。
 *
 * 组件独立于 rootfs 与记忆库：有自己的版本、下载来源、SHA-256 与安装目录
 * （/var/lib/riolu/<id>），安装、升级或卸载组件都不影响系统文件与 PGDATA。
 * 产物未发布时 [sha256] 保持 pending-build，管理器拒绝下载并如实标记未就绪。
 */
data class LinuxModuleSpec(
    val id: String,
    val displayName: String,
    val description: String,
    val version: String,
    val sha256: String,
    val sizeBytes: Long,
    val sources: List<LinuxEnvSource>,
    val requiredFiles: List<String> = emptyList(),
    val license: String = "",
) {
    /** 真实产物 SHA-256 是否已回填 */
    fun sha256Resolved(): Boolean = sha256.isNotBlank() && sha256 != PENDING_SHA

    companion object {
        const val PENDING_SHA = "pending-build"
    }
}

/** 可选组件的下载与安装状态 */
sealed interface LinuxModuleState {
    /** 尚未安装，也没有残留下载 */
    data object NotInstalled : LinuxModuleState

    /** 下载中断，已下载部分保留，可继续安装 */
    data class Paused(val progress: Int, val downloaded: Long, val total: Long) : LinuxModuleState

    /** 正在下载、校验或解包 */
    data class Installing(
        val phase: LinuxEnvPhase,
        val progress: Int,
        val message: String,
        val downloaded: Long = 0L,
        val total: Long = 0L,
        val speedBps: Long = 0L,
        val source: String = "",
        val attempt: Int = 1,
        val attemptMax: Int = 1,
    ) : LinuxModuleState

    /** 已安装并通过文件清单校验 */
    data class Installed(
        val version: String,
        val installedAt: Long,
        val sizeBytes: Long,
    ) : LinuxModuleState

    /** 安装失败，保留原因供界面与日志展示 */
    data class Failed(val message: String) : LinuxModuleState

    /** 组件产物尚未发布或缺少固定校验值，当前不可安装 */
    data class Unavailable(val reason: String) : LinuxModuleState
}

/** 组件清单解析：按 id 去重并拒绝非法 id，损坏条目跳过而不是编造默认值 */
object LinuxModuleManifestParser {

    private val ID_PATTERN = Regex("[a-z0-9][a-z0-9-]{0,31}")

    fun parse(text: String): List<LinuxModuleSpec> {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("modules") ?: return emptyList()
        val result = mutableListOf<LinuxModuleSpec>()
        val seen = mutableSetOf<String>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val spec = parseOne(item) ?: continue
            if (!seen.add(spec.id)) continue
            result.add(spec)
        }
        return result
    }

    private fun parseOne(item: JSONObject): LinuxModuleSpec? {
        val id = item.optString("id").trim()
        if (!ID_PATTERN.matches(id)) return null
        val displayName = item.optString("displayName").trim()
        if (displayName.isEmpty()) return null
        val version = item.optString("version").trim()
        if (version.isEmpty()) return null
        val primaryUrl = item.optString("url").trim()
        val sources = mutableListOf<LinuxEnvSource>()
        if (primaryUrl.isNotEmpty()) {
            sources.add(LinuxEnvSource(item.optString("primaryName", "GitHub 直连"), primaryUrl))
        }
        item.optJSONArray("mirrors")?.let { mirrors ->
            for (i in 0 until mirrors.length()) {
                val mirror = mirrors.optJSONObject(i) ?: continue
                val url = mirror.optString("url").trim()
                if (url.isNotEmpty() && sources.none { it.url == url }) {
                    sources.add(LinuxEnvSource(mirror.optString("name", "镜像").trim().ifEmpty { "镜像" }, url))
                }
            }
        }
        val required = mutableListOf<String>()
        item.optJSONArray("requiredFiles")?.let { files ->
            for (i in 0 until files.length()) {
                val file = files.optString(i).trim()
                if (file.isNotEmpty() && !file.startsWith("/") && !file.split("/").contains("..")) {
                    required.add(file)
                }
            }
        }
        return LinuxModuleSpec(
            id = id,
            displayName = displayName,
            description = item.optString("description").trim(),
            version = version,
            sha256 = item.optString("sha256").trim(),
            sizeBytes = item.optLong("sizeBytes", 0L).coerceAtLeast(0L),
            sources = sources,
            requiredFiles = required,
            license = item.optString("license").trim(),
        )
    }
}
