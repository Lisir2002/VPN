package com.riolu.vpn.linux

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * 本地 Linux 环境的门面。
 *
 * 对外只给两件事：把环境准备好，以及在里面开一个会话。
 * 正常情况下进程跑在隔离服务里；隔离服务连不上时退回宿主进程执行，
 * 功能不缺但隔离降级，界面上会标出当前模式。
 */
class LinuxEnv(private val context: Context) {

    private val store = LinuxEnvStore(context)
    private val client = LinuxEnvClient(context)
    private val host = LinuxEnvHost(context, store)
    private val local = LocalSessionHost(context, store)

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
            ?: return RunResult("无法启动本地环境：既连不上隔离服务，也起不了本地进程。", 126)
        return session.waitFor(timeoutMs)
    }

    /** 开一个交互会话，供终端页使用 */
    suspend fun openInteractive(cols: Int, rows: Int): LinuxSession? {
        if (!store.isInstalled()) return null
        store.prepareDirs()
        return open(listOf("/bin/sh", "-l"), "/root", cols, rows)
    }

    /** 开一个会话执行命令 */
    private suspend fun open(
        argv: List<String>,
        cwd: String,
        cols: Int,
        rows: Int,
    ): LinuxSession? {
        // 优先跑在隔离进程里
        if (client.ensureBound()) {
            val (prootArgv, env) = host.buildCommand(argv)
            val remote = client.open(prootArgv, env, cwd, cols, rows)
            if (remote != null) return remote
        }
        // 连不上隔离服务就退回宿主进程执行，功能不缺，隔离降级
        val id = "local-" + System.currentTimeMillis()
        val session = LinuxSession(id, local, LinuxSession.MODE_LOCAL)
        val opened = local.open(id, argv, cwd, cols, rows) { event -> session.deliver(event) }
        return if (opened) session else null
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
