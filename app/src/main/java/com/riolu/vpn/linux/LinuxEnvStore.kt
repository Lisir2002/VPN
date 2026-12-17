package com.riolu.vpn.linux

import android.content.Context
import com.riolu.vpn.core.model.WorkspaceDefaults
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.vpn.DownloadMirrors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLException

/** 安装进行到哪一阶段 */
enum class LinuxEnvPhase(val label: String) {
    Connecting("连接下载源"),
    Downloading("正在下载"),
    Verifying("正在校验"),
    Extracting("正在解包"),
    Provisioning("正在初始化记忆库"),
}

/** 本地 Linux 环境的状态 */
sealed interface LinuxEnvState {
    /** 还没装 rootfs，也没有残留的下载 */
    data object Absent : LinuxEnvState

    /** 下载到一半取消了，已下载的部分留着下次接着下 */
    data class Paused(val progress: Int, val downloaded: Long, val total: Long) : LinuxEnvState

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
    ) : LinuxEnvState

    /** 可以用了 */
    data object Ready : LinuxEnvState

    /** 出问题了 */
    data class Failed(val message: String) : LinuxEnvState
}

/** 清单里的一项资源 */
data class LinuxEnvAsset(
    val file: String,
    val sha256: String,
)

/** 下载来源：名称 + 地址，内容都用同一份 SHA-256 校验 */
data class LinuxEnvSource(
    val name: String,
    val url: String,
)

/** 环境清单：rootfs 的来源与校验，以及随包运行时的校验值 */
data class LinuxEnvManifest(
    val rootfsVersion: String,
    val rootfsUrl: String,
    val rootfsSha256: String,
    val rootfsSize: Long,
    val sources: List<LinuxEnvSource>,
    val runtime: Map<String, LinuxEnvAsset>,
    val alpineVersion: String = "",
    val postgresVersion: String = "",
    val pgvectorVersion: String = "",
)

/**
 * 环境文件的落盘管理。
 *
 * rootfs 不随包分发，运行时从 Alpine 镜像下载并校验；
 * 下载支持断点续传与换源，校验通过后先解包到暂存目录再整体替换，
 * 解包后的目录要让隔离进程能读到，所以目录权限与普通应用数据不同。
 */
