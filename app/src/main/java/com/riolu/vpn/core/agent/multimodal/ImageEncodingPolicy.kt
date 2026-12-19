package com.riolu.vpn.core.agent.multimodal

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 图片编码的纯策略常量与尺寸计算：不依赖 Android 图形框架，可供 JVM 单测覆盖。
 *
 * 编码器统一输出 JPEG：Anthropic 接受 jpeg/png/gif/webp，OpenAI 与 Gemini 对 JPEG 兼容性最好，
 * 透明背景在合成阶段填白底，避免转 JPEG 后出现黑色块。
 *
 * 这里的坐标均为经过 EXIF 方向校正后的**源图像素坐标**；概览、首屏预览与切片都在源图坐标上
 * 先确定裁剪矩形与缩放比例，再换算成输出尺寸，禁止直接拿降采样后的预览位图当切片来源。
 */
object ImageEncodingPolicy {

    /** 统一输出的位图 MIME；与实际压缩格式保持一致，不再按源文件类型标注 */
    const val OUTPUT_MIME = "image/jpeg"

    /** 切片与首屏预览的长边上限，覆盖 Claude 约 1568 px 的原生视觉上限 */
    const val MAX_LONG_EDGE = 1536

    /** 概览层缩略图长边上限；概览图只用于建立整体结构，细节由原图或切片按需补回 */
    const val OVERVIEW_LONG_EDGE = 768

    /** 单张图片编码前的原始字节上限（base64 前的压缩字节） */
    const val MAX_RAW_BYTES_PER_IMAGE = 1_500_000

    /** 文字可读的请求区域宽度下限（像素）；宽度足够的区域被压到低于该值视为不可读 */
    const val MIN_READABLE_WIDTH = 400

    /** 文字可读的缩放比例下限；宽度足够的区域缩放低于该值视为不可读 */
    const val MIN_READABLE_SCALE = 0.5f

    /** 长宽比阈值：超过该比例的高度方向长截图优先采用首屏预览而不是整图细条 */
    const val LONG_ASPECT_THRESHOLD = 5f

    /** 一次缩放输出计划：scale 为输出宽 / 源区域宽，两轴共用同一比例 */
    data class OutputPlan(
        val scale: Float,
        val width: Int,
        val height: Int,
    )

    /** 可读性自检结果：ok 为假时 issue 说明拒绝原因；warning 只提示源区域本身过窄 */
    data class ReadabilityCheck(
        val ok: Boolean,
        val issue: String? = null,
        val warning: String? = null,
    )

    /** 初始上下文的预览计划：普通图给整图概览，长图给可读首屏预览 */
    data class InitialPreviewPlan(
        val tier: MediaTier,
        val sourceRect: PixelRect,
        val output: OutputPlan,
        val partial: Boolean,
    )

    /** 各预算分层对应的长边上限 */
    fun longEdgeFor(tier: MediaTier): Int = when (tier) {
        MediaTier.OVERVIEW -> OVERVIEW_LONG_EDGE
        MediaTier.ORIGINAL, MediaTier.SLICE, MediaTier.COVER -> MAX_LONG_EDGE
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

    /**
     * 生成统一的输出计划：两轴用同一个 scale 等比缩放，且四舍五入后长边不超过预算。
     * 切片编码必须按该计划生成目标尺寸，避免某一边被独立截断造成宽高比失真。
     */
    fun planOutput(width: Int, height: Int, maxLongEdge: Int = MAX_LONG_EDGE): OutputPlan {
        if (width <= 0 || height <= 0) {
            return OutputPlan(1f, width.coerceAtLeast(1), height.coerceAtLeast(1))
        }
        val longEdge = maxOf(width, height)
        val scale = if (longEdge <= maxLongEdge) 1f else maxLongEdge.toFloat() / longEdge
        var outWidth = max(1, (width * scale).roundToInt())
        var outHeight = max(1, (height * scale).roundToInt())
        if (outWidth > maxLongEdge || outHeight > maxLongEdge) {
            val cap = maxLongEdge.toFloat() / max(outWidth, outHeight)
            outWidth = max(1, (outWidth * cap).toInt())
            outHeight = max(1, (outHeight * cap).toInt())
        }
        return OutputPlan(scale = scale, width = outWidth, height = outHeight)
    }

    /**
     * 可读性自检：请求区域本身足够宽时，输出宽度低于阈值或缩放低于阈值直接判为不可读；
     * 源区域本身过窄只给出警告，允许查看图标等小区域，但不能伪装成文字可读。
     */
    fun readabilityCheck(sourceWidth: Int, sourceHeight: Int, output: OutputPlan): ReadabilityCheck {
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            return ReadabilityCheck(false, "裁剪区域尺寸必须大于 0")
        }
        if (output.width <= 0 || output.height <= 0) {
            return ReadabilityCheck(false, "输出尺寸必须大于 0")
        }
        val scaleX = output.width.toFloat() / sourceWidth
        val scaleY = output.height.toFloat() / sourceHeight
        if (abs(scaleX - scaleY) > 0.03f) {
            return ReadabilityCheck(
                false,
                "输出宽高比与请求区域不一致（${sourceWidth}x${sourceHeight} → ${output.width}x${output.height}）",
            )
        }
        if (sourceWidth >= MIN_READABLE_WIDTH &&
            (output.width < MIN_READABLE_WIDTH || scaleX < MIN_READABLE_SCALE)
        ) {
            return ReadabilityCheck(
                false,
                "请求区域宽 ${sourceWidth}px，输出仅 ${output.width}px（缩放 ${formatScale(scaleX)}），" +
                    "低于可读阈值（宽度≥${MIN_READABLE_WIDTH}px 且缩放≥${formatScale(MIN_READABLE_SCALE)}）；" +
                    "请减小 block_height，或把 ROI 拆成更小的区域后重试",
            )
        }
        val warning = if (sourceWidth < MIN_READABLE_WIDTH) {
            "源区域宽 ${sourceWidth}px 低于可读宽度阈值 ${MIN_READABLE_WIDTH}px，文字可能不可读"
        } else {
            null
        }
        return ReadabilityCheck(true, null, warning)
    }

