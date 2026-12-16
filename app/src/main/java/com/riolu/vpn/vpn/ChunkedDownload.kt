package com.riolu.vpn.vpn

import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 大文件下载：支持按字节分块并行取回再拼装，也能断点续传、断线换线。
 *
 * 线路由 [GithubMirror] 选出。支持分段（返回 206）且知道文件大小的线路会把剩余内容拆成
 * 几块同时下，速度不再卡在单条连接上；分块不可用时自动退回单连接整文件下载。
 * 每块各自重试，一块断线只补这一块剩下的字节，不重下整文件。
 * 下载内容最终由调用方按清单里的长度与摘要核对，线路只影响快慢，不影响可信度。
 */
object ChunkedDownload {

    private const val TAG = "ChunkedDownload"

    /** 小于这个体积不值得拆块：拆块与拼装的开销不比单连接省时间 */
    private const val MIN_CHUNK_SIZE = 1L * 1024 * 1024

    /** 单个文件最多同时用几条连接取块 */
    private const val MAX_CONNECTIONS = 4

    /** 每次读写的缓冲区大小 */
    private const val BUFFER_SIZE = 64 * 1024

    /** 进度上报间隔 */
    private const val REPORT_INTERVAL_MS = 200L

    private const val USER_AGENT = "RioluVPN"

