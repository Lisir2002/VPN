package com.riolu.vpn.core.agent.multimodal

import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min

/** 图像上的一块像素矩形；坐标为相对原图的像素，宽高均为正值 */
data class PixelRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height
}

/**
 * 长图切片与 ROI 裁剪的纯几何策略，不依赖 Android 框架，便于本地单测覆盖。
 *
 * 所有输入与输出坐标均为经过 EXIF 方向校正后的源图像素。切分按块高与纵向重叠推进；
 * 可靠的文字行边界检测依赖 OCR 检测框，引擎未就绪时以重叠 + 保守块高兜底，边界可能
 * 落在行附近，调用方需在输出中说明该限制。
 */
object SlicePlan {

    /** 单张原图最多生成的计划块数（含分页续取） */
    const val MAX_SLICES = 128

    /** 单切片像素面积上限，防止单块过大 */
    const val MAX_SLICE_PIXELS = 1600 * 1600

    /** 一批切片压缩前总字节上限 */
    const val MAX_TOTAL_BYTES = 12_000_000

    /** 默认目标块高（像素）；自动计划下会按源图宽高推荐，保证输出长边不超预算 */
    const val DEFAULT_BLOCK_HEIGHT = 1536

    /** 传给工具表示“未指定块高，由宿主按原图尺寸自动推荐”的哨兵值 */
    const val AUTO_BLOCK_HEIGHT = 0

    /** 默认纵向重叠高度（像素） */
    const val DEFAULT_OVERLAP = 80

    private const val MIN_BLOCK_HEIGHT = 128
    private const val MAX_BLOCK_HEIGHT = 4000

    /** 校验块高与重叠参数；返回 null 表示参数可用，否则返回可读原因 */
    fun validateTileParams(blockHeight: Int, overlapY: Int): String? = when {
        blockHeight < MIN_BLOCK_HEIGHT -> "块高不能小于 $MIN_BLOCK_HEIGHT 像素"
        blockHeight > MAX_BLOCK_HEIGHT -> "块高不能大于 $MAX_BLOCK_HEIGHT 像素"
        overlapY < 0 -> "重叠高度不能为负数"
        overlapY >= blockHeight -> "重叠高度必须小于块高"
        else -> null
    }

    /**
     * 按源图尺寸和预算推荐块高：默认取长边预算 1536，宽图至少覆盖一屏宽度但不超过 4000，
     * 同时不超过原图高度，避免把长图切出过多低价值细条。
     */
    fun recommendedBlockHeight(
        width: Int,
        height: Int,
        overlapY: Int = DEFAULT_OVERLAP,
    ): Int {
        if (width <= 0 || height <= 0) return DEFAULT_BLOCK_HEIGHT
        @Suppress("UNUSED_VARIABLE")
        val overlap = overlapY
        val target = max(DEFAULT_BLOCK_HEIGHT, width).coerceAtMost(MAX_BLOCK_HEIGHT)
        return min(height, target).coerceAtLeast(1)
    }

    /**
     * 按块高与重叠把整图纵向切成矩形列表。
     *
     * @param width 原图宽；height 原图高
     * @param blockHeight 目标块高；overlapY 纵向重叠
     */
    fun tileRects(width: Int, height: Int, blockHeight: Int, overlapY: Int): List<PixelRect> {
        if (width <= 0 || height <= 0) return emptyList()
        validateTileParams(blockHeight, overlapY)?.let { return emptyList() }
        val step = blockHeight - overlapY
        val rects = mutableListOf<PixelRect>()
        var y = 0
        while (y < height) {
            val bottom = (y + blockHeight).coerceAtMost(height)
            rects += PixelRect(x = 0, y = y, width = width, height = bottom - y)
            if (bottom >= height) break
            y += step
        }
        return rects
    }

    /**
     * 严格校验 ROI 是否在源图范围内；不再静默裁剪越界坐标。
     * 返回 null 表示合法，否则返回带原图尺寸与合法范围的可读错误。
     */
    fun validateRegion(region: PixelRect, width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return "原图尺寸非法（${width}x${height}），无法裁剪。"
        if (region.x < 0 || region.y < 0) {
            return "ROI 坐标不能为负数：请求 x=${region.x}, y=${region.y}, w=${region.width}, h=${region.height}；" +
                "原图 ${width}x${height}，坐标原点在左上角。"
        }
        if (region.width <= 0 || region.height <= 0) {
            return "ROI 宽高必须大于 0：请求 w=${region.width}, h=${region.height}；原图 ${width}x${height}。"
        }
        val right = region.x.toLong() + region.width
        val bottom = region.y.toLong() + region.height
        if (right > width || bottom > height) {
            return "ROI 超出原图范围：请求 (x=${region.x}, y=${region.y}, w=${region.width}, h=${region.height})，" +
                "覆盖到 ${right}x${bottom}；原图仅 ${width}x${height}。" +
                "合法范围为 x 0..${width - region.width}、y 0..${height - region.height}，请按原图像素坐标重新指定。"
        }
        return null
    }

    /**
     * 兼容旧调用方的宽松裁剪：仅保留给历史工具/单测，工具入口已改用 [validateRegion] 严格校验。
     */
    fun clampRegion(x: Int, y: Int, w: Int, h: Int, width: Int, height: Int): PixelRect? {
        if (width <= 0 || height <= 0) return null
        val cx = x.coerceIn(0, width)
        val cy = y.coerceIn(0, height)
        val cw = w.coerceAtMost(width - cx)
        val ch = h.coerceAtMost(height - cy)
        if (cw <= 0 || ch <= 0) return null
        return PixelRect(cx, cy, cw, ch)
    }

    /** 单切片像素面积是否在上限内 */
    fun withinPixelLimit(rect: PixelRect): Boolean = rect.width.toLong() * rect.height <= MAX_SLICE_PIXELS

    /** 切片序号与重叠信息：首块无上重叠，末块无下重叠，中间块上下均有重叠 */
    fun overlapInfo(index: Int, total: Int, overlapY: Int): Pair<Int, Int> {
        val top = if (index == 0) 0 else overlapY
        val bottom = if (index == total - 1) 0 else overlapY
        return top to bottom
    }

    /**
     * 切分计划标识：由块高、重叠与长边预算派生，用于切片 id 与缓存键，避免不同参数互相覆盖。
     */
    fun planTag(
        blockHeight: Int,
        overlapY: Int,
        maxLongEdge: Int = ImageEncodingPolicy.MAX_LONG_EDGE,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$blockHeight:$overlapY:$maxLongEdge".toByteArray(Charsets.UTF_8))
        return digest.take(3).joinToString("") { byte -> "%02x".format(byte) }
    }
}
