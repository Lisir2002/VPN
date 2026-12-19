package com.riolu.vpn.core.agent.multimodal

import com.riolu.vpn.core.model.AiToolRound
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
 * 图片保留与历史退化策略。
 *
 * 不再限制单轮图片张数，也不按历史轮次裁掉已有图片：所有能编码的图片都随请求发送，追求效果最优。
 * 仍保留单张图片编码前的原始字节上限，由编码侧负责压缩与质量降级。
 */
object ImageBudget {

    /** 单张图片编码前的原始字节上限；超出由编码侧压缩或降级，这里只做预算判定 */
    const val MAX_RAW_BYTES_PER_IMAGE = 1_500_000

    fun plan(
        history: List<ChatMessage>,
        encode: (ChatAttachment) -> EncodedMedia?,
    ): HistoryMediaPlan {
        val kept = linkedMapOf<String, List<EncodedMedia>>()
        val degraded = linkedMapOf<String, String>()
        history.forEach { message ->
            if (message.role != ChatRole.User) return@forEach
            val imageAttachments = message.attachments.filter {
                MediaClassifier.kindOf(it) == MediaKind.IMAGE
            }
            if (imageAttachments.isEmpty()) return@forEach
            val images = imageAttachments.mapNotNull { encode(it) }
            if (images.isNotEmpty()) {
                kept[message.id] = images
            } else {
                degraded[message.id] = degradedNote(message)
            }
        }
        return HistoryMediaPlan(keptByMessage = kept, degradedNotes = degraded)
    }

    private fun degradedNote(message: ChatMessage): String {
        val lines = message.attachments.map { attachment ->
            "[附件 " + attachment.id + "] " + attachment.originalName + "（" + attachment.mainType.ifBlank { "未知类型" } + "）已退化为引用；" +
                "可调用 attachment_inspect 查看元信息，attachment_extract 读取文本/产物，" +
                "image_slice 切分或裁剪局部，attachment_read 分段读取文本副本。"
        }
        return lines.joinToString("\n")
    }
}

/** 工具结果图片的保留计划：所有工具返回的图像都保留，不再因张数上限省略 */
data class ToolMediaPlan(
    val keptByResult: Map<String, List<EncodedMedia>>,
    val omittedByResult: Map<String, Int>,
) {
    fun keptFor(callId: String): List<EncodedMedia> = keptByResult[callId].orEmpty()

    fun omittedFor(callId: String): Int = omittedByResult[callId] ?: 0
}

/** 工具结果图片保留：所有 sendableAsImage 的图像都进入多模态上下文，不做张数截断 */
object ToolMediaBudget {

    fun plan(rounds: List<AiToolRound>): ToolMediaPlan {
        val kept = linkedMapOf<String, List<EncodedMedia>>()
        for (round in rounds) {
            for (result in round.results) {
                val images = result.media.filter { it.sendableAsImage }
                if (images.isEmpty()) continue
                kept[result.callId] = kept[result.callId].orEmpty() + images
            }
        }
        return ToolMediaPlan(kept, emptyMap())
    }
}
