package com.riolu.vpn.vpn

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest

/** 安装包下载进度：已下载、总量、速率、线路名 */
data class AppDownloadProgress(
    val bytes: Long,
    val total: Long,
    val speedBps: Long,
    val source: String,
)

/**
 * 应用安装包的下载与安装。
 *
 * 下载走 [ChunkedDownload]：分块并行、断线换线续传；安装包放在缓存目录的 updates 下，
 * 按版本号命名，下载好但还没安装时保留到下次进来直接安装，
 * 安装完成后由下次启动或下次检查更新时的清理逻辑删掉，不留垃圾。
 * 摘要缺失或非法一律拒绝安装（fail-closed），有有效摘要时按摘要核对。
 */
object AppDownloader {

    private const val TAG = "AppDownloader"

    /** 版本号只允许安全字符，避免清单里的 tag 被用来拼出越界路径 */
    private val VERSION_PATTERN = Regex("""^[0-9A-Za-z._-]+$""")

    /** 暂停 / 继续 / 取消共用的闸门；暂停保留半截文件，取消才删除 */
    private val gate = DownloadGate()

    fun apkFile(context: Context, release: AppRelease): File =
        File(File(context.cacheDir, "updates"), "riolu-${release.version}.apk")

    suspend fun download(
        context: Context,
        release: AppRelease,
        onProgress: (AppDownloadProgress) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        gate.reset()
        if (!VERSION_PATTERN.matches(release.version)) {
            return@withContext Result.failure(IOException("清单版本号格式非法，已拒绝下载"))
        }
        File(context.cacheDir, "updates").mkdirs()
        val target = apkFile(context, release)
        // 上次已经下好并校验通过的包直接复用，不用再下一遍
        val existing = downloadedApk(context, release)
        if (existing != null) {
            RioluLogger.i(TAG, "沿用已下载的安装包：${existing.name}")
            remember(context, release)
            onProgress(AppDownloadProgress(existing.length(), existing.length(), 0L, ""))
            return@withContext Result.success(existing)
        }

        val result = runCatching {
            ChunkedDownload.fetch(
                rawUrl = release.apkUrl,
                target = target,
                expectedSize = release.apkSize,
                gate = gate,
                onProgress = { progress ->
                    onProgress(
                        AppDownloadProgress(
                            bytes = progress.bytes,
                            total = progress.total,
                            speedBps = progress.speedBps,
                            source = progress.source,
                        ),
                    )
                },
            )
            verify(target, release)
            remember(context, release)
            target
        }

        result.onFailure {
            runCatching { target.delete() }
            if (gate.isCancelled) {
                RioluLogger.w(TAG, "安装包下载已取消")
            } else {
                RioluLogger.e(TAG, "安装包下载失败", it)
            }
        }
        result
    }

    /**
     * 找已经下载好的安装包：文件完整且摘要对得上才可用。
     * 完整但校验不过的删掉重下；没下完的半截文件留着续传，不算已下载。
     */
    fun downloadedApk(context: Context, release: AppRelease): File? {
        if (!VERSION_PATTERN.matches(release.version)) return null
        val file = apkFile(context, release)
        if (!file.isFile || file.length() == 0L) return null
        if (release.apkSize > 0L && file.length() != release.apkSize) {
            if (file.length() > release.apkSize) runCatching { file.delete() }
            return null
        }
        return runCatching {
            verify(file, release)
            file
        }.getOrElse {
            RioluLogger.w(TAG, "本地安装包校验未通过，已丢弃：${file.name}（${it.message}）")
            runCatching { file.delete() }
            null
        }
    }

    /** 记下安装包对应的版本信息，下次启动不用联网也能找回它 */
    fun remember(context: Context, release: AppRelease) {
        if (!VERSION_PATTERN.matches(release.version)) return
        val apk = apkFile(context, release)
        runCatching { File(apk.parentFile, "${apk.name}.json").writeText(release.toJson()) }
    }

