package com.riolu.vpn.core.agent.multimodal

import kotlin.math.min

/**
 * 图片编码的纯策略常量与尺寸计算：不依赖 Android 图形框架，可供 JVM 单测覆盖。
 *
 * 编码器统一输出 JPEG：Anthropic 接受 jpeg/png/gif/webp，OpenAI 与 Gemini 对 JPEG 兼容性最好，
 * 透明背景在合成阶段填白底，避免转 JPEG 后出现黑色块。
 */
object ImageEncodingPolicy {

    /** 统一输出的位图 MIME；与实际压缩格式保持一致，不再按源文件类型标注 */
    const val OUTPUT_MIME = "image/jpeg"

    /** 缩略图长边上限，超过则等比缩小 */
    const val MAX_LONG_EDGE = 1536

    /** 概览层缩略图长边上限；概览图只用于建立整体结构，细节由原图或切片按需补回 */
    const val OVERVIEW_LONG_EDGE = 768

    /** 单张图片编码前的原始字节上限（base64 前的压缩字节） */
    const val MAX_RAW_BYTES_PER_IMAGE = 1_500_000

    /** 各预算分层对应的长边上限 */
    fun longEdgeFor(tier: MediaTier): Int = when (tier) {
        MediaTier.OVERVIEW -> OVERVIEW_LONG_EDGE
        MediaTier.ORIGINAL, MediaTier.SLICE -> MAX_LONG_EDGE
    }

    /**
     * 按长边预算计算等比缩放后的宽高；原图长边不超过预算时保持原尺寸。
     * 宽高至少为 1，避免压缩出零尺寸位图。
     */
    fun scaleDimensions(width: Int, height: Int, tier: MediaTier): Pair<Int, Int> =
        scaleDimensions(width, height, longEdgeFor(tier))

    fun scaleDimensions(width: Int, height: Int, maxLongEdge: Int = MAX_LONG_EDGE): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return width.coerceAtLeast(1) to height.coerceAtLeast(1)
        val longEdge = maxOf(width, height)
        if (longEdge <= maxLongEdge) return width to height
        val ratio = maxLongEdge.toFloat() / longEdge
        val targetWidth = min(width, (width * ratio).toInt().coerceAtLeast(1))
        val targetHeight = min(height, (height * ratio).toInt().coerceAtLeast(1))
        return targetWidth to targetHeight
    }

    /** 计算 BitmapFactory 采样率：超长边先按 2 的幂次降采样，减少解码内存占用 */
    fun sampleSize(outWidth: Int, outHeight: Int, tier: MediaTier): Int =
        sampleSize(outWidth, outHeight, longEdgeFor(tier))

    fun sampleSize(outWidth: Int, outHeight: Int, maxLongEdge: Int = MAX_LONG_EDGE): Int {
        val longEdge = maxOf(outWidth, outHeight)
        if (longEdge <= 0) return 1
        var sample = 1
        while (longEdge / sample > maxLongEdge * 2) sample *= 2
        return sample
    }
}
