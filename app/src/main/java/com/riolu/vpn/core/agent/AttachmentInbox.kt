package com.riolu.vpn.core.agent

import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * 会话隔离的附件收件箱。
 *
 * 原件先按会话落到私有目录的 files 子目录，记录放在同一会话目录下的 JSON 中；
 * 不直接覆盖工作区。流由调用方（ContentResolver 或测试）提供，本类只负责落盘、
 * 类型识别、指纹计算与记录持久化。
 */
class AttachmentInbox(private val root: File) {

    fun conversationDir(conversationId: String): File =
        File(root, conversationId.ifBlank { "default" })

    private fun filesDir(conversationId: String): File =
        File(conversationDir(conversationId), "files")

    fun store(conversationId: String): AttachmentStore =
        AttachmentStore(conversationDir(conversationId))

    fun list(conversationId: String): List<AttachmentRecord> = store(conversationId).load()

    fun get(conversationId: String, id: String): AttachmentRecord? = store(conversationId).get(id)

    fun upsert(conversationId: String, record: AttachmentRecord): AttachmentRecord =
        store(conversationId).upsert(record)

    /**
     * 把输入流复制进会话收件箱并完成识别。
     *
     * 读取或写入失败时保留一条 FAILED 记录，便于界面展示失败原因；不删除已落盘的部分文件。
     */
    fun ingest(
        conversationId: String,
        messageId: String,
        originalName: String,
        declaredMime: String,
        source: InputStream,
        workspaceId: String,
    ): AttachmentRecord {
        val conv = conversationId.ifBlank { "default" }
        val displayName = AttachmentFiles.sanitizeDisplayName(originalName)
        val uuid = UUID.randomUUID().toString()
        val storageName = AttachmentFiles.safeStorageName(displayName, uuid)
        val dir = filesDir(conv)
        dir.mkdirs()
        val destination = File(dir, storageName)
        val now = System.currentTimeMillis()

        val record = runCatching {
            source.use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
            val header = destination.inputStream().use { input ->
                val buffer = ByteArray(16)
                val read = input.read(buffer)
                if (read <= 0) ByteArray(0) else buffer.copyOf(read)
            }
            val detection = AttachmentTypeDetector.detect(displayName, header)
            val sha = AttachmentFiles.sha256(destination)
            AttachmentRecord(
                id = uuid,
                originalName = displayName,
                storageName = storageName,
                relativePath = "files/$storageName",
                mime = detection.mime.ifBlank { declaredMime.ifBlank { "application/octet-stream" } },
                mainType = detection.mainType,
                tags = detection.tags,
                size = destination.length(),
                sha256 = sha,
                status = AttachmentStatus.IDENTIFIED,
                workspaceId = workspaceId,
                conversationId = conv,
                messageId = messageId,
                createdAt = now,
                updatedAt = now,
            )
        }.getOrElse { error ->
            AttachmentRecord(
                id = uuid,
                originalName = displayName,
                storageName = storageName,
                relativePath = "files/$storageName",
                mime = declaredMime.ifBlank { "application/octet-stream" },
                mainType = AttachmentType.UNKNOWN,
                size = destination.length(),
                status = AttachmentStatus.FAILED,
                workspaceId = workspaceId,
                conversationId = conv,
                messageId = messageId,
                createdAt = now,
                updatedAt = now,
                error = error.message ?: "附件接收失败",
            )
        }
        store(conv).upsert(record)
        return record
    }

    /** 原件所在的会话根目录，供读取产物与导入使用 */
    fun inboxRoot(conversationId: String): File = conversationDir(conversationId)

    fun sourceFile(conversationId: String, record: AttachmentRecord): File =
        File(conversationDir(conversationId), record.relativePath)
}
