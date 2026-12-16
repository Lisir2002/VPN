package com.riolu.vpn.vpn

import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * GitHub 线路选择。
 *
 * 直连 GitHub 在部分网络下会长时间连不上，这里把直连地址和几个公共前缀代理放在一起探测。
 * 探测是抢答式的：哪条线路先应答就选哪条，其余线路再等一小会儿收集起来当备选，
 * 不再等最慢的那条超时；同一份进程里探测结论按主机名记几分钟，
 * 检查版本、下载清单和下载文件可以共用，不必每次都把所有线路重新探一遍。
 *
 * 探测只取一个字节（Range: bytes=0-0），顺便记下线路是否支持分段与文件总大小，
 * 支持分段的线路才能参与分块并行下载。返回 HTML 的代理停放页、错误页直接判为不可用，
 * 不把网页当成文件内容。
 *
 * 代理站是社区公共设施，可用性会变，所以下载内容一律按清单里的校验值核对，
 * 线路只影响快慢，不影响可信度。
 */
object GithubMirror {

    private const val TAG = "GithubMirror"

    /** 可用线路的排序缓存有效期：过期后重新探测，换条线路说不定更快 */
    private const val OK_TTL_MS = 5 * 60 * 1000L

    /** 不可用线路的缓存有效期短一些：网络刚恢复时不用等满五分钟 */
    private const val FAIL_TTL_MS = 45 * 1000L

    /** 全部线路都无应答时最多等这么久 */
    private const val PROBE_DEADLINE_MS = 4_000L

    /** 手头已有可用线路时，再探新线路最多等这么久 */
    private const val SHORT_DEADLINE_MS = 1_500L

    /** 拿到第一条可用线路后，再多等这么久把其它应答快的线路也收进来 */
    private const val RACE_GRACE_MS = 400L

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        // 只允许 https 内部跳转，禁止被重定向降级到明文
        .followSslRedirects(false)
        .build()

    /** 一条线路的探测结果 */
    data class Route(
        val url: String,
        val latencyMs: Long,
        /** 是否支持按字节分段（探测请求返回 206），支持才能分块并行 */
        val rangeOk: Boolean,
        /** 探测时读到的文件总大小，未知为 0 */
        val totalSize: Long,
    )

    /** 按主机名记下的探测结论：换一个文件，这批线路的快慢排序一样适用 */
    private class Cached(
        val ok: Boolean,
        val latencyMs: Long,
        val rangeOk: Boolean,
        val at: Long,
    )

    private val cache = ConcurrentHashMap<String, Cached>()

    /**
     * 按延迟从快到慢给出可用线路，只包含探测通的线路。
     *
     * 没有可用的缓存就并行探测未命中缓存的线路；探测结论按主机名缓存，
     * 返回的每一条都带是否支持分段，供分块下载挑选线路。
     */
    suspend fun routes(candidates: List<String>): List<Route> = coroutineScope {
        if (candidates.isEmpty()) return@coroutineScope emptyList()
        val now = System.currentTimeMillis()
        // 同一个主机只探一次：多条清单地址会共用同一批镜像主机
        val pending = candidates
            .filter { url -> !isFresh(cache[keyOf(url)], now) }
            .distinctBy { url -> keyOf(url) }
        val cachedGood = candidates.any { url ->
            val entry = cache[keyOf(url)]
            entry != null && entry.ok && now - entry.at <= OK_TTL_MS
        }
        if (pending.isNotEmpty()) {
            val deadline = if (cachedGood) SHORT_DEADLINE_MS else PROBE_DEADLINE_MS
            probeAll(pending, deadline)
        }
        val after = System.currentTimeMillis()
        val result = candidates.mapNotNull { url ->
            val entry = cache[keyOf(url)] ?: return@mapNotNull null
            if (!entry.ok || after - entry.at > OK_TTL_MS) return@mapNotNull null
            Route(url, entry.latencyMs, entry.rangeOk, 0L)
        }.sortedBy { it.latencyMs }
        if (pending.isNotEmpty()) {
            val first = result.firstOrNull()?.let { label(it.url) } ?: "无"
            RioluLogger.i(TAG, "线路探测完成：${result.size}/${candidates.size} 条可用，首选 $first")
        }
        result
    }

    /**
     * 把可用的线路按快到慢排到最前，探测没通的线路保持原顺序跟在后面。
     * 一条都没探测通时仍按原顺序逐条试，探测结果只影响先后。
     */
    suspend fun ordered(candidates: List<String>): List<String> {
        val ranked = routes(candidates)
        if (ranked.isEmpty()) {
            RioluLogger.w(TAG, "全部线路无应答：${candidates.size} 条")
            return candidates
        }
        val head = ranked.map { it.url }
        val rest = candidates.filter { url -> head.none { it == url } }
        RioluLogger.i(
            TAG,
            "选线完成：${head.size}/${candidates.size} 条可用，首选 ${label(head.first())}",
        )
        return head + rest
    }

