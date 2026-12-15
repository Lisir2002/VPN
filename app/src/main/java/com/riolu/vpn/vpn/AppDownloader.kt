package com.riolu.vpn.vpn

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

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
 * 与内核同一套线路策略：先探测、挑最先应答的一条，中途断线换线续传；
 * 摘要缺失或非法一律拒绝安装（fail-closed），有有效摘要时按摘要核对。
 * 安装包放在缓存目录，系统安装器读完后由系统回收。
 */
object AppDownloader {

    private const val TAG = "AppDownloader"

    /** 版本号只允许安全字符，避免清单里的 tag 被用来拼出越界路径 */
    private val VERSION_PATTERN = Regex("""^[0-9A-Za-z._-]+$""")

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var call: Call? = null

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
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // 每次新下载从头开始，避免拿上一次留下的半截文件
        val target = apkFile(context, release).apply { if (exists()) delete() }

        val result = runCatching {
            val sources = GithubMirror.ordered(KernelManifest.candidates(release.apkUrl))
            var lastError: Throwable = IOException("没有可用的下载线路")
            for (url in sources) {
                val attempt = runCatching { fetch(url, target, release, onProgress) }
                if (attempt.isSuccess) {
                    verify(target, release)
                    return@runCatching target
                }
                lastError = attempt.exceptionOrNull() ?: IOException("下载中断")
                if (gate.isCancelled) throw lastError
                RioluLogger.w(TAG, "线路失败：${GithubMirror.label(url)}，${lastError.message}")
            }
            throw IOException("已试过 ${sources.size} 条线路都没成功，请换网络或稍后重试")
        }

        call = null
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

    /** 暂停：保留连接与已下载的部分，等用户点继续 */
    fun pause() = gate.pause()

    /** 继续：从断点接着读 */
    fun resume() = gate.resume()

    /** 从一条线路取安装包；已有的部分能续传就续传 */
    private fun fetch(
        url: String,
        target: File,
        release: AppRelease,
        onProgress: (AppDownloadProgress) -> Unit,
    ) {
        gate.awaitResume()
        val resumeFrom = if (target.exists()) target.length() else 0L
        val builder = Request.Builder().url(url).get()
        if (resumeFrom > 0) builder.header("Range", "bytes=$resumeFrom-")
        val current = client.newCall(builder.build())
        call = current
        current.execute().use { response ->
            if (!response.isSuccessful) throw IOException("服务器返回 HTTP ${response.code}")
            val body = response.body ?: throw IOException("服务器没有返回内容")
            // 代理可能忽略续传请求：只要不是 206 就从头重写，避免把两段内容拼在一起
            val append = resumeFrom > 0 && response.code == 206
            val start = if (append) resumeFrom else 0L
            val declared = body.contentLength()
            val total = if (declared > 0) start + declared else release.apkSize
            val source = GithubMirror.label(url)

            var bytes = start
            var lastTick = System.currentTimeMillis()
            var lastBytes = start
            FileOutputStream(target, append).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        bytes += n
                        // 暂停时在这里等，继续后从下一块接着读
                        gate.awaitResume()
                        val now = System.currentTimeMillis()
                        if (now - lastTick >= 200L) {
                            val speed = (bytes - lastBytes) * 1000 / (now - lastTick).coerceAtLeast(1)
                            onProgress(AppDownloadProgress(bytes, total, speed, source))
                            lastTick = now
                            lastBytes = bytes
                        }
                    }
                }
            }
            onProgress(AppDownloadProgress(bytes, total, 0, source))
        }
    }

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

    fun cancel() {
        gate.cancel()
        call?.runCatching { cancel() }
        call = null
    }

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