    /**
     * 找回上次已经下好但还没安装的版本：版本信息与安装包都在、摘要也对得上才算数。
     * 已经不比当前版本新的、或校验不过的，顺手把残留删掉。
     */
    fun pendingRelease(context: Context, currentVersion: String): AppRelease? {
        val dir = File(context.cacheDir, "updates")
        val names = dir.list()?.toList() ?: return null
        val candidates = names
            .filter { it.startsWith("riolu-") && it.endsWith(".apk.json") }
            .mapNotNull { name ->
                runCatching { AppRelease.fromJson(File(dir, name).readText()) }.getOrNull()
            }
            .filter { AppRelease.compareVersions(it.version, currentVersion) > 0 }
            .sortedWith { a, b -> AppRelease.compareVersions(b.version, a.version) }
        for (release in candidates) {
            if (downloadedApk(context, release) != null) return release
            // 安装包没了或校验不过：对应的版本信息也是垃圾
            runCatching { File(dir, "${apkFile(context, release).name}.json").delete() }
        }
        return null
    }

    /**
     * 清理更新目录：只留下指定版本的安装包与它的版本信息（含正在写的分块片段），
     * 其余是旧版本、残留片段或半截文件。不传版本号表示全部清掉，用在已是最新、或安装完成后收尾。
     */
    fun cleanup(context: Context, keepVersion: String? = null) {
        val dir = File(context.cacheDir, "updates")
        val names = dir.list()?.toList() ?: return
        staleNames(names, keepVersion).forEach { name ->
            runCatching { File(dir, name).delete() }
        }
    }

    /**
     * 启动时清理：不比当前版本新的安装包说明已经装过了，残留片段也没有下载在跑，
     * 一并删掉；比当前版本新的包可能在等安装，留着。
     */
    fun cleanupInstalled(context: Context, currentVersion: String) {
        val dir = File(context.cacheDir, "updates")
        val names = dir.list()?.toList() ?: return
        installedNames(names, currentVersion).forEach { name ->
            runCatching { File(dir, name).delete() }
        }
    }

    /** 清理名单：只保留指定版本的安装包、版本信息与分块片段 */
    internal fun staleNames(names: List<String>, keepVersion: String?): List<String> {
        val keep = keepVersion?.takeIf { VERSION_PATTERN.matches(it) }?.let { "riolu-$it.apk" }
        return names.filter { name ->
            val sameVersion = keep != null && (
                name == keep ||
                    name == "$keep.json" ||
                    name.startsWith("$keep.part")
                )
            !sameVersion
        }
    }

    /** 启动清理名单：不比当前版本新的安装包与版本信息，以及所有非安装包文件 */
    internal fun installedNames(names: List<String>, currentVersion: String): List<String> =
        names.filter { name ->
            // 安装包与它的版本信息共用同一个版本号：后者名字是 .apk.json
            val apkName = name.removeSuffix(".json")
            val isPackage = apkName.startsWith("riolu-") && apkName.endsWith(".apk")
            if (!isPackage) {
                // 分块片段与临时文件：启动时没有下载在跑，都是垃圾
                true
            } else {
                val version = apkName.removePrefix("riolu-").removeSuffix(".apk")
                AppRelease.compareVersions(version, currentVersion) <= 0
            }
        }

    /** 暂停：保留连接与已下载的部分，等用户点继续 */
    fun pause() = gate.pause()

    /** 继续：从断点接着读 */
    fun resume() = gate.resume()

    /**
     * 长度与摘要双重核对，fail-closed：
     * 摘要缺失或非法（非 64 位 hex）一律拒绝安装，不再静默放行；
     * 有有效摘要时按摘要校验，长度有效时比长度。
     */
    internal fun verify(file: File, release: AppRelease) {
        if (release.apkSize > 0 && file.length() != release.apkSize) {
            throw IOException("下载不完整：${file.length()} / ${release.apkSize} 字节")
        }
        val expected = release.apkDigest
            ?.removePrefix("sha256:")
            ?.trim()
            ?.lowercase()
            ?: throw IOException("清单缺少安装包摘要，已拒绝安装")
        if (expected.length != 64 || !expected.all { it in '0'..'9' || it in 'a'..'f' }) {
            throw IOException("安装包摘要格式非法，已拒绝安装")
        }
        // apkSize <= 0 时没有长度可比，此时仍必须通过摘要校验才能安装
        val actual = sha256(file) ?: throw IOException("无法校验安装包")
        if (actual != expected) throw IOException("安装包与发布页记录不一致")
    }

    /** 交给系统安装器；签名与已装版本不一致时由系统提示 */
    fun install(context: Context, file: File): Result<Unit> = runCatching {
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
        RioluLogger.i(TAG, "已交给系统安装：${file.name}")
    }

    fun cancel() = gate.cancel()

    private fun sha256(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
