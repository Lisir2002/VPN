package com.riolu.vpn.core.agent

import org.json.JSONArray
import org.json.JSONObject

/** 附件主类型；交叉关系用 [AttachmentRecord.tags] 表达，不把一个文件硬编码成单一去向 */
object AttachmentType {
    const val IMAGE = "image"
    const val TEXT = "text"
    const val DOCUMENT = "document"
    const val ARCHIVE = "archive"
    const val VIDEO = "video"
    const val AUDIO = "audio"
    const val PACKAGE = "package"
    const val UNKNOWN = "unknown"
}

/** 附件处理状态机：接收 → 落盘 → 识别 → 预处理 → 可理解 / 部分可理解 / 失败 / 取消 */
object AttachmentStatus {
    const val RECEIVING = "receiving"
    const val SAVED = "saved"
    const val IDENTIFIED = "identified"
    const val PREPROCESSING = "preprocessing"
    const val UNDERSTANDABLE = "understandable"
    const val PARTIAL = "partial"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"

    val TERMINAL = setOf(UNDERSTANDABLE, PARTIAL, FAILED, CANCELLED)
}

/**
 * 一条进入会话私有收件箱的附件记录。
 *
 * 原件先落在会话隔离的 inbox，不直接覆盖工作区；记录保留原始名、安全存储名、
 * MIME、魔数判定类型、大小、SHA-256、会话关联、处理状态、产物路径与错误信息。
 */
data class AttachmentRecord(
    val id: String,
    val originalName: String,
    val storageName: String,
    val relativePath: String,
    val mime: String,
    val mainType: String,
    val tags: List<String> = emptyList(),
    val size: Long = 0L,
    val sha256: String = "",
    val status: String = AttachmentStatus.RECEIVING,
    val workspaceId: String = "",
    val conversationId: String = "",
    val messageId: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val products: Map<String, String> = emptyMap(),
    val error: String = "",
    val missing: Boolean = false,
    val missingReason: String = "",
    val extractable: Boolean = true,
    /** 预留跨会话附件库/RAG 扩展位；本批不做跨会话检索，键值留空 */
    val libraryRefs: Map<String, String> = emptyMap(),
    val meta: JSONObject = JSONObject(),
) {
    fun encode(): JSONObject = JSONObject()
        .put("id", id)
        .put("originalName", originalName)
        .put("storageName", storageName)
        .put("relativePath", relativePath)
        .put("mime", mime)
        .put("mainType", mainType)
        .put("tags", JSONArray(tags))
        .put("size", size)
        .put("sha256", sha256)
        .put("status", status)
        .put("workspaceId", workspaceId)
        .put("conversationId", conversationId)
        .put("messageId", messageId)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)
        .put("products", JSONObject(products))
        .put("error", error)
        .put("missing", missing)
        .put("missingReason", missingReason)
        .put("extractable", extractable)
        .put("libraryRefs", JSONObject(libraryRefs))
        .put("meta", meta)

    companion object {
        fun decode(obj: JSONObject): AttachmentRecord {
            val tags = obj.optJSONArray("tags")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }
            } ?: emptyList()
            val products = obj.optJSONObject("products")?.let { prod ->
                prod.keys().asSequence().associateWith { prod.optString(it) }
            } ?: emptyMap()
            return AttachmentRecord(
                id = obj.optString("id"),
                originalName = obj.optString("originalName"),
                storageName = obj.optString("storageName"),
                relativePath = obj.optString("relativePath"),
                mime = obj.optString("mime"),
                mainType = obj.optString("mainType", AttachmentType.UNKNOWN),
                tags = tags,
                size = obj.optLong("size", 0L),
                sha256 = obj.optString("sha256"),
                status = obj.optString("status", AttachmentStatus.RECEIVING),
                workspaceId = obj.optString("workspaceId"),
                conversationId = obj.optString("conversationId"),
                messageId = obj.optString("messageId"),
                createdAt = obj.optLong("createdAt", 0L),
                updatedAt = obj.optLong("updatedAt", 0L),
                products = products,
                error = obj.optString("error"),
                missing = obj.optBoolean("missing", false),
                missingReason = obj.optString("missingReason"),
                extractable = obj.optBoolean("extractable", true),
                libraryRefs = obj.optJSONObject("libraryRefs")?.let { refs ->
                    refs.keys().asSequence().associateWith { refs.optString(it) }
                } ?: emptyMap(),
                meta = obj.optJSONObject("meta") ?: JSONObject(),
            )
        }
    }
}
