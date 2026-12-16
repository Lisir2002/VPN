package com.riolu.vpn.linux

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * 本地 Linux 环境的门面。
 *
 * 对外只给两件事：把环境准备好，以及在里面开一个会话。
 * 进程本身跑在隔离服务里，这里只负责组装命令与调度。
 */
class LinuxEnv(private val context: Context) {

    private val store = LinuxEnvStore(context)
    private val client = LinuxEnvClient(context)
    private val host = LinuxEnvHost(context, store)

    val state: StateFlow<LinuxEnvState> = store.state

    /** 模型的读写工作目录 */
    val workDir: File get() = store.workDir

    /** 环境是否已经可用 */
    fun isReady(): Boolean = store.isInstalled()

    /** 必要时下载并解包环境 */
    suspend fun ensureReady(progress: (Int, String) -> Unit): Boolean {
        if (store.isInstalled()) {
            store.prepareDirs()
            return true
        }
        return store.install(progress)
    }

    /** 在环境里跑一条命令，返回输出与退出码 */
    suspend fun run(command: String, timeoutMs: Long): RunResult {
        if (!store.isInstalled()) {
            return RunResult("本地 Linux 环境还没装好，请先在「我的 → Linux 环境」里下载安装。", 127)
        }
        store.prepareDirs()
        val session = open(listOf("/bin/sh", "-lc", command), "/root", 120, 40)
            ?: return RunResult("无法启动本地环境：隔离服务没有连上。", 126)
        return session.waitFor(timeoutMs)
    }

    /** 开一个交互会话，供终端页使用 */
    suspend fun openInteractive(cols: Int, rows: Int): LinuxSession? {
        if (!store.isInstalled()) return null
        store.prepareDirs()
        return open(listOf("/bin/sh", "-l"), "/root", cols, rows)
    }

    /** 开一个会话执行命令 */
    private suspend fun open(argv: List<String>, cwd: String, cols: Int, rows: Int): LinuxSession? {
        if (!client.ensureBound()) return null
        val (prootArgv, env) = host.buildCommand(argv)
        return client.open(prootArgv, env, cwd, cols, rows)
    }

    /** 关闭隔离服务 */
    fun shutdown() {
        client.close()
    }
}

/** 一次命令执行的结果 */
data class RunResult(
    val output: String,
    val exitCode: Int,
)
