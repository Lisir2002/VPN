package com.riolu.vpn.vpn

import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * GitHub 线路选择。
 *
 * 直连 GitHub 在部分网络下会长时间连不上，这里把直连地址和几个公共前缀代理放在一起探测，
 * 挑最先应答的一条；下载中途断线时再换下一条，并接着已下载的部分续传。
 *
 * 代理站是社区公共设施，可用性会变，所以下载内容一律按清单里的校验值核对，
 * 线路只影响快慢，不影响可信度。
 */
object GithubMirror {

    private const val TAG = "GithubMirror"

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    /**
     * 并行探测全部线路，按候选顺序返回第一个能应答的地址。
     * 探测只取一个字节，拿到应答就断开，不会真的开始下载。
     */
    suspend fun pick(candidates: List<String>): String? = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope null
        val probes = candidates.map { url ->
            async(Dispatchers.IO) { url to reachable(url) }
        }
        val results = probes.awaitAll()
        val hit = results.firstOrNull { it.second }?.first
        if (hit == null) {
            RioluLogger.w(TAG, "全部线路无应答：${candidates.size} 条")
        } else {
            val index = candidates.indexOf(hit) + 1
            RioluLogger.i(TAG, "选用线路 $index/${candidates.size}：${label(hit)}")
        }
        hit
    }

    /**
     * 把探测到的可用线路排到最前，其余保持原顺序。
     * 一条都没探测通时仍按原顺序逐条试，探测结果只影响先后。
     */
    suspend fun ordered(candidates: List<String>): List<String> {
        val best = pick(candidates)
        return if (best == null) candidates else listOf(best) + candidates.filter { it != best }
    }

    /** 线路名，用于界面展示与日志 */
    fun label(url: String): String {
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return url
        return if (host == "github.com" || host == "raw.githubusercontent.com") {
            "GitHub 直连"
        } else {
            host
        }
    }

    private fun reachable(url: String): Boolean = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-0")
            .get()
            .build()
        probeClient.newCall(request).execute().use { response ->
            response.isSuccessful
        }
    }.getOrDefault(false)
}
