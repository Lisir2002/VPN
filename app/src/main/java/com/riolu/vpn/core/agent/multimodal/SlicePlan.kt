package com.riolu.vpn.core.agent.multimodal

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
 * 切分按块高与纵向重叠推进；可靠的文字行边界检测依赖 OCR 检测框，引擎未就绪时以
 * 重叠 + 保守块高兜底，边界可能落在行附近，调用方需在输出中说明该限制。
 */
object SlicePlan {

    /** 单张原图最多生成的切片数（含 ROI 裁剪结果） */
    const val MAX_SLICES = 16

    /** 单切片像素面积上限，防止单块过大 */
    const val MAX_SLICE_PIXELS = 1600 * 1600

    /** 一批切片压缩前总字节上限 */
    const val MAX_TOTAL_BYTES = 12_000_000

    /** 默认目标块高（像素） */
    const val DEFAULT_BLOCK_HEIGHT = 1600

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
     * 把请求的 ROI 裁剪到原图范围内；越界坐标自动收缩，宽高收缩到非正返回 null。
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
    fun withinPixelLimit(rect: PixelRect): Boolean = rect.width * rect.height <= MAX_SLICE_PIXELS

    /** 切片序号与重叠信息：首块无上重叠，末块无下重叠，中间块上下均有重叠 */
    fun overlapInfo(index: Int, total: Int, overlapY: Int): Pair<Int, Int> {
        val top = if (index == 0) 0 else overlapY
        val bottom = if (index == total - 1) 0 else overlapY
        return top to bottom
    }
}