    /** 清掉探测缓存：整轮下载全部线路都失败时调用，下次重新探测 */
    fun invalidate() {
        cache.clear()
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

    /** 从 Content-Range 响应头里读出文件总大小，例如 `bytes 0-0/32055394` */
    internal fun parseTotal(header: String?): Long {
        val raw = header?.substringAfterLast('/')?.trim() ?: return 0L
        if (raw.isEmpty() || raw == "*") return 0L
        return raw.toLongOrNull()?.takeIf { it > 0L } ?: 0L
    }

    /** 同一主机共用一份探测结论：代理前缀不同，主机名就不同 */
    private fun keyOf(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull() ?: url

    private fun isFresh(entry: Cached?, now: Long): Boolean {
        if (entry == null) return false
        val ttl = if (entry.ok) OK_TTL_MS else FAIL_TTL_MS
        return now - entry.at <= ttl
    }

    /**
     * 并行探测，抢到第一条可用线路后再短暂收集其它可用线路，按延迟排好返回。
     * 没抢到的线路直接断开连接，不陪慢线路耗到超时。
     */
    private suspend fun probeAll(candidates: List<String>, deadlineMs: Long): List<Route> =
        coroutineScope {
            if (candidates.isEmpty()) return@coroutineScope emptyList()
            val calls = CopyOnWriteArrayList<Call>()
            val channel = Channel<Route>(Channel.UNLIMITED)
            val finished = AtomicInteger(0)
            val stopped = AtomicBoolean(false)
            val jobs = candidates.map { url ->
                launch(Dispatchers.IO) {
                    try {
                        val route = probe(url, calls)
                        when {
                            route != null -> {
                                cache[keyOf(url)] = Cached(
                                    ok = true,
                                    latencyMs = route.latencyMs,
                                    rangeOk = route.rangeOk,
                                    at = System.currentTimeMillis(),
                                )
                                channel.trySend(route)
                            }
                            // 被我们主动放弃的探测不算线路故障，不写进缓存
                            stopped.get() -> Unit
                            else -> cache[keyOf(url)] = Cached(
                                ok = false,
                                latencyMs = 0L,
                                rangeOk = false,
                                at = System.currentTimeMillis(),
                            )
                        }
                    } finally {
                        if (finished.incrementAndGet() >= candidates.size) channel.close()
                    }
                }
            }

            val good = mutableListOf<Route>()
            val deadline = System.currentTimeMillis() + deadlineMs
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0L) break
                val wait = if (good.isEmpty()) left else minOf(left, RACE_GRACE_MS)
                val received = try {
                    withTimeoutOrNull(wait) { channel.receive() }
                } catch (error: ClosedReceiveChannelException) {
                    null
                }
                val route = received ?: break
                good.add(route)
                if (good.size >= candidates.size) break
            }

            // 还在路上的探测不用等了：断开连接并取消协程，阻塞中的 execute 立刻返回
            stopped.set(true)
            calls.toList().forEach { call -> runCatching { call.cancel() } }
            jobs.forEach { it.cancel() }
            good.sortedBy { it.latencyMs }
        }

    /** 探一条线路：只要一个字节，顺手记下是否支持分段与文件总大小 */
    private fun probe(url: String, calls: MutableList<Call>): Route? {
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-0")
            .get()
            .build()
        val call = probeClient.newCall(request)
        calls.add(call)
        val started = System.currentTimeMillis()
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    RioluLogger.w(TAG, "线路探测失败：${label(url)}，HTTP ${response.code}")
                    return null
                }
                // 代理站的停放页、错误页也是 200，但内容是 HTML；要下载的文件不会是 HTML
                val type = response.header("Content-Type").orEmpty().lowercase()
                if (type.contains("text/html")) {
                    RioluLogger.w(TAG, "线路探测失败：${label(url)}，返回的是网页内容")
                    return null
                }
                val rangeOk = response.code == 206
                var total = 0L
                if (rangeOk) total = parseTotal(response.header("Content-Range"))
                if (total <= 0L) total = response.body?.contentLength() ?: 0L
                if (total < 0L) total = 0L
                return Route(
                    url = url,
                    latencyMs = (System.currentTimeMillis() - started).coerceAtLeast(1L),
                    rangeOk = rangeOk,
                    totalSize = total,
                )
            }
        } catch (error: Throwable) {
            if (error.message?.contains("canceled", ignoreCase = true) != true) {
                RioluLogger.w(
                    TAG,
                    "线路探测失败：${label(url)}，${error.message ?: error.javaClass.simpleName}",
                )
            }
            return null
        } finally {
            calls.remove(call)
        }
    }
}
