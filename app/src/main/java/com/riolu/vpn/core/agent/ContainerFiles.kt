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

    /** 编辑工具一次读取并替换的最大文件字节数，避免命令输出超过捕获上限 */
    const val EDIT_MAX_BYTES = 32 * 1024

    data class EditResult(val content: String?, val count: Int, val error: String? = null)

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

    /** 读取可编辑文件：检查存在与大小后用 base64 输出，避免中文分块解码损坏 */
    fun editReadCommand(path: String): String {
        val q = quote(path)
        val missing = quote("文件不存在：" + path)
        val notFile = quote("不是普通文件：" + path)
        val tooLarge = quote("文件过大（超过 " + EDIT_MAX_BYTES + " 字节），edit_file 只适合改中小型文本文件，请用 shell 处理。")
        return "if [ ! -e $q ]; then echo $missing; exit 2; fi; " +
            "if [ ! -f $q ]; then echo $notFile; exit 2; fi; " +
            "size=\$(/usr/bin/wc -c < $q 2>/dev/null || echo 0); " +
            "if [ \"\$size\" -gt $EDIT_MAX_BYTES ]; then echo $tooLarge; exit 3; fi; " +
            "/bin/base64 -- $q 2>&1"
    }

    /**
     * 在文本中做精确替换。
     *
     * oldText 必须非空并完全匹配；默认要求只出现一次，replaceAll 为真时替换全部出现位置。
     */
    fun applyEdit(content: String, oldText: String, newText: String, replaceAll: Boolean): EditResult {
        if (oldText.isEmpty()) return EditResult(null, 0, "old_text 不能为空")
        if (oldText == newText) return EditResult(null, 0, "old_text 和 new_text 相同，没有需要修改的内容")
        var count = 0
        var index = content.indexOf(oldText)
        while (index >= 0) {
            count++
            index = content.indexOf(oldText, index + oldText.length)
        }
        if (count == 0) {
            return EditResult(null, 0, "没有找到与 old_text 完全匹配的文本，请先用 read_file 确认原文（含空格和换行）")
        }
        if (count > 1 && !replaceAll) {
            return EditResult(null, count, "old_text 在文件中出现了 $count 次，请补充更多上下文使其唯一，或把 replace_all 设为 true")
        }
        val updated = if (replaceAll) content.replace(oldText, newText) else content.replaceFirst(oldText, newText)
        return EditResult(updated, if (replaceAll) count else 1)
    }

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