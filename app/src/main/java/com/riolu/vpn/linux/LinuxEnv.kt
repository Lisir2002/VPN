package com.riolu.vpn.linux

import android.content.Context
import android.net.ConnectivityManager
import com.riolu.vpn.core.model.WorkspaceDefaults
import com.riolu.vpn.linux.ocr.OcrArtifact
import com.riolu.vpn.linux.ocr.OcrHost
import com.riolu.vpn.linux.ocr.OcrModels
import com.riolu.vpn.linux.ocr.OcrRunResult
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.vpn.DownloadMirrors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 本地 Linux 环境的门面。
 *
 * 对外给三件事：把环境准备好、查看环境状态、在里面开一个会话。
 * 命令默认必须跑在隔离服务里；隔离服务连不上或拿不到文件权限时，
 * 模型触发的命令直接拒绝执行，不会退回应用主进程。
 * 终端页是用户自己敲命令，隔离不可用时可以退回宿主进程，
 * 界面上会明确标出「宿主进程（隔离降级）」。
 */
class LinuxEnv(private val context: Context) : OcrHost {

    private val store = LinuxEnvStore(context)
    private val modules = LinuxModuleStore(
        modulesRoot = File(store.envDir, "modules"),
        rootfsDir = store.rootfsDir,
        specs = loadModuleSpecs(),
        mirrorsEnabled = { DownloadMirrors.enabled },
    )
    /** OCR 产物声明：优先读 assets/ocr/ocr-manifest.json（由构建脚本回填 SHA-256），读不到用默认声明 */
    private val ocrArtifactCache: OcrArtifact by lazy { loadOcrArtifact() }
    private val client = LinuxEnvClient(context)
    private val host = LinuxEnvHost(context, store)
    private val local = LocalSessionHost(context, store)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var installJob: Job? = null
    private val moduleJobs = ConcurrentHashMap<String, Job>()
    private val provisionMutex = Mutex()
    private val curlMutex = Mutex()
    /** 容器里的 apk 共用同一把锁，避免记忆库预置与模型装软件同时写包数据库而互相报错 */
    private val apkMutex = Mutex()

    @Volatile
    private var provisionError: String? = null

    @Volatile
    private var curlInstallFailed = false

    val state: StateFlow<LinuxEnvState> = store.state

    /** 可选组件（OCR 等）的实时安装状态，供环境页持续监听 */
    val moduleStates: StateFlow<Map<String, LinuxModuleState>> = modules.states

    private val _provisioned = MutableStateFlow(isProvisioned())

    /** 记忆库预置状态，随安装、预置与页面刷新同步更新，避免界面停留在旧快照 */
    val provisioned: StateFlow<Boolean> = _provisioned.asStateFlow()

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

    /** 当前内置环境清单，界面展示系统版本与内置数据库版本 */
    fun manifest(): LinuxEnvManifest? = store.manifest()

    /** 磁盘上有旧环境包，但还没升级到当前清单，界面提示为可升级 */
    fun upgradePending(): Boolean = store.upgradePending()

    /** 环境是否已经可用 */
    fun isReady(): Boolean = store.isInstalled()

    /** 重新读一遍磁盘上的安装状态，离开安装中的状态才生效 */
    fun refreshState() {
        store.refreshState()
        modules.refresh()
        val provisionedNow = refreshProvisioned()
        if (!provisionedNow && store.isInstalled() && store.state.value is LinuxEnvState.Ready) {
            RioluLogger.w(
                "LinuxEnv",
                "环境状态与记忆库标记不一致：" +
                    ContainerProvision.provisionStatus(store.rootfsDir, store.manifest()?.rootfsVersion.orEmpty()),
            )
        }
    }

    /** 重新读取磁盘上的记忆库完成标记并更新可观察状态 */
    private fun refreshProvisioned(): Boolean = isProvisioned().also { _provisioned.value = it }

    // —— 可选组件包（OCR 等）——

    /** 当前 OCR 产物声明，供适配器核验模块文件与 SHA-256 */
    fun ocrArtifact(): OcrArtifact = ocrArtifactCache

    /** 当前清单声明的可选组件 */
    fun moduleSpecs(): List<LinuxModuleSpec> = modules.specs()

    /** 从磁盘重新核对组件安装状态 */
    fun refreshModules() {
        modules.refresh()
    }

