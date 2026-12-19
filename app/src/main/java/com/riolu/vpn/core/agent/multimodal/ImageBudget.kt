package com.riolu.vpn.core.agent.multimodal

import com.riolu.vpn.core.model.ChatAttachment
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatRole

/** 一轮请求里图片的保留计划：哪些消息带原图、哪些历史消息退化为引用占位 */
data class HistoryMediaPlan(
    val keptByMessage: Map<String, List<EncodedMedia>>,
    /** 历史消息丢失图片后的占位说明，key 为消息 id；当前轮图片不进入此表 */
    val degradedNotes: Map<String, String>,
)

/**
 * 图片预算与历史退化策略。
 *
 * 纯函数、不依赖 Android 框架：编码器由调用方注入，便于本地单测覆盖保留、截断与退化。
 * 多轮历史里较早的图片不重复全量编码，退化为附件引用与产物提示；当前轮的图片优先保留。
 */
object ImageBudget {

    /** 单轮最多随请求发送的图片数量 */
    const val MAX_IMAGES_PER_TURN = 8

    /** 单张图片编码前的原始字节上限；超出由编码侧压缩或降级，这里只做预算判定 */
    const val MAX_RAW_BYTES_PER_IMAGE = 1_500_000

    /** 最近多少个用户轮次保留原图；更早的用户轮次图片退化为引用 */
    const val KEEP_IMAGE_TURNS = 2

    fun plan(
        history: List<ChatMessage>,
        encode: (ChatAttachment) -> EncodedMedia?,
    ): HistoryMediaPlan {
        val userMessages = history.filter { it.role == ChatRole.User }
        val kept = linkedMapOf<String, List<EncodedMedia>>()
        val degraded = linkedMapOf<String, String>()
        var keptCount = 0

        // 从最新一轮往前保留，超过 KEEP_IMAGE_TURNS 的用户轮次不再带原图
        userMessages.reversed().forEachIndexed { index, message ->
            val images = message.attachments.mapNotNull { attachment ->
                if (MediaClassifier.kindOf(attachment) != MediaKind.IMAGE) return@mapNotNull null
                encode(attachment)
            }
            if (images.isEmpty()) return@forEachIndexed

            if (index < KEEP_IMAGE_TURNS && keptCount < MAX_IMAGES_PER_TURN) {
                val room = (MAX_IMAGES_PER_TURN - keptCount).coerceAtLeast(0)
                val keptImages = images.take(room)
                if (keptImages.isNotEmpty()) kept[message.id] = keptImages
                keptCount += keptImages.size
            } else {
                degraded[message.id] = degradedNote(message)
            }
        }
        return HistoryMediaPlan(keptByMessage = kept, degradedNotes = degraded)
    }

    private fun degradedNote(message: ChatMessage): String {
        val lines = message.attachments.map { attachment ->
            "[附件 ${attachment.id}] ${attachment.originalName}（${attachment.mainType.ifBlank { "未知类型" }}）已退化为引用；" +
                "可调用 attachment_inspect 查看元信息，attachment_extract 读取文本/产物，" +
                "image_slice 切分或裁剪局部，attachment_read 分段读取文本副本。"
        }
        return lines.joinToString("\n")
    }
}
