package com.riolu.vpn.core.agent

import java.util.Base64

/**
 * 容器内文件操作的路径与命令构造。
 *
 * 所有文件操作都由容器里的命令执行，应用进程只做路径校验和参数拼接；
 * 相对路径固定在容器 /root（对应应用的工作目录）下，写入类操作禁止离开 /root。
 */
object ContainerFiles {

    const val HOME = "/root"

    /** 单条 shell 命令里携带的 base64 文本长度，避免超过系统命令行参数上限 */
    private const val BASE64_CHUNK_BYTES = 36 * 1024

    /** 读取文件时容器内最多输出的字节数 */
    const val READ_MAX_BYTES = 32 * 1024

    /** 单次写入内容的最大字节数，超过请分几次写或用 shell */
    const val WRITE_MAX_BYTES = 2 * 1024 * 1024

    /** 只读场景：允许读取沙箱内的系统文件，相对路径仍然限定在 /root */
    fun resolveReadPath(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val normalized = normalize(trimmed, allowAbsolute = true) ?: return null
        if (!trimmed.startsWith("/") && normalized != HOME && !normalized.startsWith("$HOME/")) {
            return null
        }
        return normalized
    }

    /** 写入/删除/移动等改动场景：只允许操作 /root 下的文件 */
    fun resolveWorkPath(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val normalized = normalize(trimmed, allowAbsolute = true) ?: return null
        if (normalized != HOME && !normalized.startsWith("$HOME/")) return null
        return normalized
    }

    private fun normalize(raw: String, allowAbsolute: Boolean): String? {
        if (raw.any { it == '\u0000' || it == '\n' || it == '\r' }) return null
        val absolute = raw.startsWith("/")
        if (absolute && !allowAbsolute) return null
        val combined = if (absolute) raw else "$HOME/$raw"
        val parts = ArrayDeque<String>()
        for (segment in combined.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    if (parts.isEmpty()) return null
                    parts.removeLast()
                }

                else -> parts.addLast(segment)
            }
        }
        return "/" + parts.joinToString("/")
    }

    fun parentPath(path: String): String {
        val index = path.lastIndexOf('/')
        return if (index <= 0) "/" else path.substring(0, index)
    }

    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun readCommand(path: String): String =
        "/usr/bin/head -c $READ_MAX_BYTES -- ${quote(path)} 2>&1"

    fun listCommand(path: String): String =
        "/bin/ls -la -- ${quote(path)} 2>&1"

    fun makeDirCommand(path: String): String =
        "/bin/mkdir -p -- ${quote(path)} 2>&1"

    /**
     * 把一段文本写进容器文件；内容按 base64 分块，避免正文里的特殊字符被 shell 解释，
     * 也避免大段文本超过单条命令行参数限制。
     */
    fun writeCommands(path: String, content: String, append: Boolean = false): List<String> {
        val commands = mutableListOf<String>()
        commands += "/bin/mkdir -p -- ${quote(parentPath(path))} 2>&1"
        if (!append) {
            commands += ": > ${quote(path)} 2>&1"
        }
        if (content.isNotEmpty()) {
            val bytes = content.toByteArray(Charsets.UTF_8)
            bytes.toList().chunked(BASE64_CHUNK_BYTES).forEach { chunk ->
                val encoded = Base64.getEncoder().encodeToString(chunk.toByteArray())
                commands += "printf '%s' ${quote(encoded)} | /bin/base64 -d >> ${quote(path)}"
            }
        }
        return commands
    }

    fun deleteCommand(path: String, recursive: Boolean): String {
        val p = quote(path)
        val head = "if [ ! -e $p ] && [ ! -L $p ]; then echo ${quote("路径不存在：" + path)}; exit 1; fi"
        return if (recursive) {
            "$head; /bin/rm -rf -- $p 2>&1"
        } else {
            "$head; if [ -d $p ] && [ ! -L $p ]; then /bin/rmdir -- $p 2>&1; else /bin/rm -- $p 2>&1; fi"
        }
    }

    fun moveCommand(source: String, destination: String): String {
        val src = quote(source)
        val dst = quote(destination)
        return "if [ ! -e $src ] && [ ! -L $src ]; then echo ${quote("源路径不存在：" + source)}; exit 1; fi; " +
            "/bin/mkdir -p -- ${quote(parentPath(destination))} 2>&1 && /bin/mv -- $src $dst 2>&1"
    }

    fun copyCommand(source: String, destination: String, recursive: Boolean): String {
        val src = quote(source)
        val dst = quote(destination)
        val copy = if (recursive) "/bin/cp -a -- $src $dst 2>&1" else "/bin/cp -- $src $dst 2>&1"
        return "if [ ! -e $src ] && [ ! -L $src ]; then echo ${quote("源路径不存在：" + source)}; exit 1; fi; " +
            "/bin/mkdir -p -- ${quote(parentPath(destination))} 2>&1 && $copy"
    }
}