class LinuxEnvStore(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        // 只允许 https 内部跳转，禁止被重定向降级到明文
        .followSslRedirects(false)
        .build()

    val envDir: File = File(context.filesDir, "env")
    val rootfsDir: File = File(envDir, "rootfs")
    val workDir: File = File(envDir, "work")
    val workspacesDir: File = File(envDir, "workspaces")
    val libDir: File = File(envDir, "lib")
    val tmpDir: File = File(envDir, "tmp")

    /** 某个项目工作区在容器 /root 下挂载的宿主目录；默认工作区沿用旧的 work 目录 */
    fun workspaceRoot(workspaceId: String): File =
        if (workspaceId == WorkspaceDefaults.DEFAULT_ID) workDir
        else File(File(workspacesDir, safeWorkspaceId(workspaceId)), "root")

    /** 某个项目工作区的容器 /tmp 绑定目录，避免临时文件跨项目可见 */
    fun workspaceTmp(workspaceId: String): File =
        if (workspaceId == WorkspaceDefaults.DEFAULT_ID) tmpDir
        else File(File(workspacesDir, safeWorkspaceId(workspaceId)), "tmp")

    private fun safeWorkspaceId(id: String): String =
        id.trim().takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,64}")) }
            ?: id.trim().filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(64).ifEmpty { "workspace" }

    /** 准备工作区目录与权限：新建的工作区首次执行命令或开终端前调用 */
    fun prepareWorkspaceDirs(workspaceId: String): Boolean = runCatching {
        if (workspaceId != WorkspaceDefaults.DEFAULT_ID) {
            envDir.setExecutable(true, false)
            workspacesDir.mkdirs()
            workspacesDir.setReadable(true, false)
            workspacesDir.setExecutable(true, false)
            val root = workspaceRoot(workspaceId).apply { mkdirs() }
            val tmp = workspaceTmp(workspaceId).apply { mkdirs() }
            root.setReadable(true, false)
            root.setWritable(true, false)
            root.setExecutable(true, false)
            tmp.setReadable(true, false)
            tmp.setWritable(true, false)
            tmp.setExecutable(true, false)
        }
        true
    }.getOrElse {
        RioluLogger.e(TAG, "工作区目录准备失败", it)
        false
    }

    /** 容器 /etc/resolv.conf 绑定的 DNS 配置，由 LinuxEnv 按当前网络生成 */
    val resolvConfFile: File = File(envDir, "resolv.conf")
    private val markerFile: File = File(envDir, "rootfs.json")
    private val partFile: File = File(envDir, "rootfs.tar.gz.part")
    private val legacyArchive: File = File(envDir, "rootfs.tar.gz")
    private val stagingDir: File = File(envDir, "rootfs.staging")
    private val backupDir: File = File(envDir, "rootfs.old")
    private val upgradeMarkerFile: File = File(envDir, "rootfs.marker.old")

    private val _state = MutableStateFlow<LinuxEnvState>(LinuxEnvState.Absent)
    val state: StateFlow<LinuxEnvState> = _state.asStateFlow()

    private val manifestCache: LinuxEnvManifest? by lazy { loadManifest() }

    init {
        migrateLegacyArchive()
        recoverInterruptedUpgrade()
        _state.value = initialState()
    }

    /** 读随包清单 */
    private fun loadManifest(): LinuxEnvManifest? = runCatching {
        val text = context.assets.open("linux-env.json").use { it.readBytes().toString(Charsets.UTF_8) }
        val root = JSONObject(text)
        val rootfs = root.getJSONObject("rootfs")
        val runtime = root.getJSONObject("runtime")
        val files = mutableMapOf<String, LinuxEnvAsset>()
        runtime.keys().forEach { key ->
            val item = runtime.getJSONObject(key)
            files[item.getString("file")] = LinuxEnvAsset(
                file = item.getString("file"),
                sha256 = item.optString("sha256"),
            )
        }
        val sources = mutableListOf<LinuxEnvSource>()
        rootfs.optJSONArray("mirrors")?.let { mirrors ->
            for (index in 0 until mirrors.length()) {
                val item = mirrors.optJSONObject(index) ?: continue
                val url = item.optString("url")
                if (url.isNotEmpty()) {
                    sources.add(LinuxEnvSource(item.optString("name", "镜像"), url))
                }
            }
        }
        val primaryUrl = rootfs.getString("url")
        if (sources.none { it.url == primaryUrl }) {
            sources.add(LinuxEnvSource("GitHub 直连", primaryUrl))
        }
        LinuxEnvManifest(
            rootfsVersion = rootfs.optString("version"),
            rootfsUrl = primaryUrl,
            rootfsSha256 = rootfs.getString("sha256"),
            rootfsSize = rootfs.optLong("size", 0L),
            sources = sources,
            runtime = files,
            alpineVersion = rootfs.optString("alpine", "3.25.1"),
            postgresVersion = rootfs.optString("postgres", "19.0"),
            pgvectorVersion = rootfs.optString("pgvector", "0.8.7"),
        )
    }.getOrNull()

    /** 随包清单，读不到返回 null */
    fun manifest(): LinuxEnvManifest? = manifestCache

    /** rootfs 版本号，展示用 */
    fun rootfsVersion(): String = manifest()?.rootfsVersion ?: "—"

    /** rootfs 压缩包大小，展示用 */
    fun rootfsSizeBytes(): Long = manifest()?.rootfsSize ?: 0L

    /** 磁盘上存在旧环境包，但还没升级到当前清单 */
    fun upgradePending(): Boolean {
        val manifest = manifest() ?: return false
        if (!File(rootfsDir, "bin/busybox").exists()) return false
        val marker = runCatching { JSONObject(markerFile.readText()) }.getOrNull() ?: return true
        return marker.optString("sha256") != manifest.rootfsSha256
    }

    /** 环境目录：隔离进程与应用进程不是同一个 uid，目录要能被它穿过去 */
    fun prepareDirs(): Boolean = runCatching {
        context.filesDir.setExecutable(true, false)
        envDir.mkdirs()
        rootfsDir.mkdirs()
        workDir.mkdirs()
        workspacesDir.mkdirs()
        libDir.mkdirs()
        tmpDir.mkdirs()
        envDir.setReadable(true, false)
        envDir.setExecutable(true, false)
        workspacesDir.setReadable(true, false)
        workspacesDir.setExecutable(true, false)
        rootfsDir.setReadable(true, false)
        rootfsDir.setExecutable(true, false)
        workDir.setReadable(true, false)
        workDir.setWritable(true, false)
        workDir.setExecutable(true, false)
        // 运行时库直接使用安装包的原生库目录（只读且受签名保护），数据目录里不再存放可执行副本
        libDir.setReadable(true, true)
        libDir.setWritable(true, true)
        libDir.setExecutable(true, true)
        clearLegacyRuntimeLibs()
        tmpDir.setReadable(true, false)
        tmpDir.setWritable(true, false)
        tmpDir.setExecutable(true, false)
        true
    }.getOrElse {
        RioluLogger.e(TAG, "环境目录准备失败", it)
        _state.value = LinuxEnvState.Failed("环境目录准备失败：" + (it.message ?: "未知原因"))
        false
    }

    /** 清掉旧版本复制到数据目录的运行时副本，避免被动态链接器优先加载 */
    private fun clearLegacyRuntimeLibs() {
        libDir.listFiles()?.forEach { file ->
            runCatching {
                if (file.isDirectory) file.deleteRecursively() else file.delete()
            }
        }
    }

    /** 老版本把压缩包直接落在 rootfs.tar.gz，升级后接着用它 */
    private fun migrateLegacyArchive() {
        if (legacyArchive.exists() && !partFile.exists() && legacyArchive.length() > 0) {
            runCatching { legacyArchive.renameTo(partFile) }
        }
    }

    /** rootfs 是否已经装好 */
    fun isInstalled(): Boolean {
        val manifest = manifest() ?: return false
        if (!File(rootfsDir, "bin/busybox").exists()) return false
        val marker = runCatching {
            JSONObject(markerFile.readText())
        }.getOrNull() ?: return false
        if (marker.optString("sha256") != manifest.rootfsSha256) return false
        if (marker.optInt("layout", 0) < ROOTFS_LAYOUT) {
            if (!repairLegacyRootfs(manifest)) return false
        }
        return true
    }

    /**
     * 修补旧版解包留下的环境目录。
     *
     * 旧版没有放开目录的穿越权限，还把相对符号链接写成了宿主绝对路径，
     * 隔离进程里起不来；这里就地修正目录权限与符号链接，补上新的布局标记。
     */
    private fun repairLegacyRootfs(manifest: LinuxEnvManifest): Boolean = runCatching {
        if (!rootfsDir.isDirectory) return@runCatching false
        val rootPath = rootfsDir.absolutePath
        val prefix = rootPath + File.separator
        Files.walkFileTree(
            rootfsDir.toPath(),
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val file = dir.toFile()
                    file.setReadable(true, false)
                    file.setExecutable(true, false)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isSymbolicLink) {
                        val target = runCatching { Files.readSymbolicLink(file).toString() }.getOrNull()
                        if (target != null && target.startsWith(prefix)) {
                            val guestPath = "/" + target.removePrefix(prefix)
                            runCatching {
                                Files.delete(file)
                                Files.createSymbolicLink(file, Paths.get(guestPath))
                            }
                        }
                    } else {
                        val target = file.toFile()
                        val executable = target.canExecute()
                        target.setReadable(true, false)
                        if (executable) {
                            target.setExecutable(true, false)
                        }
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        markerFile.writeText(
            JSONObject().apply {
                put("version", manifest.rootfsVersion)
                put("sha256", manifest.rootfsSha256)
                put("layout", ROOTFS_LAYOUT)
            }.toString(),
        )
        true
    }.getOrDefault(false)

    /** 根据磁盘上的现状算状态：已装好 / 待初始化记忆库 / 有未下完的部分 / 什么都没有 */
    private fun initialState(): LinuxEnvState {
        if (isInstalled()) {
            val manifest = manifest()
            val provisioned = manifest != null &&
                ContainerProvision.isProvisioned(rootfsDir, manifest.rootfsVersion)
            return if (provisioned) LinuxEnvState.Ready else LinuxEnvState.Failed("记忆库尚未初始化完成，点击重试")
        }
        return pausedState()
    }

    /** 把当前已下载的部分写成暂停状态 */
    private fun pausedState(): LinuxEnvState {
        val partial = if (partFile.exists()) partFile.length() else 0L
        if (partial <= 0L) return LinuxEnvState.Absent
        val total = manifest()?.rootfsSize ?: 0L
        val percent = if (total > 0L && partial < total) {
            ((partial * 100) / total).toInt().coerceIn(0, 99)
        } else {
            99
        }
        return LinuxEnvState.Paused(percent, partial, if (total > 0L) total else partial)
    }

    /** 重新读一遍磁盘状态，安装中或已有失败诊断时保持原样 */
    fun refreshState() {
        val current = _state.value
        if (current is LinuxEnvState.Installing || current is LinuxEnvState.Failed) return
        _state.value = initialState()
    }

    /**
     * 下载并解包 rootfs。
     *
     * 先下到 .part 文件，支持断点续传与多镜像轮换；
     * 下完先校验 SHA-256，通过后解包到暂存目录，成功后再替换正式目录，
     * 失败或取消都不会把已有的环境写坏。
     */
    suspend fun install(): Boolean = withContext(Dispatchers.IO) {
        if (isInstalled()) {
            runCatching { prepareDirs() }
            _state.value = LinuxEnvState.Ready
            return@withContext true
        }
        val manifest = manifest()
        if (manifest == null) {
            RioluLogger.e(TAG, "环境清单缺失，无法安装")
            _state.value = LinuxEnvState.Failed("环境清单缺失，请重新安装应用")
            return@withContext false
        }
        if (!prepareDirs()) return@withContext false
        migrateLegacyArchive()
        stagingDir.deleteRecursively()
        backupDir.deleteRecursively()
        val manifestTotal = manifest.rootfsSize
        val sources = if (DownloadMirrors.enabled) {
            manifest.sources.ifEmpty { listOf(LinuxEnvSource("GitHub 直连", manifest.rootfsUrl)) }
        } else {
            listOf(LinuxEnvSource("GitHub 直连", manifest.rootfsUrl))
        }
        val maxAttempts = sources.size.coerceAtLeast(1)
        var lastError = "下载失败，请检查网络后重试"
        RioluLogger.i(
            TAG,
            "开始安装 Linux 环境：${manifest.rootfsVersion}，${manifestTotal} 字节，下载源 ${sources.size} 个",
        )

        try {
            // 上次已经下完（例如取消在解包阶段）时先本地校验，通过就直接解包，不联网
            val existing = if (partFile.exists()) partFile.length() else 0L
            if (existing > 0L && (manifestTotal <= 0L || existing >= manifestTotal)) {
                _state.value = LinuxEnvState.Installing(
                    phase = LinuxEnvPhase.Verifying,
                    progress = 82,
                    message = "正在校验已下载的文件",
                    downloaded = existing,
                    total = existing,
                    source = "本地缓存",
                    attempt = 1,
                    attemptMax = maxAttempts,
                )
                if (sha256(partFile) == manifest.rootfsSha256) {
                    RioluLogger.i(TAG, "本地缓存校验通过，直接解包：$existing 字节")
                    extract(manifest)
                    RioluLogger.i(TAG, "Linux 环境安装完成")
                    return@withContext true
                }
                RioluLogger.w(TAG, "本地缓存校验不通过，删除后重新下载")
                partFile.delete()
            }

            var attempt = 1
            while (attempt <= maxAttempts) {
                val source = sources[(attempt - 1) % sources.size]
                val current = if (partFile.exists()) partFile.length() else 0L
                val startProgress = if (manifestTotal > 0L) {
                    (5 + (current * 75 / manifestTotal).toInt()).coerceIn(5, 80)
                } else {
                    5
                }
                _state.value = LinuxEnvState.Installing(
                    phase = LinuxEnvPhase.Connecting,
                    progress = startProgress,
                    message = "正在连接 " + source.name,
                    downloaded = current,
                    total = manifestTotal,
                    source = source.name,
                    attempt = attempt,
                    attemptMax = maxAttempts,
                )
                RioluLogger.i(
                    TAG,
                    "尝试下载源（$attempt/$maxAttempts）：${source.name} ${source.url}，已有 $current 字节",
                )
                try {
                    downloadFrom(source, manifest, attempt, maxAttempts)
                    val downloadedTotal = if (partFile.exists()) partFile.length() else 0L
                    _state.value = LinuxEnvState.Installing(
                        phase = LinuxEnvPhase.Verifying,
                        progress = 82,
                        message = "正在校验文件完整性",
                        downloaded = downloadedTotal,
                        total = downloadedTotal,
                        source = source.name,
                        attempt = attempt,
                        attemptMax = maxAttempts,
                    )
                    val digest = sha256(partFile)
                    if (digest != manifest.rootfsSha256) {
                        RioluLogger.w(TAG, "文件校验不通过：期望 ${manifest.rootfsSha256}，实际 $digest")
                        partFile.delete()
                        throw DownloadError("文件校验不通过")
                    }
                    RioluLogger.i(TAG, "文件校验通过，开始解包：$downloadedTotal 字节")
                    extract(manifest)
                    RioluLogger.i(TAG, "Linux 环境安装完成")
                    return@withContext true
                } catch (cancel: CancellationException) {
                    RioluLogger.i(TAG, "安装已取消，保留已下载部分")
                    _state.value = pausedState()
                    throw cancel
                } catch (error: DownloadError) {
                    currentCoroutineContext().ensureActive()
                    lastError = error.message ?: "下载失败"
                    RioluLogger.w(TAG, "下载源失败（${source.name}）：$lastError")
                    attempt += 1
                } catch (error: IOException) {
                    currentCoroutineContext().ensureActive()
                    lastError = friendlyNetworkError(error)
                    RioluLogger.w(TAG, "下载源网络失败（${source.name}）：${error.message}", error)
                    attempt += 1
                } catch (error: ExtractionError) {
                    RioluLogger.e(TAG, "解包失败：${error.message}", error.cause ?: error)
                    _state.value = LinuxEnvState.Failed("解包失败：" + (error.message ?: "未知原因"))
                    return@withContext false
                }
            }
            val message = if (lastError.contains("请")) lastError else lastError + "，请稍后重试"
            RioluLogger.e(TAG, "Linux 环境安装失败：$message")
            _state.value = LinuxEnvState.Failed(message)
            false
        } catch (cancel: CancellationException) {
            RioluLogger.i(TAG, "安装已取消，保留已下载部分")
            _state.value = pausedState()
            throw cancel
        } catch (error: ExtractionError) {
            RioluLogger.e(TAG, "解包失败：${error.message}", error.cause ?: error)
            _state.value = LinuxEnvState.Failed("解包失败：" + (error.message ?: "未知原因"))
            false
        } catch (error: Throwable) {
            RioluLogger.e(TAG, "Linux 环境安装异常", error)
            _state.value = LinuxEnvState.Failed("环境安装失败：" + (error.message ?: "未知原因"))
            false
        }
    }

    /** 从某个来源下载到 .part 文件，支持从已有长度续传；是否完整以 SHA-256 为准 */
    private suspend fun downloadFrom(
        source: LinuxEnvSource,
        manifest: LinuxEnvManifest,
        attempt: Int,
        maxAttempts: Int,
    ) {
        currentCoroutineContext().ensureActive()
        val manifestTotal = manifest.rootfsSize
        val existing = if (partFile.exists()) partFile.length() else 0L
        val wantResume = existing > 0L && (manifestTotal <= 0L || existing < manifestTotal)
        val builder = Request.Builder()
            .url(source.url)
            .header("User-Agent", "RioluVPN")
            .header("Accept-Encoding", "identity")
        if (wantResume) {
            builder.header("Range", "bytes=" + existing + "-")
        }
        val call = client.newCall(builder.build())
        val job = currentCoroutineContext()[Job]
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching { call.cancel() }
            }
        }
        try {
            RioluLogger.i(TAG, "请求下载：${source.name}，已有 $existing 字节，续传=$wantResume")
            call.execute().use { response ->
                val code = response.code
                val append: Boolean
                when {
                    code == 206 && wantResume -> append = true
                    code == 200 -> {
                        if (partFile.exists()) partFile.delete()
                        append = false
                    }

                    code == 416 -> {
                        partFile.delete()
                        throw DownloadError("下载进度失效")
                    }

                    code in 200..299 -> {
                        if (partFile.exists()) partFile.delete()
                        append = false
                    }

                    code == 403 || code == 404 -> {
                        throw DownloadError("下载源不可用（HTTP " + code + "）")
                    }

                    code == 429 || code >= 500 -> {
                        throw DownloadError("下载源繁忙（HTTP " + code + "）")
                    }

                    else -> throw DownloadError("下载失败（HTTP " + code + "）")
                }
                RioluLogger.i(TAG, "下载响应：${source.name} HTTP $code，续传=$append，长度=${response.body?.contentLength() ?: 0L}")
                val body = response.body ?: throw DownloadError("下载内容为空")
                val startOffset = if (append) existing else 0L
                val remaining = body.contentLength()
                val serverTotal = if (remaining > 0L) startOffset + remaining else 0L
                // 进度总量优先用服务器给的实际长度，清单里的体积只作兜底
                val total = if (serverTotal > 0L) serverTotal else manifestTotal
                var downloaded = startOffset
                val startedAt = System.currentTimeMillis()
                var lastPublish = 0L
                FileOutputStream(partFile, append).use { output ->
                    body.source().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastPublish >= 100L) {
                                lastPublish = now
                                val elapsed = (now - startedAt).coerceAtLeast(1L)
                                val speed = ((downloaded - startOffset) * 1000L) / elapsed
                                val progress = if (total > 0L) {
                                    (5 + (downloaded * 75 / total).toInt()).coerceIn(5, 80)
                                } else {
                                    5
                                }
                                _state.value = LinuxEnvState.Installing(
                                    phase = LinuxEnvPhase.Downloading,
                                    progress = progress,
                                    message = "正在下载 Linux 环境",
                                    downloaded = downloaded,
                                    total = total,
                                    speedBps = speed,
                                    source = source.name,
                                    attempt = attempt,
                                    attemptMax = maxAttempts,
                                )
                            }
                        }
                    }
                }
                // 服务器给了长度却没收齐，说明连接中途断了，保留已下部分换个来源续传
                if (serverTotal > 0L && downloaded < serverTotal) {
                    RioluLogger.w(TAG, "下载中断：已收 $downloaded / $serverTotal 字节")
                    throw DownloadError("下载中断")
                }
                RioluLogger.i(TAG, "下载完成：$downloaded 字节，来源 ${source.name}")
                val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                val speed = ((downloaded - startOffset) * 1000L) / elapsed
                val progress = if (total > 0L) {
                    (5 + (downloaded * 75 / total).toInt()).coerceIn(5, 80)
                } else {
                    5
                }
                _state.value = LinuxEnvState.Installing(
                    phase = LinuxEnvPhase.Downloading,
                    progress = progress,
                    message = "正在下载 Linux 环境",
                    downloaded = downloaded,
                    total = total,
                    speedBps = speed,
                    source = source.name,
                    attempt = attempt,
                    attemptMax = maxAttempts,
                )
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    /** 校验通过后解包到暂存目录，再整体替换正式目录 */
    private suspend fun extract(manifest: LinuxEnvManifest) {
        val archiveLength = partFile.length().coerceAtLeast(1L)
        stagingDir.deleteRecursively()
        if (!stagingDir.mkdirs() && !stagingDir.isDirectory) {
            throw ExtractionError("无法创建解包目录")
        }
        var consumed = 0L
        var lastPublish = 0L
        RioluLogger.i(TAG, "开始解包：$archiveLength 字节")
        try {
            val source = object : FilterInputStream(FileInputStream(partFile)) {
                override fun read(): Int {
                    val value = super.read()
                    if (value >= 0) {
                        advance(1L)
                    }
                    return value
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val count = super.read(buffer, offset, length)
                    if (count > 0) {
                        advance(count.toLong())
                    }
                    return count
                }

                private fun advance(delta: Long) {
                    consumed += delta
                    val now = System.currentTimeMillis()
                    if (now - lastPublish >= 100L) {
                        lastPublish = now
                        val progress = (84 + (consumed * 15 / archiveLength).toInt()).coerceIn(84, 99)
                        _state.value = LinuxEnvState.Installing(
                            phase = LinuxEnvPhase.Extracting,
                            progress = progress,
                            message = "正在解包 Linux 环境",
                            downloaded = consumed.coerceAtMost(archiveLength),
                            total = archiveLength,
                        )
                    }
                }
            }
            var count = 0
            GZIPInputStream(source, 64 * 1024).use { gzip ->
                count = TarReader.extract(gzip, stagingDir)
            }
            RioluLogger.i(TAG, "解包完成：解出 $count 个文件")
            if (count <= 0) {
                throw IOException("压缩包里没有文件")
            }
        } catch (cancel: CancellationException) {
            RioluLogger.i(TAG, "解包已取消")
            stagingDir.deleteRecursively()
            throw cancel
        } catch (error: ExtractionError) {
            stagingDir.deleteRecursively()
            throw error
        } catch (error: Throwable) {
            stagingDir.deleteRecursively()
            throw ExtractionError(error.message ?: "压缩包无法解开", error)
        }

        // 升级前先校验 PGDATA 主版本，并把 /var/lib/riolu 完整复制到新目录逐文件校验。
        val hadOld = rootfsDir.exists()
        if (hadOld) {
            RootfsUpgrade.pgVersionError(rootfsDir, ContainerProvision.BUNDLED_PG_MAJOR)?.let { message ->
                stagingDir.deleteRecursively()
                throw ExtractionError(message)
            }
            try {
                val stats = RootfsUpgrade.preserveData(rootfsDir, stagingDir)
                if (stats.files > 0) {
                    RioluLogger.i(TAG, "已备份并校验记忆数据：${stats.files} 个文件，${stats.bytes} 字节")
                }
            } catch (error: Throwable) {
                stagingDir.deleteRecursively()
                throw ExtractionError(error.message ?: "备份记忆数据失败", error)
            }
        }

        // 顶层目录也要允许隔离进程穿过
        stagingDir.setReadable(true, false)
        stagingDir.setExecutable(true, false)
        backupDir.deleteRecursively()
        val oldMarker = if (markerFile.isFile) runCatching { markerFile.readText() }.getOrNull() else null
        if (hadOld) {
            if (!rootfsDir.renameTo(backupDir)) {
                stagingDir.deleteRecursively()
                throw ExtractionError("无法替换旧的环境目录")
            }
            runCatching {
                if (oldMarker != null) upgradeMarkerFile.writeText(oldMarker) else upgradeMarkerFile.delete()
            }.getOrElse {
                backupDir.renameTo(rootfsDir)
                stagingDir.deleteRecursively()
                throw ExtractionError("无法保存升级前的环境标记")
            }
        }
        if (!stagingDir.renameTo(rootfsDir)) {
            if (hadOld) {
                backupDir.renameTo(rootfsDir)
                restoreOldMarkerQuietly()
            }
            stagingDir.deleteRecursively()
            throw ExtractionError("无法启用解包目录")
        }
        RioluLogger.i(
            TAG,
            if (hadOld) "环境目录已替换，旧环境暂存用于回滚：${rootfsDir.absolutePath}"
            else "环境目录已启用：${rootfsDir.absolutePath}",
        )
        rootfsDir.setReadable(true, false)
        rootfsDir.setExecutable(true, false)
        val markerWritten = runCatching {
            markerFile.writeText(
                JSONObject().apply {
                    put("version", manifest.rootfsVersion)
                    put("sha256", manifest.rootfsSha256)
                    put("layout", ROOTFS_LAYOUT)
                }.toString(),
            )
        }.isSuccess
        if (!markerWritten) {
            runCatching { rootfsDir.deleteRecursively() }
            if (hadOld) {
                backupDir.renameTo(rootfsDir)
                restoreOldMarkerQuietly()
            } else {
                runCatching { markerFile.delete() }
            }
            stagingDir.deleteRecursively()
            throw ExtractionError("无法写入环境标记")
        }
        _state.value = LinuxEnvState.Ready
        true
    }

    /** 容器解包完成后先展示记忆库预置阶段，预置完成前不把环境标成可用 */
    fun markProvisioning() {
        _state.value = LinuxEnvState.Installing(
            phase = LinuxEnvPhase.Provisioning,
            progress = 99,
            message = "正在容器内初始化内置记忆库…",
        )
    }

    /** 记忆库也预置完成，整个容器安装才算结束 */
    fun markReady() {
        _state.value = LinuxEnvState.Ready
    }

    /** 记忆库预置失败时让安装页显示失败原因和重试入口 */
    fun markProvisionFailed(message: String) {
        val detail = message.ifBlank { "内置记忆库初始化失败，请重试或查看运行日志" }
        _state.value = LinuxEnvState.Failed(detail)
    }

    /** 环境升级与记忆库迁移都成功后，清理旧环境备份与下载缓存 */
    fun commitUpgrade() {
        runCatching { backupDir.deleteRecursively() }
        runCatching { stagingDir.deleteRecursively() }
        runCatching { upgradeMarkerFile.delete() }
        runCatching { partFile.delete() }
    }

    /**
     * 环境升级或记忆库迁移失败时回滚到旧环境目录。
     * 旧目录保留着升级前完整的 /var/lib/riolu，回滚不会丢 PGDATA 与记忆数据。
     */
    fun rollbackUpgrade(): Boolean {
        if (!backupDir.isDirectory) return false
        if (rootfsDir.exists() && !rootfsDir.deleteRecursively()) return false
        if (!backupDir.renameTo(rootfsDir)) return false
        restoreOldMarkerQuietly()
        runCatching { stagingDir.deleteRecursively() }
        return true
    }

    private fun restoreOldMarkerQuietly() {
        runCatching {
            if (upgradeMarkerFile.exists()) {
                markerFile.writeText(upgradeMarkerFile.readText())
            } else {
                markerFile.delete()
            }
        }
        runCatching { upgradeMarkerFile.delete() }
    }

    /** 处理升级过程中被中断留下的目录：新环境没写完就恢复旧环境，写完则等待继续迁移 */
    private fun recoverInterruptedUpgrade() {
        if (!backupDir.isDirectory) {
            if (!rootfsDir.exists()) stagingDir.deleteRecursively()
            return
        }
        val targetSha = manifest()?.rootfsSha256
        val markerSha = runCatching { JSONObject(markerFile.readText()).optString("sha256") }.getOrNull()
        val newActive = rootfsDir.isDirectory && targetSha != null && markerSha == targetSha
        if (newActive) {
            stagingDir.deleteRecursively()
            RioluLogger.w(TAG, "发现尚未完成提交的环境升级，保留旧环境用于回滚")
            return
        }
        if (rootfsDir.exists()) runCatching { rootfsDir.deleteRecursively() }
        if (backupDir.renameTo(rootfsDir)) {
            restoreOldMarkerQuietly()
            RioluLogger.w(TAG, "已恢复中断升级前的环境目录")
        }
        stagingDir.deleteRecursively()
    }

    /** 把网络异常翻成用户能看懂的原因 */
    private fun friendlyNetworkError(error: IOException): String = when (error) {
        is UnknownHostException -> "无法连接下载源，请检查网络"
        is SocketTimeoutException -> "下载超时，请检查网络后重试"
        is ConnectException -> "连接下载源失败，请检查网络后重试"
        is SSLException -> "安全连接失败，请检查系统时间与网络代理"
        else -> "网络中断，请检查网络后重试"
    }

    /** 文件的 SHA-256 */
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** 下载失败：换个来源或下一步重试，不算致命错误 */
    private class DownloadError(message: String) : Exception(message)

    /** 解包失败：不再换源重试，直接告诉用户 */
    private class ExtractionError(message: String, cause: Throwable? = null) : Exception(message, cause)

    private companion object {
        const val TAG = "LinuxEnv"

        /** rootfs 目录布局版本：符号链接与目录权限的修正方案 */
        const val ROOTFS_LAYOUT = 2
    }
}
