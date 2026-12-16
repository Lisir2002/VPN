package com.riolu.vpn.data

import com.riolu.vpn.core.agent.ToolHost
import com.riolu.vpn.core.agent.ToolOutcome
import com.riolu.vpn.core.agent.UrlGuard
import com.riolu.vpn.linux.LinuxEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * 工具的宿主实现。
 *
 * 命令交给本地 Linux 环境执行，文件读写限定在工作目录内，
 * 网络请求由应用主进程直接发出：VPN 服务排除了应用自身，因此这些请求不经过隧道，
 * 并且只允许访问公网地址，重定向也逐跳重新校验。
 */
class AgentToolHost(private val linux: LinuxEnv) : ToolHost {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        // 重定向由 httpRequest 逐跳校验后手动跟随
        .followRedirects(false)
        .followSslRedirects(false)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (UrlGuard.isBlockedHostName(hostname)) {
                    throw UnknownHostException("不允许访问此地址：" + hostname)
                }
                val addresses = InetAddress.getAllByName(hostname).toList()
                if (addresses.isEmpty() || addresses.any { !UrlGuard.isPublicAddress(it) }) {
                    throw UnknownHostException("目标地址不在公网范围：" + hostname)
                }
                return addresses
            }
        })
        .build()

    private val textMedia = "text/plain; charset=utf-8".toMediaType()

    /** 单次输出最多带回多少字符，避免把上下文撑爆 */
    private val outputLimit = 8_000

    /** 手动跟随重定向的回应码与次数上限 */
    private val redirectCodes = setOf(301, 302, 303, 307, 308)
    private val maxRedirects = 5

    override suspend fun listContainerTools(): ToolOutcome {
        // 固定命令，不拼接任何外部输入：先列 busybox 自带 applet，再补 PATH 里的可执行文件
        val command = "{ busybox --list 2>/dev/null; " +
            "for d in /bin /sbin /usr/bin /usr/sbin /usr/local/bin /usr/local/sbin; do " +
            "[ -d \"\$d\" ] && for f in \"\$d\"/*; do " +
            "[ -x \"\$f\" ] && [ ! -d \"\$f\" ] && basename \"\$f\"; " +
            "done; done; } | sort -u"
        val result = linux.run(command, 20_000L)
        val names = result.output.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.contains(' ') && !it.startsWith("\"") }
            .distinct()
            .sorted()
        if (names.isEmpty()) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("获取容器工具列表失败：" + reason, true)
        }
        val text = "容器内可用工具（" + names.size + " 个）：\n" + names.joinToString("  ")
        return ToolOutcome(text.take(outputLimit))
    }

    override suspend fun runShell(command: String): ToolOutcome {
        val result = linux.run(command, 120_000L)
        val body = result.output.trim().ifEmpty { "（没有输出）" }
        return ToolOutcome(
            output = "退出码 " + result.exitCode + "\n" + body.take(outputLimit),
            isError = result.exitCode != 0,
        )
    }

    override suspend fun readFile(path: String): ToolOutcome {
        val cleaned = path.trim()
        if (cleaned.isEmpty()) return ToolOutcome("路径不能为空", true)
        val local = resolve(cleaned)
        if (local != null) {
            if (!local.exists()) return ToolOutcome("文件不存在：" + cleaned, true)
            if (local.isDirectory) return ToolOutcome("这是一个目录，不能直接读取：" + cleaned, true)
            val text = runCatching { readTextLimited(local) }
                .getOrElse { return ToolOutcome("读取失败：" + cleaned + "（" + (it.message ?: "未知原因") + "）", true) }
            return ToolOutcome(text.take(outputLimit))
        }
        // 沙箱里的绝对路径（/etc/os-release、/proc/cpuinfo 等）交给隔离环境读取，
        // 与终端看到的是同一个 rootfs，也不会碰到应用私有目录。
        if (cleaned.startsWith("/")) return readInGuest(cleaned)
        val root = linux.workDir.canonicalFile
        return when {
            cleaned == "." || cleaned == "./" || cleaned == root.path || File(root, cleaned).canonicalFile == root ->
                ToolOutcome("这是一个目录，不能直接读取：" + cleaned, true)

            cleaned.contains("..") ->
                ToolOutcome("路径不合法：" + cleaned + "。工作目录内的文件请传相对路径，沙箱系统文件请传以 / 开头的绝对路径。", true)

            else -> ToolOutcome("路径不合法：" + cleaned, true)
        }
    }

    /** 在隔离环境里读取沙箱文件，路径按单引号转义，避免被 shell 当成命令 */
    private suspend fun readInGuest(path: String): ToolOutcome {
        if (path.any { it == '\u0000' || it == '\n' || it == '\r' }) {
            return ToolOutcome("路径包含非法字符：" + path, true)
        }
        val quoted = "'" + path.replace("'", "'\\''") + "'"
        val result = linux.run("cat -- " + quoted + " 2>&1", 15_000L)
        if (result.exitCode != 0) {
            val reason = result.output.trim().ifEmpty { "退出码 " + result.exitCode }
            return ToolOutcome("读取失败：" + path + "\n" + reason.take(600), true)
        }
        return ToolOutcome(result.output.take(outputLimit))
    }

    /** 最多读 32KB，避免模型要求读取大文件时把内存撑爆 */
    private fun readTextLimited(file: File): String {
        val maxBytes = 32 * 1024
        val buffer = ByteArray(maxBytes)
        var total = 0
        file.inputStream().use { input ->
            while (total < maxBytes) {
                val read = input.read(buffer, total, maxBytes - total)
                if (read <= 0) break
                total += read
            }
        }
        return String(buffer, 0, total, Charsets.UTF_8)
    }

    override fun writeFile(path: String, content: String): ToolOutcome {
        val file = resolve(path) ?: return ToolOutcome("路径不合法：" + path, true)
        return runCatching {
            shareParents(file)
            file.writeText(content)
            // 终端与命令跑在隔离进程里（另一个 uid），写出的文件要允许它读写
            file.setReadable(true, false)
            file.setWritable(true, false)
            ToolOutcome("已写入 " + path + "（" + content.length + " 字符）")
        }.getOrElse { ToolOutcome("写入失败：" + path, true) }
    }

    /** 工作目录及其下新建的父目录都放开给隔离进程读写 */
    private fun shareParents(file: File) {
        val root = linux.workDir.canonicalFile
        root.mkdirs()
        root.setReadable(true, false)
        root.setWritable(true, false)
        root.setExecutable(true, false)
        val dirs = mutableListOf<File>()
        var current = file.parentFile?.canonicalFile
        while (current != null && current.path.startsWith(root.path + File.separator)) {
            dirs.add(current)
            current = current.parentFile
        }
        dirs.forEach { dir ->
            dir.mkdirs()
            dir.setReadable(true, false)
            dir.setWritable(true, false)
            dir.setExecutable(true, false)
        }
    }

    override suspend fun httpRequest(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): ToolOutcome = withContext(Dispatchers.IO) {
        val verb = method.trim().uppercase()
        if (verb != "GET" && verb != "POST") {
            return@withContext ToolOutcome("只允许 GET 或 POST：" + verb, true)
        }
        val parsed = url.trim().toHttpUrlOrNull()
            ?: return@withContext ToolOutcome("地址不合法：" + url, true)
        if (parsed.scheme != "http" && parsed.scheme != "https") {
            return@withContext ToolOutcome("只允许 http 与 https 的地址：" + url, true)
        }
        if (!isAllowedTarget(parsed)) {
            return@withContext ToolOutcome("不允许访问本机或内网地址：" + parsed.host, true)
        }
        val outcome = try {
            var currentUrl = parsed
            var currentMethod = verb
            var currentBody = body
            var hops = 0
            var result: ToolOutcome? = null
            while (result == null) {
                val builder = Request.Builder().url(currentUrl).apply {
                    headers.forEach { (name, value) -> header(name, value) }
                    if (currentMethod == "POST") {
                        post((currentBody ?: "").toRequestBody(textMedia))
                    } else {
                        get()
                    }
                }
                var nextUrl: HttpUrl? = null
                val responseOutcome = client.newCall(builder.build()).execute().use { response ->
                    val location = response.header("Location")
                    if (response.code in redirectCodes && !location.isNullOrBlank()) {
                        if (hops >= maxRedirects) {
                            return@use ToolOutcome("重定向次数过多", true)
                        }
                        val next = currentUrl.resolve(location)
                        if (next == null || !isAllowedTarget(next)) {
                            return@use ToolOutcome(
                                "重定向目标不在允许范围：" + (next?.host ?: "无效地址"),
                                true,
                            )
                        }
                        if (response.code == 303 || (response.code in 301..302 && currentMethod == "POST")) {
                            currentMethod = "GET"
                            currentBody = null
                        }
                        nextUrl = next
                        null
                    } else {
                        val text = response.peekBody((outputLimit + 64).toLong()).string()
                        ToolOutcome("HTTP " + response.code + "\n" + text.take(outputLimit), !response.isSuccessful)
                    }
                }
                if (responseOutcome != null) {
                    result = responseOutcome
                } else {
                    val next = nextUrl ?: return@withContext ToolOutcome("重定向地址无效", true)
                    hops++
                    currentUrl = next
                }
            }
            result ?: ToolOutcome("请求失败：未知原因", true)
        } catch (error: Throwable) {
            ToolOutcome("请求失败：" + (error.message ?: "未知原因"), true)
        }
        outcome
    }

    /** 地址必须是 http/https、主机不是本机域名，且所有解析结果都在公网范围 */
    private fun isAllowedTarget(url: HttpUrl): Boolean {
        if (url.scheme != "http" && url.scheme != "https") return false
        if (UrlGuard.isBlockedHostName(url.host)) return false
        return runCatching {
            val addresses = InetAddress.getAllByName(url.host)
            addresses.isNotEmpty() && addresses.all { UrlGuard.isPublicAddress(it) }
        }.getOrDefault(false)
    }

    /**
     * 把路径限定在工作目录内。
     *
     * 模型给的路径可能带绝对路径或上一级目录，这里一律按工作目录解析。
     */
    private fun resolve(path: String): File? {
        val cleaned = path.trim().removePrefix("./")
        if (cleaned.isEmpty()) return null
        if (cleaned.startsWith("/") || cleaned.contains("..")) return null
        val root = linux.workDir.canonicalFile
        val target = File(root, cleaned).canonicalFile
        if (!target.path.startsWith(root.path + File.separator)) return null
        return target
    }
}