    /** 开始安装或继续安装一个可选组件；同一组件安装中时忽略重复调用 */
    fun installModule(id: String) {
        if (moduleJobs[id]?.isActive == true) return
        moduleJobs[id] = scope.launch {
            try {
                modules.install(id)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                RioluLogger.e("LinuxEnv", "组件 " + id + " 安装异常", error)
                modules.markFailed(id, "组件安装异常：" + (error.message ?: "未知原因"))
            }
        }
    }

    /** 取消组件安装，已下载部分保留为暂停状态 */
    fun cancelModule(id: String) {
        moduleJobs[id]?.cancel()
    }

    /** 卸载可选组件：只删除组件自己的目录与缓存，不改动环境与记忆数据 */
    fun removeModule(id: String) {
        val previous = moduleJobs.remove(id)
        scope.launch {
            previous?.cancelAndJoin()
            modules.remove(id)
        }
    }

    private fun loadModuleSpecs(): List<LinuxModuleSpec> = runCatching {
        val text = context.assets.open("linux-modules.json").use {
            it.readBytes().toString(Charsets.UTF_8)
        }
        LinuxModuleManifestParser.parse(text)
    }.getOrElse { error ->
        RioluLogger.w("LinuxEnv", "可选组件清单读取失败：" + (error.message ?: "未知原因"))
        emptyList()
    }

    private fun loadOcrArtifact(): OcrArtifact = runCatching {
        val text = context.assets.open("ocr/ocr-manifest.json").use {
            it.readBytes().toString(Charsets.UTF_8)
        }
        OcrModels.fromManifestJson(text)
    }.getOrNull() ?: OcrModels.preferred

    /** 开始下载并安装环境；已经在安装中时忽略重复调用 */
    fun install() {
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            try {
                if (!store.install()) {
                    modules.refresh()
                    return@launch
                }
                // 容器解包后立刻预置 PostgreSQL 向量记忆库，预置完才算安装完成
                store.markProvisioning()
                val provisioned = ensureProvisioned()
                _provisioned.value = provisioned
                if (provisioned) {
                    store.markReady()
                } else {
                    store.markProvisionFailed(provisionError ?: "内置记忆库初始化失败，请重试或查看运行日志")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                markProvisionException(error)
            } finally {
                modules.refresh()
            }
        }
    }

