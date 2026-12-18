package com.riolu.vpn.core.agent

import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** 附件文件名与路径安全处理：避免路径穿越、保留可读原始名、计算内容指纹 */
object AttachmentFiles {

    /** 展示用原始名：压缩空白、去掉控制字符，限制长度；不参与落盘路径拼接 */
    fun sanitizeDisplayName(name: String): String {
        val cleaned = name.replace(Regex("[\\u0000-\\u001F]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.take(120).ifBlank { "未命名附件" }
    }

    /** 落盘文件名：UUID 加清洗后的扩展名，原始名不进入路径，杜绝穿越与同名覆盖 */
    fun safeStorageName(originalName: String, uuid: String = UUID.randomUUID().toString()): String {
        val ext = extensionOf(originalName)
            .filter { it.isLetterOrDigit() }
            .take(8)
        return if (ext.isEmpty()) uuid else "$uuid.$ext"
    }

    private fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
    }

    /** 校验子路径仍位于收件箱根目录内；越界返回 null，调用方不得拼接越界路径 */
    fun resolveChildSafe(root: File, childName: String): File? {
        val safeName = childName.replace(Regex("[\r\n\t]"), "").trim()
        if (safeName.isEmpty() || safeName.startsWith("/") || safeName.contains("..")) return null
        val candidate = File(root, safeName)
        val rootCanonical = root.canonicalPath
        val candidateCanonical = candidate.canonicalPath
        if (candidateCanonical != rootCanonical && !candidateCanonical.startsWith(rootCanonical + File.separator)) {
            return null
        }
        return candidate
    }

    /** 计算文件 SHA-256；读取失败返回空串，调用方按无指纹处理 */
    fun sha256(file: File): String = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    /** 收件箱文件目录：按会话隔离，不同会话互不可见 */
    fun inboxFilesDir(root: File, conversationId: String): File =
        File(File(root, "files"), conversationId.ifBlank { "default" })
}
