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

    override suspend fun runShell(command: String): ToolOutcome {
        val result = linux.run(command, 120_000L)
        val body = result.output.trim().ifEmpty { "（没有输出）" }
        return ToolOutcome(
            output = "退出码 " + result.exitCode + "\n" + body.take(outputLimit),
            isError = result.exitCode != 0,
        )
    }

    override fun readFile(path: String): ToolOutcome {
        val file = resolve(path) ?: return ToolOutcome("路径不合法：" + path, true)
        if (!file.exists()) return ToolOutcome("文件不存在：" + path, true)
        if (file.isDirectory) return ToolOutcome("这是一个目录，不能直接读取：" + path, true)
        val text = runCatching { file.readText() }.getOrElse { return ToolOutcome("读取失败：" + path, true) }
        return ToolOutcome(text.take(outputLimit))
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