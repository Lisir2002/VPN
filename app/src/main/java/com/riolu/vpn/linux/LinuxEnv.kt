package com.riolu.vpn.linux

import android.content.Context
import com.riolu.vpn.log.RioluLogger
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
 * 命令默认必须跑在隔离服务里；隔离服务连不上或拿不到文件权限时，
 * 模型触发的命令直接拒绝执行，不会退回应用主进程。
 * 终端页是用户自己敲命令，隔离不可用时可以退回宿主进程，
 * 界面上会明确标出「宿主进程（隔离降级）」。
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

    /**
     * 在隔离环境里跑一条命令，返回输出与退出码。
     *
     * 模型触发的命令不允许退回宿主进程执行：宿主进程用应用自己的 uid 运行，
     * 能读到应用私有数据，隔离服务不可用时宁可失败也不降低隔离级别。
     */
    suspend fun run(command: String, timeoutMs: Long): RunResult {
        if (!store.isInstalled()) {
            return RunResult("本地 Linux 环境还没装好，请先在「我的 → Linux 环境」里下载安装。", 127)
        }
        store.prepareDirs()
        val session = open(listOf("/bin/sh", "-lc", command), 120, 40, capture = true, allowLocalFallback = false)
            ?: return RunResult("隔离进程当前不可用，命令未执行（不会退回应用主进程运行）。", 126)
        return try {
            session.waitFor(timeoutMs)
        } finally {
            session.close()
        }
    }

    /** 开一个交互会话，供终端页使用；隔离不可用时允许退回宿主进程并标明降级 */
    suspend fun openInteractive(cols: Int, rows: Int): LinuxSession? {
        if (!store.isInstalled()) return null
        store.prepareDirs()
        return open(listOf("/bin/sh", "-l"), cols, rows, capture = false, allowLocalFallback = true)
    }

    /** 开一个会话执行命令 */
    private suspend fun open(
        argv: List<String>,
        cols: Int,
        rows: Int,
        capture: Boolean,
        allowLocalFallback: Boolean,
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
                val (prootArgv, env) = host.buildCommand(argv, bindProc = true)
                val remote = client.open(prootArgv, env, hostCwd, cols, rows, capture)
                if (remote != null) return remote
                RioluLogger.w("LinuxEnv", "隔离服务未能打开会话，继续尝试可用模式")
            } else {
                RioluLogger.w(
                    "LinuxEnv",
                    "隔离服务无法访问环境文件：rootfs=" + store.rootfsDir.absolutePath +
                        "，nativeDir=" + nativeDir + "，tmp=" + store.tmpDir.absolutePath +
                        "，work=" + store.workDir.absolutePath,
                )
            }
        } else {
            RioluLogger.w("LinuxEnv", "隔离服务未连接")
        }
        if (!allowLocalFallback) return null
        // 终端页等用户主动操作的会话才允许降级；宿主进程里只绑 /dev，不暴露宿主 /proc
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
