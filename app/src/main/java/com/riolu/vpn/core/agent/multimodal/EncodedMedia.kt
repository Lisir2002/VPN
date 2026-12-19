package com.riolu.vpn.core.agent.multimodal

import com.riolu.vpn.core.agent.AttachmentType
import com.riolu.vpn.core.model.ChatAttachment

/** 附件在一轮请求里的可发送类别；音频、视频与安装包本版只保留引用，不做转写或抽帧 */
enum class MediaKind {
    /** 位图/矢量图像，可按协议编码进多模态内容块 */
    IMAGE,

    /** 纯文本与源代码，走正文或代码读取产物 */
    TEXT_CODE,

    /** 文档（PDF/Office 等），走文本副本与结构计数产物 */
    DOCUMENT,

    /** 音频或视频，本版不提供媒体内容 */
    AUDIO_VIDEO,

    /** 压缩包、安装包或未能识别的二进制 */
    OTHER,
}

/**
 * 图片预算分层：概览缩略图、原图、切片。
 *
 * 初始上下文默认只带概览层；原图与切片由模型或用户按需请求，避免把大体积原图默认全量注入。
 */
enum class MediaTier {
    /** 低分辨率概览缩略图，配合元信息与 OCR/文本摘要进入初始上下文 */
    OVERVIEW,

    /** 原图；仅在明确需要细读时按需注入 */
    ORIGINAL,

    /** 长图切片或 ROI 裁剪产物，按切片 id 读取 */
    SLICE,

    /** 长图首屏预览：按源图顶部可读尺寸裁剪的部分预览，不是完整原图 */
    COVER,
}

/**
 * 一张图片在源图中的位置与缩放映射：坐标为 EXIF 校正后的源图像素。
 *
 * 模型看到的坐标是输出图像坐标，换算回源图坐标的公式为
 * source_x = x / scale + sourceX，source_y = y / scale + sourceY。
 */
data class MediaMapping(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val sourceX: Int,
    val sourceY: Int,
    val sourceRegionWidth: Int,
    val sourceRegionHeight: Int,
    val scale: Float,
    val partial: Boolean = false,
) {
    fun formula(): String = "source_x = x / ${ImageEncodingPolicy.formatScale(scale)} + $sourceX, " +
        "source_y = y / ${ImageEncodingPolicy.formatScale(scale)} + $sourceY"
}

/** 一条已解析、可按协议编码的媒体；base64 不含 data: 前缀，由各协议块拼装时补上 */
data class EncodedMedia(
    val id: String,
    val originalName: String,
    val mimeType: String,
    val base64: String,
    val kind: MediaKind,
    val width: Int = 0,
    val height: Int = 0,
    val tier: MediaTier = MediaTier.OVERVIEW,
    /** 该媒体对应源图的区域与缩放映射；历史概览/切片均带此信息，供回执与图注换算坐标 */
    val mapping: MediaMapping? = null,
    /** 切片所属的源附件编号；非切片为空 */
    val sourceAttachmentId: String = "",
    /** 切块序号（从 1 开始）；非切片为 0 */
    val sliceIndex: Int = 0,
    /** 所在切分计划的总块数；非切片为 0 */
    val totalBlocks: Int = 0,
    /** 所在切分计划的参数标识；非切片为空 */
    val planTag: String = "",
    /** 视频抽帧序号（从 1 开始）；非视频帧为 0 */
    val frameIndex: Int = 0,
    /** 视频抽帧计划的总帧数；非视频帧为 0 */
    val totalFrames: Int = 0,
    /** 视频帧对应的源视频时间戳（毫秒）；非视频帧为 0 */
    val videoTimestampMs: Long = 0L,
) {
    /** 是否可作为图像多模态内容发送 */
    val sendableAsImage: Boolean get() = kind == MediaKind.IMAGE

    /** 编码后的 data URL，供需要完整地址形态的协议使用 */
    fun dataUrl(): String = "data:$mimeType;base64,$base64"
}

/** 按附件主类型与 MIME 归类；归类只依赖已有判定结果，不重新读文件 */
object MediaClassifier {

    fun kindOf(mainType: String, mime: String): MediaKind = when (mainType) {
        AttachmentType.IMAGE -> MediaKind.IMAGE
        AttachmentType.TEXT -> MediaKind.TEXT_CODE
        AttachmentType.DOCUMENT -> MediaKind.DOCUMENT
        AttachmentType.VIDEO, AttachmentType.AUDIO -> MediaKind.AUDIO_VIDEO
        else -> MediaKind.OTHER
    }

    fun kindOf(attachment: ChatAttachment): MediaKind = kindOf(attachment.mainType, attachment.mime)

    /** Anthropic 仅接受这四种位图 MIME；其余格式不放进图像块，避免上游拒绝整段请求 */
    fun anthropicSupportedMime(mime: String): Boolean =
        mime == "image/jpeg" || mime == "image/png" || mime == "image/gif" || mime == "image/webp"
}
