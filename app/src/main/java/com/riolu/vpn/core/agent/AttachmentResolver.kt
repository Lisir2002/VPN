package com.riolu.vpn.core.agent

import java.io.File

/**
 * 一条已解析附件的命中来源与原件存在性。
 *
 * 仅用于非敏感诊断输出：标注记录来自收件箱、本轮内存引用、历史影子或切片产物，
 * 以及原件文件是否存在；不携带图片正文、Uri 或密钥。
 */
data class ResolvedAttachment(
    val record: AttachmentRecord,
    val source: String,
    val fileExists: Boolean,
)

/**
 * 附件记录解析的纯逻辑：按收件箱原件 → 切片产物 → 本轮内存引用 → 历史消息影子的顺序命中。
 *
 * 解析只依赖收件箱与切片存储，不接触 Android Context 与宿主环境，便于在 JVM 单测里
 * 覆盖会话隔离、来源标注与原件存在性判定。
 */
class AttachmentResolver(
    private val inbox: AttachmentInbox,
) {
    private fun sliceStore(conv: String): SliceStore = SliceStore(inbox.inboxRoot(conv))

    private fun inboxFileExists(conv: String, record: AttachmentRecord): Boolean =
        record.relativePath.isNotBlank() && inbox.sourceFile(conv, record).isFile

    private fun sliceFileExists(conv: String, slice: SliceRecord): Boolean =
        File(inbox.inboxRoot(conv), slice.relativePath).isFile

    /** 按编号解析单条附件；找不到返回 null */
    fun resolve(
        id: String,
        conv: String,
        turnRefs: List<ShadowRef>,
        persistedRefs: List<ShadowRef>,
    ): ResolvedAttachment? {
        inbox.get(conv, id)?.let {
            return ResolvedAttachment(it, "收件箱", inboxFileExists(conv, it))
        }
        sliceStore(conv).get(id)?.let { slice ->
            return ResolvedAttachment(
                slice.asAttachmentRecord(conv),
                "切片产物",
                sliceFileExists(conv, slice),
            )
        }
        turnRefs.firstOrNull { it.attachment.id == id }?.let { ref ->
            return ResolvedAttachment(AttachmentShadows.fromRef(conv, ref), "本轮引用", false)
        }
        persistedRefs.firstOrNull { it.attachment.id == id }?.let { ref ->
            return ResolvedAttachment(AttachmentShadows.fromRef(conv, ref), "历史影子", false)
        }
        return null
    }

    /** 列出当前会话收件箱记录，并补上本轮内存引用与历史消息影子项 */
    fun list(
        conv: String,
        turnRefs: List<ShadowRef>,
        persistedRefs: List<ShadowRef>,
    ): List<ResolvedAttachment> {
        val records = inbox.list(conv).map {
            ResolvedAttachment(it, "收件箱", inboxFileExists(conv, it))
        }.toMutableList()
        val existing = records.map { it.record.id }.toMutableSet()
        turnRefs.forEach { ref ->
            if (ref.attachment.id in existing) return@forEach
            existing += ref.attachment.id
            records += ResolvedAttachment(AttachmentShadows.fromRef(conv, ref), "本轮引用", false)
        }
        persistedRefs.forEach { ref ->
            if (ref.attachment.id in existing) return@forEach
            existing += ref.attachment.id
            records += ResolvedAttachment(AttachmentShadows.fromRef(conv, ref), "历史影子", false)
        }
        return records
    }
}
