package com.riolu.vpn.core.agent

import java.io.File

/**
 * 每个对话专属的工作区子目录，位于项目工作区 /root 下的隐藏目录 `.riolu/chats/<会话id>/`。
 *
 * 附件导入默认目标、附件提取产生的正文副本等本对话派生文件统一放这里，
 * 避免污染项目根目录 /root；目录随对话隔离，不参与项目文件统计与检查点。
 */
object ConversationFiles {

    const val ROOT_RELATIVE = ".riolu/chats"
    const val CONTAINER_ROOT = "/root/.riolu/chats"

    /** 收敛为安全的单级目录名，避免路径分隔符与 .. 越界 */
    fun safeId(conversationId: String): String = ScratchWorkspace.safeTaskId(conversationId)

    fun relativeDir(conversationId: String): String = "$ROOT_RELATIVE/${safeId(conversationId)}"

    fun containerDir(conversationId: String): String = "$CONTAINER_ROOT/${safeId(conversationId)}"

    fun hostDir(workDir: File, conversationId: String): File = File(workDir, relativeDir(conversationId))

    fun ensure(workDir: File, conversationId: String): File {
        val dir = hostDir(workDir, conversationId)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** 清洗为可安全落盘的单级文件名，去除路径分隔符与控制字符 */
    fun safeFileName(originalName: String): String {
        val cleaned = AttachmentFiles.sanitizeDisplayName(originalName)
            .replace('/', '_')
            .replace('\\', '_')
            .trim('.', ' ')
        return cleaned.ifBlank { "未命名附件" }
    }

    /** 不传目标路径时附件导入的默认容器路径：本对话目录下的原始文件名 */
    fun defaultImportGuestPath(conversationId: String, originalName: String): String =
        containerDir(conversationId) + "/" + safeFileName(originalName)

    /** 文本附件可读副本的会话目录文件名 */
    fun textCopyName(originalName: String): String = safeFileName(originalName)

    /** 文档正文纯文本副本的会话目录文件名：去掉旧扩展名后加 .txt */
    fun documentCopyName(originalName: String): String {
        val safe = safeFileName(originalName)
        val base = safe.substringBeforeLast('.', safe).ifBlank { "document" }
        return "$base.txt"
    }
}
