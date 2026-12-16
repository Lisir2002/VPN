package com.riolu.vpn.linux

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * 本地 Linux 环境的门面。
 *
 * 对外给三件事：把环境准备好、查看环境状态、在里面开一个会话。
 * 正常情况下进程跑在隔离服务里；隔离服务连不上或者拿不到文件权限时
 * 退回宿主进程执行，功能不缺但隔离降级，界面上会标出当前模式。
 */
class LinuxEnv(private val context: Context) {

    private val store = LinuxEnvStore(context)
    private val client = LinuxEnvClient(context)
    private val host = LinuxEnvHost(context, store)
    private val local = LocalSessionHost(context, store)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var installJob: Job? = null

    val state: StateFlow<LinuxEnvState> = store.state

    /** 模型的读写工作目录，也是终端里 /root 对应的目录 */
    val workDir: File get() = store.workDir

    /** rootfs 的版本号，展示用 */
    fun rootfsVersion(): String = store.rootfsVersion()

    /** rootfs 压缩包的大小，展示用 */
    fun rootfsSizeBytes(): Long = store.rootfsSizeBytes()

    /** 环境是否已经可用 */
    fun isReady(): Boolean = store.isInstalled()

    /** 重新读一遍磁盘上的安装状态，离开安装中的状态才生效 */
    fun refreshState() {
        store.refreshState()
    }

    /** 开始下载并安装环境；已经在安装中时忽略重复调用 */
    fun install() {
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            store.install()
        }
    }

    /** 取消正在进行的安装，已下载的部分会保留 */
    fun cancelInstall() {
        installJob?.cancel()
    }

    /** 必要时下载并解包环境 */
    suspend fun ensureReady(): Boolean {
        if (store.isInstalled()) {
            store.prepareDirs()
            return true
        }
        return store.install()
    }

    /** 在环境里跑一条命令，返回输出与退出码 */
    suspend fun run(command: String, timeoutMs: Long): RunResult {
        if (!store.isInstalled()) {
            return RunResult("本地 Linux 环境还没装好，请先在「我的 → Linux 环境」里下载安装。", 127)
        }
        store.prepareDirs()
        val session = open(listOf("/bin/sh", "-lc", command), 120, 40, capture = true)
            ?: return RunResult("无法启动本地环境：既连不上隔离服务，也起不了本地进程。", 126)
        return session.waitFor(timeoutMs)
    }

    /** 开一个交互会话，供终端页使用 */
    suspend fun openInteractive(cols: Int, rows: Int): LinuxSession? {
        if (!store.isInstalled()) return null
        store.prepareDirs()
        return open(listOf("/bin/sh", "-l"), cols, rows, capture = false)
    }

    /** 开一个会话执行命令 */
    private suspend fun open(
        argv: List<String>,
        cols: Int,
        rows: Int,
        capture: Boolean,
    ): LinuxSession? {
        // 宿主进程的工作目录先切到可写目录，guest 里的工作目录由 proot 的 -w 决定
        val hostCwd = store.workDir.absolutePath
        // 优先跑在隔离进程里，但先确认隔离进程拿得到 rootfs 与运行时库
        if (client.ensureBound()) {
            val nativeDir = context.applicationInfo.nativeLibraryDir
            val allowed = client.canAccess(
                readPaths = listOf(
                    File(store.rootfsDir, "bin/busybox").absolutePath,
                    File(store.rootfsDir, "etc/profile").absolutePath,
                    File(nativeDir, "libproot.so").absolutePath,
                    File(nativeDir, "libproot-loader.so").absolutePath,
                ),
                writePaths = listOf(store.tmpDir.absolutePath, store.workDir.absolutePath),
            )
            if (allowed) {
                val (prootArgv, env) = host.buildCommand(argv)
                val remote = client.open(prootArgv, env, hostCwd, cols, rows, capture)
                if (remote != null) return remote
            }
        }
        // 隔离进程不可用时退回宿主进程执行，功能不缺，隔离降级
        val id = "local-" + System.currentTimeMillis()
        val session = LinuxSession(id, local, LinuxSession.MODE_LOCAL, capture)
        val opened = local.open(id, argv, hostCwd, cols, rows) { event -> session.deliver(event) }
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