    /** 下载进度：已下载字节、总字节、当前速率（字节/秒）、当前线路名 */
    data class Progress(
        val bytes: Long,
        val total: Long,
        val speedBps: Long,
        val source: String,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        // 只允许 https 内部跳转，禁止被重定向降级到明文
        .followSslRedirects(false)
        .build()

    /** 一个分块：起止字节（都包含）与它落盘的片段文件 */
    private class Part(
        val start: Long,
        val end: Long,
        val file: File,
    ) {
        val length: Long get() = end - start + 1
    }

    /**
     * 把 [rawUrl] 取回到 [target]。
     *
     * [expectedSize] 是清单里记录的文件大小，已知时用来决定是否拆块并核对最终长度；
     * [gate] 负责暂停、继续与取消；[onProgress] 按间隔回报进度。
     */
    suspend fun fetch(
        rawUrl: String,
        target: File,
        expectedSize: Long,
        gate: DownloadGate,
        candidates: List<String> = KernelManifest.candidates(rawUrl),
        onProgress: (Progress) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        // 目标文件已经完整：直接当作下完，交给调用方校验
        if (expectedSize > 0L && target.isFile && target.length() == expectedSize) {
            onProgress(Progress(expectedSize, expectedSize, 0L, ""))
            return@withContext
        }
        RioluLogger.i(
            TAG,
            "开始下载：${target.name}，期望 $expectedSize 字节，候选线路 ${candidates.size} 条",
        )

        val routes = GithubMirror.routes(candidates)
        val sources = if (routes.isEmpty()) {
            candidates
        } else {
            routes.map { it.url } + candidates.filter { url -> routes.none { it.url == url } }
        }
        val total = if (expectedSize > 0L) {
            expectedSize
        } else {
            routes.firstOrNull { it.totalSize > 0L }?.totalSize ?: 0L
        }

        // 有支持分段的线路、知道总大小、文件大到值得拆：先试分块并行
        val chunkRoutes = routes.filter { it.rangeOk }
        if (chunkRoutes.isNotEmpty() && total > 0L && connectionsFor(total) > 1) {
            val failure = runCatching {
                fetchChunked(target, total, chunkRoutes, gate, onProgress)
            }.exceptionOrNull()
            if (failure == null) {
                RioluLogger.i(TAG, "分块下载完成：${target.name}，${target.length()} 字节")
                onProgress(
                    Progress(
                        bytes = target.length(),
                        total = total,
                        speedBps = 0L,
                        source = GithubMirror.label(chunkRoutes.first().url),
                    ),
                )
                return@withContext
            }
            // 协程被取消时原样抛出；用户取消下载时抛取消异常让上层清理；
            // 其余失败退回单连接整文件下载，不让用户白等一场
            if (failure is CancellationException) {
                cleanupParts(target)
                throw failure
            }
            if (gate.isCancelled || failure is DownloadCancelledException) {
                cleanupParts(target)
                throw DownloadCancelledException()
            }
            RioluLogger.w(TAG, "分块下载未成功，改用单连接：${failure.message}")
            cleanupParts(target)
        }

        var lastError: Throwable = IOException("没有可用的下载线路")
        for (url in sources) {
            if (gate.isCancelled) throw DownloadCancelledException()
            val attempt = runCatching {
                fetchStream(url, target, total, gate, onProgress)
            }
            if (attempt.isSuccess) {
                RioluLogger.i(
                    TAG,
                    "单连接下载完成：${target.name}，${target.length()} 字节，线路 ${GithubMirror.label(url)}",
                )
                return@withContext
            }
            val error = attempt.exceptionOrNull() ?: IOException("下载中断")
            if (gate.isCancelled || error is DownloadCancelledException) {
                throw DownloadCancelledException()
            }
            lastError = error
            RioluLogger.w(TAG, "线路失败：${GithubMirror.label(url)}，${error.message}")
        }
        // 全部线路都没成：清掉线路排序缓存，下次重新探测，可能换一条线路就通了
        GithubMirror.invalidate()
        RioluLogger.e(
            TAG,
            "下载失败：${target.name}，已试 ${sources.size} 条线路，最后错误：${lastError.message}",
        )
        throw friendlyError(lastError, sources.size)
    }

    /** 分块并行下载剩余内容，齐了按顺序拼装到 [target] */
    private suspend fun fetchChunked(
        target: File,
        total: Long,
        routes: List<GithubMirror.Route>,
        gate: DownloadGate,
        onProgress: (Progress) -> Unit,
    ): Unit = coroutineScope {
        val have = if (target.isFile) target.length() else 0L
        val base = if (have > 0L && have < total) have else 0L
        if (base == 0L) runCatching { target.delete() }
        // 上一次留下的分块片段边界可能已经变了，一律重来；目标文件里已有的前缀留着续传
        cleanupParts(target)

        val ranges = chunkRanges(base, total, connectionsFor(total))
        if (ranges.isEmpty()) return@coroutineScope
        val parts = ranges.mapIndexed { index, range ->
            Part(range.first, range.second, partFile(target, index))
        }

        val done = AtomicLong(base)
        val source = AtomicReference(GithubMirror.label(routes.first().url))
        val aborted = AtomicBoolean(false)

        val reporter = launch {
            var lastBytes = done.get()
            var lastTick = System.currentTimeMillis()
            while (isActive) {
                delay(REPORT_INTERVAL_MS)
                val now = System.currentTimeMillis()
                val bytes = done.get()
                val elapsed = (now - lastTick).coerceAtLeast(1L)
                onProgress(Progress(bytes, total, (bytes - lastBytes) * 1000L / elapsed, source.get()))
                lastBytes = bytes
                lastTick = now
            }
        }

        val workers = parts.map { part ->
            async(Dispatchers.IO) {
                fetchPart(part, routes, gate, done, source, aborted)
            }
        }
        try {
            workers.awaitAll()
        } catch (error: Throwable) {
            // 有一块失败：断开其它连接，别让它们继续占着带宽
            aborted.set(true)
            gate.cancelCalls()
            throw error
        } finally {
            reporter.cancel()
        }

        // 所有块都齐了：按顺序追加到目标文件，拼完删掉分块
        try {
            FileOutputStream(target, base > 0L).use { out ->
                parts.forEach { part ->
                    FileInputStream(part.file).use { input -> input.copyTo(out, BUFFER_SIZE) }
                }
            }
            if (target.length() != total) {
                throw IOException("下载不完整：${target.length()} / $total 字节")
            }
        } catch (error: Throwable) {
            parts.forEach { part -> runCatching { part.file.delete() } }
            runCatching { target.delete() }
            throw error
        }
        parts.forEach { part -> runCatching { part.file.delete() } }
    }

    /** 取一块：线路失败就从这块剩下的字节接着换下一条线路重试 */
    private fun fetchPart(
        part: Part,
        routes: List<GithubMirror.Route>,
        gate: DownloadGate,
        done: AtomicLong,
        source: AtomicReference<String>,
        aborted: AtomicBoolean,
    ) {
        var lastError: Throwable = IOException("没有可用的下载线路")
        for (route in routes) {
            if (aborted.get()) throw IOException("分块下载已中止")
            if (gate.isCancelled) throw DownloadCancelledException()
            var have = if (part.file.isFile) part.file.length() else 0L
            if (have > part.length) {
                part.file.delete()
                have = 0L
            }
            if (have == part.length) return
            val from = part.start + have
            val attempt = runCatching {
                streamPart(route, part, from, gate, done, source, aborted)
            }
            if (attempt.isSuccess) return
            val error = attempt.exceptionOrNull() ?: IOException("分块下载中断")
            if (gate.isCancelled || error is DownloadCancelledException) {
                throw DownloadCancelledException()
            }
            if (aborted.get()) throw error
            lastError = error
            RioluLogger.w(TAG, "分块线路失败：${GithubMirror.label(route.url)}，${error.message}")
        }
        throw lastError
    }

    /** 从一条线路取 [part] 里 [from] 到块尾的字节，并要求服务端按分段返回 */
    private fun streamPart(
        route: GithubMirror.Route,
        part: Part,
        from: Long,
        gate: DownloadGate,
        done: AtomicLong,
        source: AtomicReference<String>,
        aborted: AtomicBoolean,
    ) {
        gate.awaitResume()
        val request = Request.Builder()
            .url(route.url)
            .header("Range", "bytes=$from-${part.end}")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        val call = client.newCall(request)
        gate.track(call)
        try {
            call.execute().use { response ->
                if (response.code != 206) {
                    throw IOException("线路不支持分段：HTTP ${response.code}")
                }
                val range = parseContentRange(response.header("Content-Range"))
                if (range != null && (range.first != from || range.second != part.end)) {
                    throw IOException("分段范围不符：${response.header("Content-Range")}")
                }
                val body = response.body ?: throw IOException("线路没有返回内容")
                source.set(GithubMirror.label(route.url))
                val append = part.file.isFile && part.file.length() == from - part.start
                FileOutputStream(part.file, append).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(BUFFER_SIZE)
                        while (true) {
                            if (aborted.get()) throw IOException("分块下载已中止")
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done.addAndGet(n.toLong())
                            gate.awaitResume()
                        }
                    }
                }
            }
        } finally {
            gate.untrack(call)
        }
        val have = if (part.file.isFile) part.file.length() else 0L
        if (have != part.length) {
            throw IOException("分段下载不完整：$have / ${part.length} 字节")
        }
    }

    /** 单连接整文件下载；目标是已有半截文件时按 Range 续传 */
    private fun fetchStream(
        url: String,
        target: File,
        total: Long,
        gate: DownloadGate,
        onProgress: (Progress) -> Unit,
    ) {
        gate.awaitResume()
        val resumeFrom = if (target.isFile) target.length() else 0L
        if (total > 0L && resumeFrom == total) return
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .get()
        if (resumeFrom > 0L) builder.header("Range", "bytes=$resumeFrom-")
        val call = client.newCall(builder.build())
        gate.track(call)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("服务器返回 HTTP ${response.code}")
                val body = response.body ?: throw IOException("服务器没有返回内容")
                // 代理可能忽略续传请求：只要不是 206 就从头重写，避免把两段内容拼在一起
                val append = resumeFrom > 0L && response.code == 206
                val start = if (append) resumeFrom else 0L
                val declared = body.contentLength()
                val size = if (total > 0L) total else if (declared > 0L) start + declared else 0L
                val source = GithubMirror.label(url)
                var bytes = start
                var lastTick = System.currentTimeMillis()
                var lastBytes = start
                FileOutputStream(target, append).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            bytes += n
                            // 暂停时在这里等，继续后从下一块接着读
                            gate.awaitResume()
                            val now = System.currentTimeMillis()
                            if (now - lastTick >= REPORT_INTERVAL_MS) {
                                val elapsed = (now - lastTick).coerceAtLeast(1L)
                                val speed = (bytes - lastBytes) * 1000L / elapsed
                                onProgress(Progress(bytes, size, speed, source))
                                lastTick = now
                                lastBytes = bytes
                            }
                        }
                    }
                }
                onProgress(Progress(bytes, size, 0L, source))
                if (size > 0L && bytes != size) {
                    throw IOException("下载不完整：$bytes / $size 字节")
                }
            }
        } finally {
            gate.untrack(call)
        }
    }

    /** 并发连接数：小文件不拆块，大文件最多按固定份数拆 */
    internal fun connectionsFor(total: Long): Int {
        if (total <= MIN_CHUNK_SIZE) return 1
        return (total / MIN_CHUNK_SIZE).toInt().coerceIn(1, MAX_CONNECTIONS)
    }

    /** 把 [base] 到文件尾的剩余字节均分成若干块，返回每块的起止字节（都包含） */
    internal fun chunkRanges(base: Long, total: Long, connections: Int): List<Pair<Long, Long>> {
        val remaining = total - base
        if (remaining <= 0L) return emptyList()
        if (connections <= 1 || remaining <= MIN_CHUNK_SIZE) {
            return listOf(base to (total - 1))
        }
        val bySize = ((remaining + MIN_CHUNK_SIZE - 1) / MIN_CHUNK_SIZE).toInt().coerceAtLeast(1)
        val count = connections.coerceAtMost(bySize)
        val size = (remaining + count - 1) / count
        val ranges = ArrayList<Pair<Long, Long>>(count)
        var start = base
        while (start < total) {
            val end = minOf(total - 1, start + size - 1)
            ranges.add(start to end)
            start = end + 1
        }
        return ranges
    }

    /** 解析 Content-Range，例如 `bytes 100-199/2000`，拿不到范围时返回 null */
    internal fun parseContentRange(header: String?): Pair<Long, Long>? {
        val text = header ?: return null
        val match = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""").find(text) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        return start to end
    }

    private fun partFile(target: File, index: Int): File =
        File(target.parentFile, "${target.name}.part$index")

    /** 清掉这个目标文件的所有分块片段 */
    private fun cleanupParts(target: File) {
        val parent = target.parentFile ?: return
        val prefix = "${target.name}.part"
        parent.listFiles()?.forEach { file ->
            if (file.name.startsWith(prefix)) runCatching { file.delete() }
        }
    }

    /** 把底层网络异常换成能直接看懂的一句话 */
    private fun friendlyError(error: Throwable, routeCount: Int): IOException {
        val network = error is SocketTimeoutException ||
            error is ConnectException ||
            error is UnknownHostException
        val reason = when {
            network -> "网络连不上"
            error.message?.contains("不一致") == true -> "下载内容与清单不一致"
            else -> error.message ?: "未知错误"
        }
        return IOException("已试过 $routeCount 条线路都没成功（$reason），请换网络或稍后重试")
    }
}