    /**
     * 后台补齐尚未完成的记忆库预置。
     *
     * 权限页打开或终端启动时调用：若环境已经解包但记忆库还没预置完成，
     * 立即进入初始化流程并同步界面状态，而不是停留在旧的待初始化快照。
     */
    fun ensureProvisionedAsync() {
        if (installJob?.isActive == true) return
        if (!store.isInstalled() || isProvisioned()) {
            refreshProvisioned()
            return
        }
        installJob = scope.launch {
            try {
                store.markProvisioning()
                val provisioned = ensureProvisioned()
                _provisioned.value = provisioned
                if (provisioned) {
                    store.markReady()
                } else {
                    store.markProvisionFailed(provisionError ?: "内置记忆库初始化失败，请重试或查看运行日志")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                markProvisionException(error)
            } finally {
                modules.refresh()
            }
        }
    }

    private fun markProvisionException(error: Throwable) {
        _provisioned.value = false
        val message = "内置记忆库初始化失败：" + (error.message ?: error.javaClass.simpleName)
        provisionError = message
        RioluLogger.w("LinuxEnv", message, error)
        store.markProvisionFailed(message)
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

    /** 容器内是否已经预置 PostgreSQL 记忆库，且表结构与环境版本都已同步 */
    fun isProvisioned(): Boolean {
        val version = store.manifest()?.rootfsVersion ?: return false
        return store.isInstalled() && ContainerProvision.isProvisioned(store.rootfsDir, version)
    }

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
        _provisioned.value = provisioned
        if (provisioned) {
            store.markReady()
        } else {
            store.markProvisionFailed(provisionError ?: "内置记忆库初始化失败，请重试或查看运行日志")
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
     * 新环境包已经内置数据库组件，直接在本机初始化或迁移；旧环境包缺少组件时
     * 保留 apk 兼容安装路径。升级环境包后如果建库或迁移失败，会回滚到升级前
     * 的环境目录，原 PGDATA 与记忆数据保持不变。
     */
    suspend fun ensureProvisioned(): Boolean {
        if (!store.isInstalled()) {
            provisionError = "本地 Linux 环境还没装好"
            return false
        }
        val runtimeVersion = store.manifest()?.rootfsVersion.orEmpty()
        if (runtimeVersion.isBlank()) {
            provisionError = "环境清单缺少 rootfs 版本号，无法校验记忆库状态"
            return false
        }
        store.prepareDirs()
        val shimSource = File(context.applicationInfo.nativeLibraryDir, "libriolu_shm.so")
        if (ContainerProvision.installShim(store.rootfsDir, shimSource)) {
            RioluLogger.i("LinuxEnv", "已安装容器共享内存兼容库")
        } else {
            RioluLogger.w("LinuxEnv", "共享内存兼容库安装失败：${shimSource.absolutePath}")
        }
        if (isProvisioned()) {
            _provisioned.value = true
            store.commitUpgrade()
            return true
        }
        return provisionMutex.withLock {
            if (isProvisioned()) {
                _provisioned.value = true
                store.commitUpgrade()
                return@withLock true
            }
            store.prepareDirs()
            if (!ContainerProvision.ensureContainerUser(store.rootfsDir, context.applicationInfo.uid)) {
                return@withLock failProvisioning("无法在 rootfs 内写入容器用户条目")
            }
            val previousSchema = ContainerProvision.markerSchema(store.rootfsDir)
            val previousRuntime = ContainerProvision.runtimeMarker(store.rootfsDir)
            if (previousSchema > 0) {
                RioluLogger.i(
                    "LinuxEnv",
                    "检查容器 PostgreSQL 记忆库迁移：schema $previousSchema → ${ContainerProvision.SCHEMA_VERSION}，环境 ${previousRuntime.ifBlank { "旧版" }} → $runtimeVersion",
                )
            } else {
                RioluLogger.i("LinuxEnv", "开始初始化容器 PostgreSQL 记忆库，环境 $runtimeVersion")
            }
            RootfsUpgrade.pgVersionError(store.rootfsDir, ContainerProvision.BUNDLED_PG_MAJOR)?.let { message ->
                provisionError = message
                RioluLogger.w("LinuxEnv", message)
                return@withLock false
            }
            val missing = ContainerProvision.missingBundledComponents(store.rootfsDir)
            if (missing.isEmpty()) {
                RioluLogger.i(
                    "LinuxEnv",
                    "使用环境包内置 PostgreSQL ${ContainerProvision.BUNDLED_POSTGRES} 与 pgvector ${ContainerProvision.BUNDLED_PGVECTOR}",
                )
                val setup = runInternal(
                    command = ContainerProvision.userSetupScript(context.applicationInfo.uid),
                    timeoutMs = 30_000L,
                    fakeRoot = true,
                )
                if (setup.exitCode != 0) {
                    val detail = provisioningFailureDetail(setup, "容器用户与目录准备失败", runtimeVersion)
                    return@withLock failProvisioning(detail)
                }
            } else {
                RioluLogger.w("LinuxEnv", "当前环境包缺少内置组件：" + missing.joinToString("、") + "，尝试 apk 兼容安装")
                val installed = installFallbackPackages()
                if (!installed) {
                    return@withLock false
                }
            }
            val database = runInternal(
                command = ContainerProvision.databaseInitScript(runtimeVersion),
                timeoutMs = 150_000L,
                fakeRoot = false,
            )
            if (database.exitCode != 0 ||
                !ContainerProvision.isProvisioned(store.rootfsDir, runtimeVersion)
            ) {
                val title = if (missing.isEmpty()) {
                    "初始化内置 PostgreSQL 记忆库失败"
                } else {
                    "初始化 PostgreSQL 记忆库失败"
                }
                val detail = provisioningFailureDetail(database, title, runtimeVersion)
                return@withLock failProvisioning(detail)
            }
            provisionError = null
            _provisioned.value = true
            store.commitUpgrade()
            RioluLogger.i("LinuxEnv", "容器 PostgreSQL 记忆库已就绪（环境 $runtimeVersion）")
            true
        }
    }

    /** 旧环境包缺少数据库组件时的兼容安装，保留镜像切换与官方源兜底 */
    private suspend fun installFallbackPackages(): Boolean {
        val packages = apkMutex.withLock {
            prepareApkMirrorLocked()
            runInternal(
                command = ContainerProvision.packageScript(context.applicationInfo.uid),
                timeoutMs = 300_000L,
                fakeRoot = true,
            )
        }
        if (packages.exitCode == 0 && ContainerProvision.hasPostgresRuntime(store.rootfsDir)) return true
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
            if (retry.exitCode == 0 && ContainerProvision.hasPostgresRuntime(store.rootfsDir)) return true
            RioluLogger.w("LinuxEnv", "官方源重试仍失败：" + packageFailureDetail(retry))
            finalResult = retry
        }
        val detail = packageFailureDetail(finalResult) + "；缺失组件：" +
            ContainerProvision.missingBundledComponents(store.rootfsDir).joinToString("、")
        failProvisioning(detail)
        return false
    }

    /** 组装预置失败信息，保证任何失败都有退出码、用户条目与日志依据 */
    private fun provisioningFailureDetail(
        result: RunResult,
        title: String,
        runtimeVersion: String,
    ): String {
        val outputTail = result.output.trim().takeLast(800)
        val initdbTail = rootfsTail("var/lib/riolu/initdb.log", maxLines = 30, maxChars = 600)
        val postgresTail = rootfsTail("var/lib/riolu/postgres.log", maxLines = 20, maxChars = 400)
        val schema = ContainerProvision.markerSchema(store.rootfsDir)
        val runtime = ContainerProvision.runtimeMarker(store.rootfsDir).ifBlank { "无" }
        val runtimeUid = context.applicationInfo.uid
        val passwdHas = ContainerProvision.hasContainerPasswd(store.rootfsDir, runtimeUid)
        val groupHas = ContainerProvision.hasContainerGroup(store.rootfsDir, runtimeUid)
        return buildString {
            append(title)
            append("（退出码 ").append(result.exitCode)
            if (result.exitCode < 0) append("，执行超时被终止")
            append("；schema=").append(schema).append("，环境记录=").append(runtime)
            append("，目标环境=").append(runtimeVersion)
            append("；当前 uid=").append(runtimeUid)
            append("，passwd=").append(if (passwdHas) "存在" else "缺失")
            append("，group=").append(if (groupHas) "存在" else "缺失").append("）")
            when {
                outputTail.isNotEmpty() -> append("：").append(outputTail)
                initdbTail.isNotEmpty() -> append("：").append(initdbTail)
                postgresTail.isNotEmpty() -> append("：").append(postgresTail)
                else -> append("：未捕获到输出，请查看运行日志")
            }
            if (postgresTail.isNotEmpty() && !outputTail.contains(postgresTail.takeLast(120))) {
                append("；postgres.log 尾部：").append(postgresTail.takeLast(400))
            }
        }.take(1500)
    }

    /** 预置失败时保留诊断信息，并尝试回滚升级前的环境与数据 */
    private fun failProvisioning(message: String): Boolean {
        val base = message.ifBlank { "内置记忆库初始化失败，请重试或查看运行日志" }
        _provisioned.value = false
        val rolledBack = runCatching { store.rollbackUpgrade() }.getOrDefault(false)
        provisionError = if (rolledBack) {
            base + "；已回滚到升级前的环境与记忆数据，原数据未受影响"
        } else {
            base
        }
        RioluLogger.w("LinuxEnv", provisionError ?: base)
        return false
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
            // 打开终端时顺便在后台完成记忆库预置，并同步界面状态
            ensureProvisionedAsync()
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
                val (prootArgv, env) = host.buildCommand(argv, fakeRoot = fakeRoot, workspaceId = resolvedWorkspaceId)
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
        // 终端页等用户主动操作的会话才允许降级；宿主进程里同样只绑 /dev，不暴露宿主 /proc
        val id = "local-" + System.currentTimeMillis()
        val session = LinuxSession(id, local, LinuxSession.MODE_LOCAL, capture)
        val opened = local.open(id, argv, hostCwd, cols, rows, resolvedWorkspaceId) { event -> session.deliver(event) }
        if (opened) session else null
    }

    // —— OcrHost：给 OCR 适配器提供容器执行与临时目录 ——

    override fun isRootfsInstalled(): Boolean = store.isInstalled()

    override fun rootfsDir(): File = store.rootfsDir

    override suspend fun sharedTmpDir(): File {
        val workspaceId = currentWorkspaceId()
        store.prepareDirs()
        store.prepareWorkspaceDirs(workspaceId)
        return store.workspaceTmp(workspaceId)
    }

    override suspend fun execute(command: String, timeoutMs: Long): OcrRunResult {
        val result = run(command, timeoutMs)
        return OcrRunResult(result.output, result.exitCode, result.truncated)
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
