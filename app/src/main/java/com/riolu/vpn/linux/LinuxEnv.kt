package com.riolu.vpn.linux

import android.content.Context
import android.net.ConnectivityManager
import com.riolu.vpn.core.model.WorkspaceDefaults
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    private val provisionMutex = Mutex()
    private val curlMutex = Mutex()
    /** 容器里的 apk 共用同一把锁，避免记忆库预置与模型装软件同时写包数据库而互相报错 */
    private val apkMutex = Mutex()

    @Volatile
    private var provisionError: String? = null

    @Volatile
    private var curlInstallFailed = false

    val state: StateFlow<LinuxEnvState> = store.state

    /** 当前选中的项目工作区，终端等没有显式指定工作区的入口默认使用它 */
    @Volatile
    var activeWorkspaceId: String = WorkspaceDefaults.DEFAULT_ID
        private set

    fun setActiveWorkspace(workspaceId: String) {
        activeWorkspaceId = workspaceId.ifBlank { WorkspaceDefaults.DEFAULT_ID }
    }

    /** 某个项目的工作目录，也是容器里 /root 对应的宿主目录；不传时取当前选中的工作区 */
    fun workDir(workspaceId: String = activeWorkspaceId): File = store.workspaceRoot(workspaceId)

    /** 兼容旧调用：当前工作区在宿主侧对应的目录 */
    val workDir: File get() = store.workspaceRoot(activeWorkspaceId)

    /** 读取协程绑定的工作区；后台没有绑定时回落到当前选中的工作区 */
    private suspend fun currentWorkspaceId(): String =
        currentCoroutineContext()[WorkspaceContext]?.workspaceId ?: activeWorkspaceId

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
            if (!store.install()) return@launch
            // 容器解包后立刻预置 PostgreSQL 向量记忆库，预置完才算安装完成
            store.markProvisioning()
            val provisioned = ensureProvisioned()
            if (provisioned) {
                store.markReady()
            } else {
                store.markProvisionFailed(provisionError ?: "容器记忆库预置失败，请检查网络后重试")
            }
        }
    }

    /** 容器里是否有 curl；没有时 HTTP 工具会先补装，失败再用 busybox wget 兜底 */
    fun hasCurl(): Boolean = File(store.rootfsDir, "usr/bin/curl").isFile

    /** 必要时在容器内安装 curl，供 HTTP 与网页搜索工具使用 */
    suspend fun ensureCurl(): Boolean {
        if (!store.isInstalled()) return false
        if (hasCurl()) return true
        if (curlInstallFailed) return false
        return curlMutex.withLock {
            if (hasCurl()) return@withLock true
            if (curlInstallFailed) return@withLock false
            store.prepareDirs()
            prepareContainerDns()
            RioluLogger.i("LinuxEnv", "为容器补充 HTTP 客户端 curl")
            val result = apkMutex.withLock {
                prepareApkMirrorLocked()
                runInternal(
                    command = "apk add --no-cache curl >/var/lib/riolu/apk-curl.log 2>&1 || { tail -n 20 /var/lib/riolu/apk-curl.log; exit 1; }",
                    timeoutMs = 180_000L,
                    fakeRoot = true,
                )
            }
            if (result.exitCode == 0 && hasCurl()) {
                true
            } else {
                curlInstallFailed = true
                RioluLogger.w("LinuxEnv", "安装 curl 失败，将使用 busybox wget 兜底：" + result.output.take(400))
                false
            }
        }
    }

    /** 容器内是否已经预置 PostgreSQL 记忆库，且表结构已升级到当前版本 */
    fun isProvisioned(): Boolean =
        store.isInstalled() && ContainerProvision.markerSchema(store.rootfsDir) == ContainerProvision.SCHEMA_VERSION

    /** 上一次预置失败的原因，成功后清空 */
    fun provisionError(): String? = provisionError

    /** 取消正在进行的安装，已下载的部分会保留 */
    fun cancelInstall() {
        installJob?.cancel()
    }

    /** 必要时下载并解包环境，并确保 PostgreSQL 记忆库已经预置 */
    suspend fun ensureReady(): Boolean {
        val ready = if (store.isInstalled()) {
            store.prepareDirs()
            true
        } else {
            store.install()
        }
        if (!ready) return false
        if (isProvisioned()) {
            if (store.state.value !is LinuxEnvState.Ready) store.markReady()
            return true
        }
        store.markProvisioning()
        val provisioned = ensureProvisioned()
        if (provisioned) {
            store.markReady()
        } else {
            store.markProvisionFailed(provisionError ?: "容器记忆库预置失败，请检查网络后重试")
        }
        return provisioned
    }

    /** 串行执行会写入包数据库的 apk 命令，避免和记忆库预置互相抢锁，并支持逐块回传输出 */
    suspend fun runApk(
        command: String,
        timeoutMs: Long,
        onOutput: (suspend (String) -> Unit)? = null,
    ): RunResult = apkMutex.withLock {
        prepareApkMirrorLocked()
        runInternal(command, timeoutMs, fakeRoot = true, onOutput = onOutput)
    }

    /** 第一次安装包前探测并切换到可用的国内镜像，之后靠标记文件跳过 */
    private suspend fun prepareApkMirrorLocked() {
        val marker = File(store.rootfsDir, ContainerProvision.MIRROR_MARKER.removePrefix("/"))
        if (marker.isFile) return
        runCatching {
            runInternal(ContainerProvision.mirrorScript(), 60_000L, fakeRoot = true)
        }.onFailure { error ->
            RioluLogger.w("LinuxEnv", "探测 apk 国内镜像失败，将沿用默认软件源：" + (error.message ?: "未知原因"))
        }
    }

    /** 读取 rootfs 里某个日志或配置文件的尾部，用于安装失败时补充可观测信息 */
    private fun rootfsTail(relativePath: String, maxLines: Int = 40, maxChars: Int = 1000): String {
        val file = File(store.rootfsDir, relativePath.removePrefix("/"))
        if (!file.isFile) return ""
        return runCatching {
            file.readLines().takeLast(maxLines).joinToString("\n").trim().takeLast(maxChars)
        }.getOrDefault("")
    }

    /** 把安装失败的退出码、输出、apk.log 尾部与当时软件源拼成非空诊断信息 */
    private fun packageFailureDetail(result: RunResult): String {
        val outputTail = result.output.trim().takeLast(800)
        val logTail = rootfsTail("var/lib/riolu/apk.log", maxLines = 40, maxChars = 1000)
        val repos = rootfsTail("etc/apk/repositories", maxLines = 6, maxChars = 400).replace("\n", " ")
        return buildString {
            append("安装 PostgreSQL 组件失败（退出码 ").append(result.exitCode)
            if (result.exitCode < 0) append("，执行超时被终止")
            append("）")
            if (outputTail.isNotEmpty()) {
                append("：").append(outputTail)
            } else if (logTail.isNotEmpty()) {
                append("：").append(logTail)
            }
            if (outputTail.isNotEmpty() && logTail.isNotEmpty()) {
                val tailKey = logTail.takeLast(120)
                if (tailKey.isNotBlank() && !outputTail.contains(tailKey)) {
                    append("；apk.log 尾部：").append(logTail.takeLast(500))
                }
            }
            if (repos.isNotEmpty()) append("；软件源：").append(repos)
        }.take(1400)
    }

    /**
     * 确保容器里带有 PostgreSQL 与 pgvector 并完成建库。
     *
     * 软件包安装需要 root 角色写入 rootfs；数据库初始化与后续查询以普通用户运行，
     * 数据目录在 rootfs 的 /var/lib/riolu/pgdata，随容器持久保留。
     */
    suspend fun ensureProvisioned(): Boolean {
        if (!store.isInstalled()) {
            provisionError = "本地 Linux 环境还没装好"
            return false
        }
        if (isProvisioned()) return true
        return provisionMutex.withLock {
            if (isProvisioned()) return@withLock true
            store.prepareDirs()
            val previousSchema = ContainerProvision.markerSchema(store.rootfsDir)
            if (previousSchema > 0) {
                RioluLogger.i("LinuxEnv", "升级容器 PostgreSQL 记忆库表结构：$previousSchema → ${ContainerProvision.SCHEMA_VERSION}")
            } else {
                RioluLogger.i("LinuxEnv", "开始预置容器 PostgreSQL 记忆库")
                val packages = apkMutex.withLock {
                    prepareApkMirrorLocked()
                    runInternal(
                        command = ContainerProvision.packageScript(context.applicationInfo.uid),
                        timeoutMs = 300_000L,
                        fakeRoot = true,
                    )
                }
                if (packages.exitCode != 0) {
                    RioluLogger.w("LinuxEnv", packageFailureDetail(packages))
                    val repositories = rootfsTail("etc/apk/repositories", maxLines = 6, maxChars = 300)
                    var finalResult = packages
                    if (repositories.isNotEmpty() && !repositories.contains(ContainerProvision.OFFICIAL_REPOS)) {
                        RioluLogger.w("LinuxEnv", "镜像安装失败，切换 Alpine 官方源后重试一次")
                        runCatching {
                            runInternal(ContainerProvision.officialRepositoriesScript(), 30_000L, fakeRoot = true)
                        }
                        val retry = apkMutex.withLock {
                            runInternal(
                                command = ContainerProvision.packageScript(context.applicationInfo.uid),
                                timeoutMs = 300_000L,
                                fakeRoot = true,
                            )
                        }
                        if (retry.exitCode == 0) {
                            finalResult = retry
                        } else {
                            RioluLogger.w("LinuxEnv", "官方源重试仍失败：" + packageFailureDetail(retry))
                            finalResult = retry
                        }
                    }
                    if (finalResult.exitCode != 0) {
                        provisionError = packageFailureDetail(finalResult)
                        return@withLock false
                    }
                }
            }
            val database = runInternal(
                command = ContainerProvision.databaseInitScript(),
                timeoutMs = 150_000L,
                fakeRoot = false,
            )
            if (database.exitCode != 0 ||
                ContainerProvision.markerSchema(store.rootfsDir) != ContainerProvision.SCHEMA_VERSION
            ) {
                val outputTail = database.output.trim().takeLast(800)
                val initdbTail = rootfsTail("var/lib/riolu/initdb.log", maxLines = 30, maxChars = 600)
                val postgresTail = rootfsTail("var/lib/riolu/postgres.log", maxLines = 20, maxChars = 400)
                val detail = buildString {
                    append("初始化 PostgreSQL 记忆库失败（退出码 ").append(database.exitCode).append("）")
                    if (outputTail.isNotEmpty()) append("：").append(outputTail)
                    else if (initdbTail.isNotEmpty()) append("：").append(initdbTail)
                    if (postgresTail.isNotEmpty()) append("；postgres.log 尾部：").append(postgresTail.takeLast(300))
                }.take(1200)
                provisionError = detail
                RioluLogger.w("LinuxEnv", detail)
                return@withLock false
            }
            provisionError = null
            RioluLogger.i("LinuxEnv", "容器 PostgreSQL 记忆库预置完成")
            true
        }
    }

    /**
     * 在隔离环境里跑一条命令，返回输出与退出码。
     *
     * 模型触发的命令不允许退回宿主进程执行：宿主进程用应用自己的 uid 运行，
     * 能读到应用私有数据，隔离服务不可用时宁可失败也不降低隔离级别。
     */
    suspend fun run(command: String, timeoutMs: Long): RunResult =
        runInternal(command, timeoutMs, fakeRoot = true)

    /** 以容器普通用户身份运行命令：不启用 fake root，供 PostgreSQL 这类拒绝 root 身份的程序使用 */
    suspend fun runUnprivileged(command: String, timeoutMs: Long): RunResult =
        runInternal(command, timeoutMs, fakeRoot = false)

    /**
     * 准备目录、写入 DNS 配置并通过 Binder 打开会话都会同步阻塞调用线程，
     * 统一放到 IO 线程执行，调用方即使位于主线程也不会卡住界面。
     */
    private suspend fun runInternal(
        command: String,
        timeoutMs: Long,
        fakeRoot: Boolean,
        onOutput: (suspend (String) -> Unit)? = null,
    ): RunResult = withContext(Dispatchers.IO) {
        if (!store.isInstalled()) {
            return@withContext RunResult("本地 Linux 环境还没装好，请先在「我的 → Linux 环境」里下载安装。", 127)
        }
        val workspaceId = currentWorkspaceId()
        store.prepareDirs()
        store.prepareWorkspaceDirs(workspaceId)
        prepareContainerDns()
        val session = open(
            argv = listOf("/bin/sh", "-lc", command),
            cols = 120,
            rows = 40,
            capture = true,
            allowLocalFallback = false,
            fakeRoot = fakeRoot,
            workspaceId = workspaceId,
        ) ?: return@withContext RunResult("隔离进程当前不可用，命令未执行（不会退回应用主进程运行）。", 126)
        try {
            coroutineScope {
                val collector = onOutput?.let { callback ->
                    launch(Dispatchers.IO) {
                        session.events.collect { event ->
                            if (event is LinuxEvent.Output) {
                                callback(String(event.bytes, Charsets.UTF_8))
                            }
                        }
                    }
                }
                try {
                    session.waitFor(timeoutMs)
                } finally {
                    collector?.cancel()
                }
            }
        } finally {
            session.close()
        }
    }


    /**
     * 为容器写入当前网络的 DNS 配置，并绑定到容器的 /etc/resolv.conf。
     * 这只是环境准备，容器内的 apk / wget 等命令仍由容器自己联网。
     */
    private fun prepareContainerDns() {
        val servers = mutableListOf<String>()
        runCatching {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = manager?.activeNetwork
            manager?.getLinkProperties(network)?.dnsServers?.forEach { address ->
                val raw = address.hostAddress?.substringBefore('%')?.trim()
                if (!raw.isNullOrEmpty()) servers.add(raw)
            }
        }
        val chosen = servers.distinct().take(4).ifEmpty { listOf("223.5.5.5", "1.1.1.1") }
        val text = chosen.joinToString("\n", postfix = "\n") { "nameserver $it" }
        runCatching {
            store.resolvConfFile.writeText(text)
            store.resolvConfFile.setReadable(true, false)
        }.onFailure {
            RioluLogger.w("LinuxEnv", "写入容器 DNS 配置失败：" + (it.message ?: "未知原因"))
        }
    }

    /**
     * 在隔离环境里开一个长生命周期会话，供后台任务使用。
     *
     * 与普通命令一样不允许退回宿主进程；会话由调用方负责关闭。
     */
    suspend fun openCommand(command: String, capture: Boolean = false): LinuxSession? = withContext(Dispatchers.IO) {
        if (!store.isInstalled()) return@withContext null
        val workspaceId = currentWorkspaceId()
        store.prepareDirs()
        store.prepareWorkspaceDirs(workspaceId)
        prepareContainerDns()
        open(
            argv = listOf("/bin/sh", "-lc", command),
            cols = 120,
            rows = 40,
            capture = capture,
            allowLocalFallback = false,
            fakeRoot = true,
            workspaceId = workspaceId,
        )
    }

    /** 开一个交互会话，供终端页使用；隔离不可用时允许退回宿主进程并标明降级 */
    suspend fun openInteractive(cols: Int, rows: Int, workspaceId: String = activeWorkspaceId): LinuxSession? =
        withContext(Dispatchers.IO) {
            if (!store.isInstalled()) return@withContext null
            store.prepareDirs()
            store.prepareWorkspaceDirs(workspaceId)
            prepareContainerDns()
            // 打开终端时顺便在后台完成记忆库预置
            scope.launch { runCatching { ensureProvisioned() } }
            open(listOf("/bin/sh", "-l"), cols, rows, capture = false, allowLocalFallback = true, workspaceId = workspaceId)
        }

    /** 开一个会话执行命令；Binder 调用与目录准备放到 IO 线程，避免阻塞调用方 */
    private suspend fun open(
        argv: List<String>,
        cols: Int,
        rows: Int,
        capture: Boolean,
        allowLocalFallback: Boolean,
        fakeRoot: Boolean = true,
        workspaceId: String? = null,
    ): LinuxSession? = withContext(Dispatchers.IO) {
        val resolvedWorkspaceId = workspaceId ?: currentWorkspaceId()
        // 宿主进程的工作目录先切到可写目录，guest 里的工作目录由 proot 的 -w 决定
        val workDir = store.workspaceRoot(resolvedWorkspaceId)
        val tmpDir = store.workspaceTmp(resolvedWorkspaceId)
        store.prepareWorkspaceDirs(resolvedWorkspaceId)
        val hostCwd = workDir.absolutePath
        // 优先跑在隔离进程里，但先确认隔离进程拿得到 rootfs 与运行时库
        if (client.ensureBound()) {
            val nativeDir = context.applicationInfo.nativeLibraryDir
            val readPaths = buildList {
                add(File(store.rootfsDir, "bin/busybox").absolutePath)
                add(File(store.rootfsDir, "etc/profile").absolutePath)
                add(File(nativeDir, "libproot.so").absolutePath)
                add(File(nativeDir, "libproot-loader.so").absolutePath)
                if (store.resolvConfFile.isFile) add(store.resolvConfFile.absolutePath)
            }
            val allowed = client.canAccess(
                readPaths = readPaths,
                writePaths = listOf(tmpDir.absolutePath, workDir.absolutePath),
            )
            if (allowed) {
                val (prootArgv, env) = host.buildCommand(argv, bindProc = true, fakeRoot = fakeRoot, workspaceId = resolvedWorkspaceId)
                val remote = client.open(prootArgv, env, hostCwd, cols, rows, capture)
                if (remote != null) return@withContext remote
                RioluLogger.w("LinuxEnv", "隔离服务未能打开会话，继续尝试可用模式")
            } else {
                RioluLogger.w(
                    "LinuxEnv",
                    "隔离服务无法访问环境文件：rootfs=" + store.rootfsDir.absolutePath +
                        "，nativeDir=" + nativeDir + "，tmp=" + tmpDir.absolutePath +
                        "，work=" + workDir.absolutePath,
                )
            }
        } else {
            RioluLogger.w("LinuxEnv", "隔离服务未连接")
        }
        if (!allowLocalFallback) return@withContext null
        // 终端页等用户主动操作的会话才允许降级；宿主进程里只绑 /dev，不暴露宿主 /proc
        val id = "local-" + System.currentTimeMillis()
        val session = LinuxSession(id, local, LinuxSession.MODE_LOCAL, capture)
        val opened = local.open(id, argv, hostCwd, cols, rows, resolvedWorkspaceId) { event -> session.deliver(event) }
        if (opened) session else null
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
    /** 输出超过会话捕获上限，[output] 末尾只保留了截断提示 */
    val truncated: Boolean = false,
)
