package com.riolu.vpn.linux.module

import com.riolu.vpn.linux.ocr.OcrModule

/**
 * 模块注册表与统一生命周期入口。
 *
 * 管理器按清单隔离各模块的目录、依赖、日志与版本；模块间除宿主适配器和显式声明的
 * Unix socket 外，不得直接访问对方数据目录或内部二进制。
 *
 * 隔离边界说明：proot 不是强安全沙箱，这里的隔离目标是生命周期、依赖、数据边界与
 * 故障域，而不是虚拟机级别的安全边界；不可信代码仍应在宿主侧做权限与审批管控。
 */
class ModuleManager(private val modules: List<ModuleLifecycle> = emptyList()) {

    /** 隔离边界的公开说明，供设置页与文档引用 */
    val isolationNotice: String =
        "proot 不是强安全沙箱：模块隔离覆盖生命周期、依赖、数据边界与故障域，不提供虚拟机级安全边界。"

    fun register(module: ModuleLifecycle): ModuleManager =
        ModuleManager(modules + module)

    fun module(id: String): ModuleLifecycle? = modules.firstOrNull { it.manifest().id == id }

    fun all(): List<ModuleLifecycle> = modules

    /** 汇总各模块状态，便于宿主展示就绪度 */
    fun statuses(): List<ModuleStatus> = modules.map { module ->
        ModuleStatus(
            id = module.manifest().id,
            version = module.manifest().version,
            state = module.state(),
            dataDir = module.manifest().dataDir,
            socket = module.manifest().socket,
        )
    }

    /** 启动指定模块并返回更新后的状态；模块不存在返回 null */
    fun start(id: String): ModuleStatus? {
        val module = module(id) ?: return null
        when (module) {
            is PgsqlModule -> module.mark(ModuleState.Starting)
            is OcrModule -> module.mark(ModuleState.Starting)
            else -> Unit
        }
        return statuses().firstOrNull { it.id == id }
    }

    /** 停止指定模块并返回更新后的状态；模块不存在返回 null */
    fun stop(id: String): ModuleStatus? {
        val module = module(id) ?: return null
        when (module) {
            is PgsqlModule -> module.mark(ModuleState.Stopping)
            is OcrModule -> module.mark(ModuleState.Stopping)
            else -> Unit
        }
        return statuses().firstOrNull { it.id == id }
    }
}

/** 对外展示的模块状态摘要 */
data class ModuleStatus(
    val id: String,
    val version: String,
    val state: ModuleState,
    val dataDir: String,
    val socket: String?,
)
