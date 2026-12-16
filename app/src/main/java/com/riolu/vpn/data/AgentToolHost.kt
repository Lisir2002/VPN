package com.riolu.vpn.data

import com.riolu.vpn.core.agent.ToolHost
import com.riolu.vpn.core.agent.ToolOutcome
import com.riolu.vpn.linux.LinuxEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 工具的宿主实现。
 *
 * 命令交给本地 Linux 环境执行，文件读写限定在工作目录内，
 * 网络请求走应用自己的通道，流量自然落在隧道里。
 */
class AgentToolHost(private val linux: LinuxEnv) : ToolHost {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val textMedia = "text/plain; charset=utf-8".toMediaType()

    /** 单次输出最多带回多少字符，避免把上下文撑爆 */
    private val outputLimit = 8_000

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
            file.parentFile?.mkdirs()
            file.writeText(content)
            ToolOutcome("已写入 " + path + "（" + content.length + " 字符）")
        }.getOrElse { ToolOutcome("写入失败：" + path, true) }
    }

    override suspend fun httpRequest(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): ToolOutcome = withContext(Dispatchers.IO) {
        val target = url.trim()
        if (!target.startsWith("http://") && !target.startsWith("https://")) {
            return@withContext ToolOutcome("只允许 http 与 https 的地址：" + target, true)
        }
        val verb = method.trim().uppercase()
        if (verb != "GET" && verb != "POST") {
            return@withContext ToolOutcome("只允许 GET 或 POST：" + verb, true)
        }
        runCatching {
            val request = Request.Builder().url(target).apply {
                headers.forEach { (name, value) -> header(name, value) }
                if (verb == "POST") {
                    post((body ?: "").toRequestBody(textMedia))
                } else {
                    get()
                }
            }.build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val head = "HTTP " + response.code + "\n" + text.take(outputLimit)
                ToolOutcome(head, !response.isSuccessful)
            }
        }.getOrElse { error ->
            ToolOutcome("请求失败：" + (error.message ?: "未知原因"), true)
        }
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