    /** 把比例格式化为稳定小数文本，避免不同地区格式化差异 */
    fun formatScale(scale: Float): String = String.format(Locale.US, "%.3f", scale)

    /**
     * 按 EXIF 方向计算校正后的源图宽高；5/6/7/8 表示需要交换两轴的方向。
     */
    fun orientedDimensions(rawWidth: Int, rawHeight: Int, orientation: Int): Pair<Int, Int> =
        if (orientation in 5..8) rawHeight to rawWidth else rawWidth to rawHeight

    /**
     * 把源图坐标（EXIF 校正后）矩形反向映射成原始像素坐标矩形，供区域解码使用。
     *
     * @param x 源图坐标左边界；y 源图坐标上边界；width/height 源图区域宽高
     * @param rawWidth/rawHeight 解码器拿到的原始宽高（未应用 EXIF 方向）
     * @param orientation ExifInterface 方向常量 1..8
     * @return 非法或越界返回 null
     */
    fun rawRectForSourceRect(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        rawWidth: Int,
        rawHeight: Int,
        orientation: Int,
    ): PixelRect? {
        if (rawWidth <= 0 || rawHeight <= 0 || width <= 0 || height <= 0 || x < 0 || y < 0) return null
        val oriented = if (orientation in 1..8) orientation else 1
        val rect = when (oriented) {
            2 -> PixelRect(rawWidth - (x + width), y, width, height)
            3 -> PixelRect(rawWidth - (x + width), rawHeight - (y + height), width, height)
            4 -> PixelRect(x, rawHeight - (y + height), width, height)
            5 -> PixelRect(y, x, height, width)
            6 -> PixelRect(y, rawHeight - (x + width), height, width)
            7 -> PixelRect(rawWidth - (y + height), rawHeight - (x + width), height, width)
            8 -> PixelRect(rawWidth - (y + height), x, height, width)
            else -> PixelRect(x, y, width, height)
        }
        if (rect.x < 0 || rect.y < 0 || rect.width <= 0 || rect.height <= 0) return null
        if (rect.x.toLong() + rect.width > rawWidth || rect.y.toLong() + rect.height > rawHeight) return null
        return rect
    }

    /**
     * 初始上下文预览计划：
     * - 普通图片按概览层长边缩放整图；
     * - 概览缩放后宽度已低于可读阈值、但源图本身足够宽且足够高时，改为顶部可读首屏预览，
     *   例如 1080x32360 返回 1080x1536 的首屏，而不是 26x768 的细条。
     */
    fun initialPreviewPlan(width: Int, height: Int): InitialPreviewPlan? {
        if (width <= 0 || height <= 0) return null
        val overview = planOutput(width, height, OVERVIEW_LONG_EDGE)
        val readableAtOverview = overview.width >= MIN_READABLE_WIDTH
        val needsCover = !readableAtOverview && width >= MIN_READABLE_WIDTH && height > MAX_LONG_EDGE
        if (!needsCover) {
            return InitialPreviewPlan(
                tier = MediaTier.OVERVIEW,
                sourceRect = PixelRect(0, 0, width, height),
                output = overview,
                partial = false,
            )
        }
        val maxCoverHeight = if (width <= MAX_LONG_EDGE) MAX_LONG_EDGE else width
        val coverHeight = min(height, maxCoverHeight).coerceAtLeast(1)
        val rect = PixelRect(0, 0, width, coverHeight)
        val output = planOutput(rect.width, rect.height, MAX_LONG_EDGE)
        return InitialPreviewPlan(
            tier = MediaTier.COVER,
            sourceRect = rect,
            output = output,
            partial = coverHeight < height,
        )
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
