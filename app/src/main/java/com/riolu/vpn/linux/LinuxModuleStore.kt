package com.riolu.vpn.linux

import com.riolu.vpn.log.RioluLogger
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
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLException

/**
 * 可选组件包管理器。
 *
 * 组件包下载到应用私有缓存，校验 SHA-256 后解包到 rootfs 的 /var/lib/riolu/<id>，
 * 和 rootfs 升级、记忆库预置互相独立：装或卸组件不会改动系统文件与 PGDATA，
 * 环境升级保留 /var/lib/riolu 时组件也会随数据目录保留下来。
 *
 * 状态按受控的组件 id 放在 StateFlow 中，安装、暂停、失败、完成都会实时推给界面；
 * 产物 SHA-256 尚未回填时直接标记 Unavailable，不发请求、不伪造安装结果。
 */
class LinuxModuleStore(
    private val modulesRoot: File,
    private val rootfsDir: File,
    private val specs: List<LinuxModuleSpec>,
    private val mirrorsEnabled: () -> Boolean = { true },
    private val client: OkHttpClient = defaultClient(),
) {

    private val byId: Map<String, LinuxModuleSpec> = specs.associateBy { it.id }
    private val stateLock = Any()
    private val _states = MutableStateFlow<Map<String, LinuxModuleState>>(emptyMap())
    val states: StateFlow<Map<String, LinuxModuleState>> = _states.asStateFlow()

    init {
        refresh()
    }

    /** 当前清单声明的可选组件 */
    fun specs(): List<LinuxModuleSpec> = specs

    /** 读取磁盘现状刷新状态；正在安装中的条目保持实时进度不覆盖 */
    fun refresh() {
        val current = _states.value
        val next = LinkedHashMap<String, LinuxModuleState>()
        for (spec in specs) {
            val existing = current[spec.id]
            val value = when {
                existing is LinuxModuleState.Installing -> existing
                isInstalled(spec) -> installedState(spec)
                !spec.sha256Resolved() || spec.sources.isEmpty() ->
                    LinuxModuleState.Unavailable(UNPUBLISHED_REASON)
                else -> {
                    val part = partFile(spec)
                    val partial = if (part.isFile) part.length() else 0L
                    when {
                        partial > 0L -> pausedState(spec, partial)
                        existing is LinuxModuleState.Failed -> existing
                        else -> LinuxModuleState.NotInstalled
                    }
                }
            }
            next[spec.id] = value
        }
        synchronized(stateLock) {
            _states.value = next
        }
    }

    /** 组件是否已按清单安装完成：核验安装标记、版本、SHA-256 与必需文件 */
    fun isInstalled(spec: LinuxModuleSpec): Boolean {
        if (!spec.sha256Resolved()) return false
        val target = targetDir(spec.id)
        val marker = markerFile(spec.id)
        if (!marker.isFile) return false
        val root = runCatching { JSONObject(marker.readText()) }.getOrNull() ?: return false
        if (root.optString("id") != spec.id) return false
        if (root.optString("version") != spec.version) return false
        if (root.optString("sha256") != spec.sha256) return false
        return spec.requiredFiles.all { relative -> File(target, relative).isFile }
    }

    /** 下载、校验并解包一个组件包；已安装时直接返回 true */
    suspend fun install(specId: String): Boolean = withContext(Dispatchers.IO) {
        val spec = byId[specId] ?: return@withContext false
        if (isInstalled(spec)) {
            updateState(spec.id, installedState(spec))
            return@withContext true
        }
        if (!File(rootfsDir, "bin/busybox").isFile) {
            updateState(spec.id, LinuxModuleState.Failed("请先安装 Linux 环境，再安装可选组件"))
            RioluLogger.w(TAG, "组件 " + spec.id + " 安装失败：Linux 环境尚未安装")
            return@withContext false
        }
        if (!spec.sha256Resolved() || spec.sources.isEmpty()) {
            updateState(spec.id, LinuxModuleState.Unavailable(UNPUBLISHED_REASON))
            RioluLogger.w(TAG, "组件 " + spec.id + " 产物尚未发布，拒绝安装")
            return@withContext false
        }
        val cacheDir = File(modulesRoot, spec.id)
        if (!cacheDir.isDirectory && !cacheDir.mkdirs()) {
            updateState(spec.id, LinuxModuleState.Failed("无法创建组件缓存目录"))
            return@withContext false
        }
        val part = partFile(spec)
        val staging = File(cacheDir, "staging")
        val sources = if (mirrorsEnabled()) spec.sources else spec.sources.take(1)
        val maxAttempts = sources.size.coerceAtLeast(1)
        var lastError = "下载失败，请检查网络后重试"
        RioluLogger.i(
            TAG,
            "开始安装组件 " + spec.id + "：版本 " + spec.version + "，下载源 " + sources.size + " 个",
        )
        try {
            // 上次已下完但尚未安装（例如取消在解包阶段）时先本地校验，通过直接解包
            val existing = if (part.isFile) part.length() else 0L
            if (existing > 0L && (spec.sizeBytes <= 0L || existing >= spec.sizeBytes)) {
                updateState(
                    spec.id,
                    LinuxModuleState.Installing(
                        phase = LinuxEnvPhase.Verifying,
                        progress = 82,
                        message = "正在校验已下载的组件包",
                        downloaded = existing,
                        total = existing,
                        source = "本地缓存",
                    ),
                )
                val digest = RootfsUpgrade.sha256(part)
                if (digest == spec.sha256) {
                    extractAndInstall(spec, part, staging)
                    part.delete()
                    RioluLogger.i(TAG, "组件 " + spec.id + " 安装完成")
                    return@withContext true
                }
                RioluLogger.w(TAG, "本地组件包校验不通过，重新下载：" + spec.id)
                part.delete()
            }
            var attempt = 1
            while (attempt <= maxAttempts) {
                val source = sources[attempt - 1]
                try {
                    downloadFrom(spec, source, part, attempt, maxAttempts)
                    val downloadedTotal = part.length()
                    updateState(
                        spec.id,
                        LinuxModuleState.Installing(
                            phase = LinuxEnvPhase.Verifying,
                            progress = 82,
                            message = "正在校验组件包完整性",
                            downloaded = downloadedTotal,
                            total = downloadedTotal,
                            source = source.name,
                            attempt = attempt,
                            attemptMax = maxAttempts,
                        ),
                    )
                    val digest = RootfsUpgrade.sha256(part)
                    if (digest != spec.sha256) {
                        RioluLogger.w(
                            TAG,
                            "组件 " + spec.id + " 校验不通过：期望 " + spec.sha256 + "，实际 " + digest,
                        )
                        part.delete()
                        throw DownloadError("文件校验不通过")
                    }
                    extractAndInstall(spec, part, staging)
                    part.delete()
                    RioluLogger.i(TAG, "组件 " + spec.id + " 安装完成")
                    return@withContext true
                } catch (cancel: CancellationException) {
                    RioluLogger.i(TAG, "组件 " + spec.id + " 安装已取消，保留已下载部分")
                    val partial = if (part.isFile) part.length() else 0L
                    updateState(
                        spec.id,
                        if (partial > 0L) pausedState(spec, partial) else LinuxModuleState.NotInstalled,
                    )
                    throw cancel
                } catch (error: DownloadError) {
                    currentCoroutineContext().ensureActive()
                    lastError = error.message ?: "下载失败"
                    RioluLogger.w(TAG, "组件下载源失败（" + source.name + "）：" + lastError)
                    attempt += 1
                } catch (error: IOException) {
                    currentCoroutineContext().ensureActive()
                    lastError = friendlyNetworkError(error)
                    RioluLogger.w(
                        TAG,
                        "组件下载网络失败（" + source.name + "）：" + error.message,
                        error,
                    )
                    attempt += 1
                } catch (error: ExtractionError) {
                    RioluLogger.e(TAG, "组件解包失败：" + error.message, error.cause ?: error)
                    updateState(
                        spec.id,
                        LinuxModuleState.Failed("解包失败：" + (error.message ?: "未知原因")),
                    )
                    return@withContext false
                }
            }
            val message = if (lastError.contains("请")) lastError else lastError + "，请稍后重试"
            RioluLogger.e(TAG, "组件 " + spec.id + " 安装失败：" + message)
            updateState(spec.id, LinuxModuleState.Failed(message))
            false
        } catch (cancel: CancellationException) {
            val partial = if (part.isFile) part.length() else 0L
            updateState(
                spec.id,
                if (partial > 0L) pausedState(spec, partial) else LinuxModuleState.NotInstalled,
            )
            throw cancel
        } catch (error: ExtractionError) {
            RioluLogger.e(TAG, "组件解包失败：" + error.message, error.cause ?: error)
            updateState(
                spec.id,
                LinuxModuleState.Failed("解包失败：" + (error.message ?: "未知原因")),
            )
            false
        } catch (error: Throwable) {
            RioluLogger.e(TAG, "组件安装异常", error)
            updateState(
                spec.id,
                LinuxModuleState.Failed("组件安装失败：" + (error.message ?: "未知原因")),
            )
            false
        }
    }

    /** 卸载组件：只删除该组件自己的安装目录与缓存，不触碰环境与记忆数据 */
    fun remove(specId: String): Boolean {
        val spec = byId[specId] ?: return false
        val target = targetDir(spec.id)
        if (target.exists() && !target.deleteRecursively()) {
            updateState(spec.id, LinuxModuleState.Failed("卸载失败：无法删除组件目录"))
            return false
        }
        File(modulesRoot, spec.id).deleteRecursively()
        updateState(spec.id, idleState(spec))
        RioluLogger.i(TAG, "已卸载可选组件：" + spec.id)
        return true
    }

    /** 把异常失败写入状态，供宿主兜底展示 */
    fun markFailed(specId: String, message: String) {
        if (!byId.containsKey(specId)) return
        updateState(specId, LinuxModuleState.Failed(message))
    }

    /** 从某个来源下载到 .part 文件，支持断点续传；完整性由 SHA-256 校验 */
    private suspend fun downloadFrom(
        spec: LinuxModuleSpec,
        source: LinuxEnvSource,
        part: File,
        attempt: Int,
        maxAttempts: Int,
    ) {
        currentCoroutineContext().ensureActive()
        val existing = if (part.isFile) part.length() else 0L
        val wantResume = existing > 0L && (spec.sizeBytes <= 0L || existing < spec.sizeBytes)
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
            RioluLogger.i(TAG, "请求下载组件 " + spec.id + "：" + source.name + "，已有 " + existing + " 字节，续传=" + wantResume)
            call.execute().use { response ->
                val code = response.code
                val append: Boolean
                when {
                    code == 206 && wantResume -> append = true
                    code == 200 -> {
                        if (part.exists()) part.delete()
                        append = false
                    }

                    code == 416 -> {
                        part.delete()
                        throw DownloadError("下载进度失效")
                    }

                    code in 200..299 -> {
                        if (part.exists()) part.delete()
                        append = false
                    }

                    code == 403 || code == 404 -> throw DownloadError("下载源不可用（HTTP " + code + "）")
                    code == 429 || code >= 500 -> throw DownloadError("下载源繁忙（HTTP " + code + "）")
                    else -> throw DownloadError("下载失败（HTTP " + code + "）")
                }
                val body = response.body ?: throw DownloadError("下载内容为空")
                val startOffset = if (append) existing else 0L
                val remaining = body.contentLength()
                val serverTotal = if (remaining > 0L) startOffset + remaining else 0L
                val total = if (serverTotal > 0L) serverTotal else spec.sizeBytes
                var downloaded = startOffset
                val startedAt = System.currentTimeMillis()
                var lastPublish = 0L
                FileOutputStream(part, append).use { output ->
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
                                updateState(
                                    spec.id,
                                    LinuxModuleState.Installing(
                                        phase = LinuxEnvPhase.Downloading,
                                        progress = progress,
                                        message = "正在下载 " + spec.displayName,
                                        downloaded = downloaded,
                                        total = total,
                                        speedBps = speed,
                                        source = source.name,
                                        attempt = attempt,
                                        attemptMax = maxAttempts,
                                    ),
                                )
                            }
                        }
                    }
                }
                if (serverTotal > 0L && downloaded < serverTotal) {
                    RioluLogger.w(TAG, "组件下载中断：已收 " + downloaded + " / " + serverTotal + " 字节")
                    throw DownloadError("下载中断")
                }
                val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                val speed = ((downloaded - startOffset) * 1000L) / elapsed
                val progress = if (total > 0L) {
                    (5 + (downloaded * 75 / total).toInt()).coerceIn(5, 80)
                } else {
                    5
                }
                updateState(
                    spec.id,
                    LinuxModuleState.Installing(
                        phase = LinuxEnvPhase.Downloading,
                        progress = progress,
                        message = "正在下载 " + spec.displayName,
                        downloaded = downloaded,
                        total = total,
                        speedBps = speed,
                        source = source.name,
                        attempt = attempt,
                        attemptMax = maxAttempts,
                    ),
                )
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    /** 校验通过后解包到暂存目录，核对必需文件并原子替换正式组件目录 */
    private fun extractAndInstall(spec: LinuxModuleSpec, archive: File, staging: File) {
        val archiveLength = archive.length().coerceAtLeast(1L)
        staging.deleteRecursively()
        if (!staging.mkdirs() && !staging.isDirectory) {
            throw ExtractionError("无法创建解包目录")
        }
        try {
            updateState(
                spec.id,
                LinuxModuleState.Installing(
                    phase = LinuxEnvPhase.Extracting,
                    progress = 86,
                    message = "正在解包 " + spec.displayName,
                    downloaded = 0L,
                    total = archiveLength,
                ),
            )
            GZIPInputStream(FileInputStream(archive), 64 * 1024).use { gzip ->
                val count = TarReader.extract(gzip, staging)
                if (count <= 0) throw IOException("压缩包里没有文件")
            }
            val missing = spec.requiredFiles.filter { relative -> !File(staging, relative).isFile }
            if (missing.isNotEmpty()) {
                throw ExtractionError("组件包缺少文件：" + missing.joinToString("、"))
            }
            val now = System.currentTimeMillis()
            File(staging, MARKER_NAME).writeText(
                JSONObject().apply {
                    put("id", spec.id)
                    put("version", spec.version)
                    put("sha256", spec.sha256)
                    put("installedAt", now)
                    put("sizeBytes", archiveLength)
                }.toString(),
            )
            staging.setReadable(true, false)
            staging.setExecutable(true, false)
            val target = targetDir(spec.id)
            val parent = target.parentFile
            if (parent != null && !parent.isDirectory) {
                parent.mkdirs()
                parent.setReadable(true, false)
                parent.setExecutable(true, false)
            }
            if (target.exists()) {
                val backup = File(staging.parentFile, "old-" + now)
                if (!target.renameTo(backup)) throw ExtractionError("无法替换已安装的组件目录")
                if (!staging.renameTo(target)) {
                    backup.renameTo(target)
                    throw ExtractionError("无法启用组件目录")
                }
                backup.deleteRecursively()
            } else if (!staging.renameTo(target)) {
                throw ExtractionError("无法启用组件目录")
            }
            target.setReadable(true, false)
            target.setExecutable(true, false)
            updateState(spec.id, installedState(spec, archiveLength, now))
        } catch (error: ExtractionError) {
            staging.deleteRecursively()
            throw error
        } catch (error: Throwable) {
            staging.deleteRecursively()
            throw ExtractionError(error.message ?: "压缩包无法解开", error)
        }
    }

    private fun installedState(
        spec: LinuxModuleSpec,
        fallbackSize: Long = spec.sizeBytes,
        fallbackAt: Long = 0L,
    ): LinuxModuleState.Installed {
        val marker = runCatching { JSONObject(markerFile(spec.id).readText()) }.getOrNull()
        val version = marker?.optString("version").orEmpty().ifBlank { spec.version }
        val installedAt = marker?.optLong("installedAt", fallbackAt) ?: fallbackAt
        val size = marker?.optLong("sizeBytes", fallbackSize) ?: fallbackSize
        return LinuxModuleState.Installed(
            version = version,
            installedAt = installedAt,
            sizeBytes = if (size > 0L) size else fallbackSize,
        )
    }

    private fun idleState(spec: LinuxModuleSpec): LinuxModuleState = when {
        !spec.sha256Resolved() || spec.sources.isEmpty() ->
            LinuxModuleState.Unavailable(UNPUBLISHED_REASON)
        else -> LinuxModuleState.NotInstalled
    }

    private fun pausedState(spec: LinuxModuleSpec, partial: Long): LinuxModuleState.Paused {
        val total = if (spec.sizeBytes > 0L) spec.sizeBytes else partial
        val percent = if (total > 0L && partial < total) {
            ((partial * 100L) / total).toInt().coerceIn(0, 99)
        } else {
            99
        }
        return LinuxModuleState.Paused(percent, partial, total)
    }

    private fun updateState(id: String, state: LinuxModuleState) {
        synchronized(stateLock) {
            _states.value = _states.value + (id to state)
        }
    }

    private fun targetDir(id: String): File = File(rootfsDir, "var/lib/riolu/" + id)

    private fun partFile(spec: LinuxModuleSpec): File =
        File(File(modulesRoot, spec.id), spec.version + ".tar.gz.part")

    private fun markerFile(id: String): File = File(targetDir(id), MARKER_NAME)

    /** 把网络异常翻成用户能看懂的原因 */
    private fun friendlyNetworkError(error: IOException): String = when (error) {
        is UnknownHostException -> "无法连接下载源，请检查网络"
        is SocketTimeoutException -> "下载超时，请检查网络后重试"
        is ConnectException -> "连接下载源失败，请检查网络后重试"
        is SSLException -> "安全连接失败，请检查系统时间与网络代理"
        else -> "网络中断，请检查网络后重试"
    }

    private class DownloadError(message: String) : Exception(message)

    private class ExtractionError(message: String, cause: Throwable? = null) : Exception(message, cause)

    companion object {
        private const val TAG = "LinuxModule"

        /** 组件安装目录内的标记文件：记录 id、版本、包 SHA-256 与安装时间 */
        const val MARKER_NAME = ".riolu-module.json"

        const val UNPUBLISHED_REASON = "组件产物尚未发布：缺少固定版本 SHA-256 或下载地址"

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }
}
