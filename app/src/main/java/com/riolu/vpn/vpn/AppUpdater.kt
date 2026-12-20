package com.riolu.vpn.vpn

import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * 应用版本检查。
 *
 * 先读发布页的订阅流（atom）拿最新版本号，再读这个版本附带的清单取说明与安装包信息；
 * 清单缺失或不完整一律拒绝更新，不按版本号拼安装包地址。
 *
 * 两个地址都在 github.com 域名下，直连不通时可以整段交给镜像代理，
 * 不依赖接口调用配额。
 * 清单原文与旁路签名（<清单 URL>.sig）同线路下载，内置公钥验签通过才解析。
 */
object AppUpdater {

    private const val TAG = "AppUpdater"

    private const val ATOM = "https://github.com/Lisir2002/VPN/releases.atom"

    private fun manifestUrl(tag: String) =
        "https://github.com/Lisir2002/VPN/releases/download/$tag/version.json"

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        // 只允许 https 内部跳转，禁止被重定向降级到明文
        .followSslRedirects(false)
        .build()

    /** 全部版本，按版本号从新到旧；失败时给出能看懂的原因 */
    suspend fun releases(): Result<List<AppRelease>> = withContext(Dispatchers.IO) {
        val entries = runCatching { fetchAtom() }.getOrElse { error ->
            RioluLogger.w(TAG, "读取发布页失败：${error.message}")
            return@withContext Result.failure(
                IOException(error.message ?: "连不上发布页，请稍后重试"),
            )
        }
            // 内核、字体与 Linux 环境包也挂在发布页，它们不是应用版本，要从版本列表里剔掉
            .filterNot { !isAppReleaseTag(it.first) }
        if (entries.isEmpty()) {
            return@withContext Result.failure(IOException("发布页上还没有安装包"))
        }

        // 逐个版本取清单，选里面版本最高的那份：
        // 刚发的版本清单可能还在上传，旧清单里也就没有这个版本，不能只看第一份
        var best: List<AppRelease>? = null
        for ((tag, _) in entries.take(6)) {
            val parsed = runCatching { fetchManifest(tag) }
                .onFailure { error -> RioluLogger.w(TAG, "版本清单不可用：${tag}，${error.message}") }
                .getOrNull() ?: continue
            val head = parsed.first().version
            val known = best?.first()?.version
            if (known == null || AppRelease.compareVersions(head, known) > 0) best = parsed
            if (AppRelease.compareVersions(head, entries.first().first) >= 0) break
        }
        best?.let {
            RioluLogger.i(TAG, "清单可用：${it.size} 个版本，最新 ${it.first().tag}")
            return@withContext Result.success(it)
        }

        // 清单缺失时不伪造可安装版本：缺摘要的安装包会被下载校验直接拒绝，
        // 这里直接报「清单不完整，已拒绝更新」，不让用户走到必然失败的下载流程
        RioluLogger.w(TAG, "清单不可用，拒绝更新")
        Result.failure(IOException("清单不完整，已拒绝更新"))
    }

    /** 比当前版本新的第一个版本；没有则返回 null */
    fun findNewer(list: List<AppRelease>, currentVersion: String): AppRelease? = list
        .firstOrNull { AppRelease.compareVersions(it.version, currentVersion) > 0 }

    /** 发布页订阅流：版本号与发布时间 */
    private suspend fun fetchAtom(): List<Pair<String, Long>> {
        var failure: Throwable = IOException("无法连接发布页")
        for (source in GithubMirror.ordered(KernelManifest.candidates(ATOM))) {
            val result = runCatching {
                val xml = download(source, "发布页").toString(Charsets.UTF_8)
                // 前缀代理可能把订阅流重定向到别的页面并回 200 的 HTML，
                // 不校验就拿去解析会得到 0 条版本，看起来像发布页没有安装包
                if (!isAtomFeed(xml)) throw IOException("线路返回的不是发布页订阅流")
                parseAtom(xml)
            }
            result.onSuccess { return it }
            failure = result.exceptionOrNull() ?: failure
            RioluLogger.w(TAG, "线路失败：${GithubMirror.label(source)}，${failure.message}")
        }
        throw IOException(failure.message ?: "连不上发布页，请稍后重试")
    }

    /** 发布页里只有应用版本参与更新检查，资源包标签直接跳过 */
    internal fun isAppReleaseTag(tag: String): Boolean =
        !tag.contains("-kernel") && !tag.contains("-fonts") && !tag.startsWith("rootfs-") &&
            !tag.startsWith("ocr-")

    /** 订阅流必须成对出现 feed 标签；广告页、错误页这类 HTML 不算订阅流 */
    internal fun isAtomFeed(xml: String): Boolean =
        xml.contains("<feed") && xml.contains("</feed>")

    /** 把订阅流拆成版本号与发布时间，按出现顺序返回 */
    internal fun parseAtom(xml: String): List<Pair<String, Long>> {
        val blocks = Regex("""<entry>(.*?)</entry>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml)
            .map { it.groupValues[1] }
            .toList()
        val tagRegex = Regex("""releases/tag/([^"]+)""")
        val updatedRegex = Regex("""<updated>([^<]+)</updated>""")
        return blocks.mapNotNull { block ->
            val tag = tagRegex.find(block)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            if (tag == null) null else tag to parseTime(
                updatedRegex.find(block)?.groupValues?.get(1).orEmpty(),
            )
        }
    }

    private suspend fun fetchManifest(tag: String): List<AppRelease> {
        val body = getVerified(manifestUrl(tag))
        val list = AppRelease.parseManifest(body)
        if (list.isEmpty()) throw IOException("清单里没有版本")
        return list
    }

    /**
     * 同线路下载清单原文与旁路签名（<URL>.sig），验签通过才返回原文。
     * 验签不过视为该线路内容不可信，换下一条；全部线路失败则抛出最后的原因。
     */
    private suspend fun getVerified(url: String): String {
        var failure: Throwable = IOException("无法连接发布页")
        for (source in GithubMirror.ordered(KernelManifest.candidates(url))) {
            val result = runCatching {
                val raw = download(source, "版本清单")
                val sigText = download("$source.sig", "版本清单签名").toString(Charsets.UTF_8)
                if (!ManifestVerifier.verify(raw, sigText)) {
                    RioluLogger.w(TAG, "版本清单验签失败，拒绝使用：${GithubMirror.label(source)}")
                    throw IOException("版本清单验签失败，已拒绝使用")
                }
                String(raw, Charsets.UTF_8)
            }
            result.onSuccess { return it }
            failure = result.exceptionOrNull() ?: failure
            RioluLogger.w(TAG, "线路失败：${GithubMirror.label(source)}，${failure.message}")
        }
        throw IOException(failure.message ?: "连不上发布页，请稍后重试")
    }

    /** 下载原始字节；HTTP 非 2xx 或空响应都算失败 */
    private fun download(url: String, label: String): ByteArray {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "RioluVPN-Updater")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("${label}返回 HTTP ${response.code}")
            return response.body?.bytes() ?: throw IOException("${label}为空")
        }
    }

    private fun parseTime(raw: String): Long = runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.parse(raw)?.time ?: 0L
    }.getOrDefault(0L)
}
