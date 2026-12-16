package com.riolu.vpn.vpn

import android.content.Context
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** 内核部署状态：缺失 / 已就绪 / 校验损坏 */
enum class KernelStatus { Missing, Ready, Corrupt }

/** 安装阶段：连接服务器 / 传输数据 / 解压校验 */
enum class KernelStage(val label: String) {
    Connecting("正在选择下载线路"),
    Downloading("正在下载"),
    Installing("正在解压并校验"),
}

/** 下载进度：已下载字节、总字节、当前速率（字节/秒）、当前线路名 */
data class KernelProgress(
    val bytes: Long,
    val total: Long,
    val speedBps: Long,
    val source: String = "",
)

/**
 * 内核文件的下载、校验、部署与加载。
 *
 * 内核本体不进安装包，按版本清单下载到应用专属内部目录，
 * 其他应用和文件管理器都无法访问，避免被误删。
 */
object KernelManager {

    private const val TAG = "KernelManager"

    @Volatile
    private var loaded = false

    /** 暂停 / 继续 / 取消共用的闸门；暂停保留半截文件，取消才清理 */
    private val gate = DownloadGate()

    fun kernelDir(context: Context): File = File(context.filesDir, "kernel")

    fun kernelFile(context: Context): File = File(kernelDir(context), KernelManifest.SO_NAME)

    private fun tempFile(context: Context): File = File(kernelDir(context), "pkg.so.gz.tmp")

    private fun stagingFile(context: Context): File = File(kernelDir(context), "libgojni.so.new")

    private fun versionFile(context: Context): File = File(kernelDir(context), "version.json")

    fun isLoaded(): Boolean = loaded

    /** 本机已部署的版本信息；没有记录时按内置版本校验 */
    fun installedPackage(context: Context): KernelPackage? {
        val file = versionFile(context)
        if (!file.exists()) return null
        return runCatching { KernelPackage.fromJson(file.readText()) }.getOrNull()
    }

    fun installedTag(context: Context): String? = installedPackage(context)?.tag

    private fun expectedPackage(context: Context): KernelPackage =
        installedPackage(context) ?: KernelManifest.builtin

    /**
     * 只看文件是否存在且大小正确，不做哈希。
     * 界面刷新用这个，避免在主线程上读几十兆的内核文件。
     */
    fun quickStatus(context: Context): KernelStatus {
        val file = kernelFile(context)
        if (!file.exists() || file.length() == 0L) return KernelStatus.Missing
        return if (file.length() == expectedPackage(context).soSize) {
            KernelStatus.Ready
        } else {
            KernelStatus.Corrupt
        }
    }

    /** 按大小与 SHA-256 双重校验本地内核；会读完整文件，必须在后台线程调用 */
    fun status(context: Context): KernelStatus {
        val quick = quickStatus(context)
        if (quick != KernelStatus.Ready) return quick
        val sha = sha256(kernelFile(context)) ?: return KernelStatus.Corrupt
        return if (sha.equals(expectedPackage(context).soSha256, ignoreCase = true)) {
            KernelStatus.Ready
        } else {
            KernelStatus.Corrupt
        }
    }

    /**
     * 确保内核已部署并加载。未部署或损坏时抛出异常，由上层提示下载，
     * 不会走到内核启动那一步才失败。
     */
    fun ensureLoaded(context: Context) {
        if (loaded) return
        when (status(context)) {
            KernelStatus.Missing -> throw IllegalStateException("内核未安装，请先在「我的」页面下载内核")
            KernelStatus.Corrupt -> throw IllegalStateException("内核校验失败，请重新下载内核")
            KernelStatus.Ready -> Unit
        }
        System.load(kernelFile(context).absolutePath)
        loaded = true
        RioluLogger.i(TAG, "内核已加载：${kernelFile(context).name}")
    }

    /**
     * 下载指定版本的内核并部署到内部目录。
     * 压缩包与解压后的文件各校验一次；中途取消会清理临时文件。
     *
     * 下载走 [ChunkedDownload]：线路抢答式选择，支持分段的线路分块并行取回再拼装，
     * 断线自动换下一条并接着已下载的部分续传，全部线路都失败才报错。
     *
     * 已加载的内核文件无法在进程内替换，更新后需要重启应用才会生效。
     */
    suspend fun install(
        context: Context,
        pkg: KernelPackage,
        onStage: (KernelStage) -> Unit,
        onProgress: (KernelProgress) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        kernelDir(context).mkdirs()
        val tmp = tempFile(context)
        val staging = stagingFile(context)
        val kernel = kernelFile(context)
        gate.reset()
        // 上一次留下的半截文件无法确认是不是同一份内容，每次安装都从头开始
        tmp.delete()

        val result = runCatching {
            RioluLogger.i(TAG, "开始下载内核：${pkg.tag}，压缩包 ${pkg.gzipSize} 字节")
            onStage(KernelStage.Connecting)
            var started = false
            ChunkedDownload.fetch(
                rawUrl = pkg.url,
                target = tmp,
                expectedSize = pkg.gzipSize,
                gate = gate,
                onProgress = { chunk ->
                    if (!started) {
                        started = true
                        onStage(KernelStage.Downloading)
                    }
                    onProgress(
                        KernelProgress(chunk.bytes, chunk.total, chunk.speedBps, chunk.source),
                    )
                },
            )

            if (tmp.length() != pkg.gzipSize) {
                throw IOException("下载不完整：${tmp.length()} / ${pkg.gzipSize} 字节")
            }
            val gzipSha = sha256(tmp) ?: throw IOException("无法校验下载内容")
            if (!gzipSha.equals(pkg.gzipSha256, ignoreCase = true)) {
                throw IOException("下载内容与清单不一致")
            }
            RioluLogger.i(TAG, "内核压缩包校验通过，开始解压安装")
            onStage(KernelStage.Installing)
            GZIPInputStream(FileInputStream(tmp)).use { gz ->
                FileOutputStream(staging).use { out -> gz.copyTo(out) }
            }
            tmp.delete()

            val soSha = sha256(staging)
            if (staging.length() != pkg.soSize || soSha == null ||
                !soSha.equals(pkg.soSha256, ignoreCase = true)
            ) {
                staging.delete()
                throw IOException("内核校验未通过，已清理残留文件")
            }

            if (kernel.exists() && !kernel.delete()) {
                staging.delete()
                throw IOException("无法替换旧内核文件")
            }
            if (!staging.renameTo(kernel)) {
                staging.delete()
                throw IOException("无法部署内核文件")
            }
            versionFile(context).writeText(pkg.toJson())
            // 不改 loaded：进程里若已加载过旧内核，替换文件也不会让新版本生效，
            // 由调用方据此提示重启应用。
            RioluLogger.i(TAG, "内核部署完成：${pkg.tag}，${kernel.length()} 字节")
        }

        result.onFailure {
            runCatching { tmp.delete() }
            runCatching { staging.delete() }
            if (gate.isCancelled) {
                RioluLogger.w(TAG, "内核下载已取消")
            } else {
                RioluLogger.e(TAG, "内核下载或部署失败", it)
            }
        }
        result
    }

    /** 暂停：保留连接与已下载的部分，等用户点继续 */
    fun pauseDownload() = gate.pause()

    /** 继续：从断点接着读 */
    fun resumeDownload() = gate.resume()

    /** 取消正在进行的下载：断开连接并清掉半截文件 */
    fun cancelDownload() {
        gate.cancel()
    }

    private fun sha256(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
