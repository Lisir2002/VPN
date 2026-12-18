package com.riolu.vpn.linux.module

import com.riolu.vpn.linux.ContainerProvision

/**
 * PostgreSQL 模块外壳。
 *
 * 物理数据仍落在现有 [ContainerProvision.PGDATA]，复用既有初始化、共享内存兼容库、
 * schema 迁移与备份逻辑；这里只补充统一的生命周期、目录声明、健康检查与升级边界。
 * 本阶段不做数据搬迁：旧用户升级时不会触发新的 initdb，也不会改变现有数据目录。
 */
class PgsqlModule(
    private var state: ModuleState = ModuleState.Stopped,
) : ModuleLifecycle {

    /** 既有数据目录保持不变；模块外壳不提供默认搬迁路径 */
    val legacyDataDir: String get() = ContainerProvision.PGDATA

    override fun manifest(): ModuleManifest = ModuleManifest(
        id = "postgresql",
        version = "${ContainerProvision.BUNDLED_PG_MAJOR}.${ContainerProvision.BUNDLED_POSTGRES}",
        displayName = "PostgreSQL 向量记忆库",
        dataDir = ContainerProvision.PGDATA,
        logDir = ContainerProvision.DATA_DIR,
        socket = ContainerProvision.SOCKET_DIR,
        limits = ModuleResourceLimits(
            maxThreads = 20,
            maxMemoryMb = 256,
            timeoutMs = 30_000L,
        ),
        description = "会话记忆的三级作用域向量库，使用 pgvector 扩展；通过本机 Unix socket 访问，不对外暴露端口。",
    )

    override fun state(): ModuleState = state

    override fun startCommand(): List<String> = listOf(
        "/usr/bin/pg_ctl",
        "-D", ContainerProvision.PGDATA,
        "-l", "${ContainerProvision.DATA_DIR}/postgres.log",
        "-w", "start",
    )

    override fun stopCommand(): List<String> = listOf(
        "/usr/bin/pg_ctl",
        "-D", ContainerProvision.PGDATA,
        "-m", "fast",
        "-w", "stop",
    )

    override fun healthCheck(readySignal: Boolean, reason: String): ModuleHealth = when {
        readySignal -> ModuleHealth(true, reason.ifBlank { "PostgreSQL 已通过本机 socket 响应" })
        else -> ModuleHealth(false, reason.ifBlank { "PostgreSQL 尚未就绪" })
    }

    override fun backupCommand(): List<String> = listOf(
        "/usr/bin/pg_dump",
        "-h", ContainerProvision.SOCKET_DIR,
        "-p", ContainerProvision.PGPORT,
        "-U", ContainerProvision.DB_USER,
        "-d", ContainerProvision.DATABASE,
        "-f", "${ContainerProvision.DATA_DIR}/backups/memory-latest.sql",
    )

    override fun rollbackCommand(): List<String> = listOf(
        "/usr/bin/psql",
        "-h", ContainerProvision.SOCKET_DIR,
        "-p", ContainerProvision.PGPORT,
        "-U", ContainerProvision.DB_USER,
        "-d", ContainerProvision.DATABASE,
        "-f", "${ContainerProvision.DATA_DIR}/backups/memory-latest.sql",
    )

    override fun upgradeHook(): List<String> = listOf(
        "升级前确认现有 ${ContainerProvision.PGDATA} 目录与既有 schema 版本保持不变；不触发数据库重新初始化，不搬迁数据。",
    )

    /** 状态由宿主适配器在启停与健康检查后更新；模块自身不跨进程改状态 */
    fun mark(next: ModuleState) {
        state = next
    }
}
