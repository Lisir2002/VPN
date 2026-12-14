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
 * 清单读不到时按版本号拼出安装包地址，至少保证能更新。
 *
 * 两个地址都在 github.com 域名下，直连不通时可以整段交给镜像代理，
 * 不依赖接口调用配额。
 */
object AppUpdater {

    private const val TAG = "AppUpdater"

    private const val ATOM = "https://github.com/Lisir2002/VPN/releases.atom"

    private fun manifestUrl(tag: String) =
        "https://github.com/Lisir2002/VPN/releases/download/$tag/version.json"

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    /** 全部版本，按版本号从新到旧；失败时给出能看懂的原因 */
    suspend fun releases(): Result<List<AppRelease>> = withContext(Dispatchers.IO) {
        val entries = runCatching { fetchAtom() }.getOrElse { error ->
            RioluLogger.w(TAG, "读取发布页失败：${error.message}")
            return@withContext Result.failure(
                IOException(error.message ?: "连不上发布页，请稍后重试"),
            )
        }
            // 内核与字体资源包也挂在发布页，它们不是应用版本，要从版本列表里剔掉
            .filterNot { it.first.contains("-kernel") || it.first.contains("-fonts") }
        if (entries.isEmpty()) {
            return@withContext Result.failure(IOException("发布页上还没有安装包"))
        }

        // 逐个版本取清单，选里面版本最高的那份：
        // 刚发的版本清单可能还在上传，旧清单里也就没有这个版本，不能只看第一份
        var best: List<AppRelease>? = null
        for ((tag, _) in entries.take(6)) {
            val parsed = runCatching { fetchManifest(tag) }.getOrNull() ?: continue
            val head = parsed.first().version
            val known = best?.first()?.version
            if (known == null || AppRelease.compareVersions(head, known) > 0) best = parsed
            if (AppRelease.compareVersions(head, entries.first().first) >= 0) break
        }
        best?.let {
            RioluLogger.i(TAG, "清单可用：${it.size} 个版本，最新 ${it.first().tag}")
            return@withContext Result.success(it)
        }

        // 清单缺失时只给版本号：能提示有新版本，说明为空
        RioluLogger.w(TAG, "清单不可用，按发布页版本号兜底")
        Result.success(
            entries.map { (tag, updatedAt) ->
                AppRelease(
                    tag = tag,
                    name = tag,
                    body = "",
                    publishedAt = updatedAt,
                    prerelease = tag.contains("-rc"),
                    apkUrl = "https://github.com/Lisir2002/VPN/releases/download/$tag/app-release.apk",
                    apkSize = 0L,
                    apkDigest = null,
                )
            }.sortedWith { a, b -> AppRelease.compareVersions(b.version, a.version) },
        )
    }

    /** 比当前版本新的第一个版本；没有则返回 null */
    fun findNewer(list: List<AppRelease>, currentVersion: String): AppRelease? = list
        .firstOrNull { AppRelease.compareVersions(it.version, currentVersion) > 0 }

    /** 发布页订阅流：版本号与发布时间 */
    private suspend fun fetchAtom(): List<Pair<String, Long>> {
        val xml = get(ATOM)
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
        val body = get(manifestUrl(tag))
        val list = AppRelease.parseManifest(body)
        if (list.isEmpty()) throw IOException("清单里没有版本")
        return list
    }

    /** 逐条线路取文本，全部失败时抛出最后一条的原因 */
    private suspend fun get(url: String): String {
        var failure: Throwable = IOException("无法连接发布页")
        for (source in GithubMirror.ordered(KernelManifest.candidates(url))) {
            val result = runCatching {
                val request = Request.Builder()
                    .url(source)
                    .header("User-Agent", "RioluVPN-Updater")
                    .get()
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("发布页返回 HTTP ${response.code}")
                    response.body?.string().orEmpty()
                }
            }
            result.onSuccess { return it }
            failure = result.exceptionOrNull() ?: failure
            RioluLogger.w(TAG, "线路失败：${GithubMirror.label(source)}，${failure.message}")
        }
        throw IOException(failure.message ?: "连不上发布页，请稍后重试")
    }

    private fun parseTime(raw: String): Long = runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.parse(raw)?.time ?: 0L
    }.getOrDefault(0L)
}
