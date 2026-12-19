package com.riolu.vpn.core.agent.multimodal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 切片几何、ROI 裁剪边界与预算限制的纯函数回归 */
class SlicePlanTest {

    @Test
    fun 长图按块高与重叠切成上下衔接的矩形() {
        val rects = SlicePlan.tileRects(width = 1000, height = 2500, blockHeight = 1600, overlapY = 80)
        assertEquals(2, rects.size)
        assertEquals(PixelRect(0, 0, 1000, 1600), rects[0])
        assertEquals(PixelRect(0, 1520, 1000, 980), rects[1])
        // 末块底部必须贴住原图底边
        assertEquals(2500, rects.last().bottom)
    }

    @Test
    fun 重叠信息首尾块不含反向重叠() {
        val (top0, bottom0) = SlicePlan.overlapInfo(0, total = 3, overlapY = 80)
        assertEquals(0, top0)
        assertEquals(80, bottom0)
        val (top1, bottom1) = SlicePlan.overlapInfo(1, total = 3, overlapY = 80)
        assertEquals(80, top1)
        assertEquals(80, bottom1)
        val (top2, bottom2) = SlicePlan.overlapInfo(2, total = 3, overlapY = 80)
        assertEquals(80, top2)
        assertEquals(0, bottom2)
    }

    @Test
    fun 校验拒绝非法块高与重叠() {
        assertTrue(SlicePlan.validateTileParams(80, 80) != null)
        assertTrue(SlicePlan.validateTileParams(5000, 80) != null)
        assertTrue(SlicePlan.validateTileParams(1600, -1) != null)
        assertTrue(SlicePlan.validateTileParams(1600, 1600) != null)
        assertNull(SlicePlan.validateTileParams(1600, 80))
    }

    @Test
    fun roi越界坐标自动裁剪到图内() {
        val rect = SlicePlan.clampRegion(x = -10, y = 200, w = 1200, h = 500, width = 1000, height = 800)
        assertEquals(PixelRect(0, 200, 1000, 500), rect)
    }

    @Test
    fun roi裁剪后宽高非正时返回空() {
        assertNull(SlicePlan.clampRegion(x = 1000, y = 700, w = 100, h = 100, width = 1000, height = 800))
        assertNull(SlicePlan.clampRegion(x = 0, y = 0, w = 0, h = 0, width = 1000, height = 800))
        assertNull(SlicePlan.clampRegion(x = 0, y = 0, w = 100, h = 100, width = 0, height = 0))
    }

    @Test
    fun 单块像素面积受上限约束() {
        assertTrue(SlicePlan.withinPixelLimit(PixelRect(0, 0, 1000, 1000)))
        assertTrue(!SlicePlan.withinPixelLimit(PixelRect(0, 0, 2000, 2000)))
    }

    @Test
    fun 尺寸非法时不产出切片() {
        assertTrue(SlicePlan.tileRects(0, 1000, 1600, 80).isEmpty())
        assertTrue(SlicePlan.tileRects(1000, 0, 1600, 80).isEmpty())
    }

    @Test
    fun 长截图默认计划按原图宽度切分并覆盖全高() {
        val width = 1080
        val height = 32360
        val overlap = SlicePlan.DEFAULT_OVERLAP
        val blockHeight = SlicePlan.recommendedBlockHeight(width, height, overlap)
        assertEquals(ImageEncodingPolicy.MAX_LONG_EDGE, blockHeight)
        val rects = SlicePlan.tileRects(width, height, blockHeight, overlap)
        assertEquals(23, rects.size)
        assertEquals(PixelRect(0, 0, width, blockHeight), rects.first())
        assertTrue(rects.all { it.width == width })
        assertEquals(height, rects.last().bottom)
        assertTrue(rects.size <= SlicePlan.MAX_SLICES)
    }

    @Test
    fun 严格ROI校验拒绝负坐标与越界区域() {
        assertNull(SlicePlan.validateRegion(PixelRect(0, 0, 1080, 800), 1080, 32360))
        val negative = SlicePlan.validateRegion(PixelRect(-1, 0, 1080, 800), 1080, 32360)
        assertTrue(negative != null && negative.contains("不能为负数"))
        val overlapped = SlicePlan.validateRegion(PixelRect(0, 0, 1080, 800), 1080, 32360)
        assertNull(overlapped)
        val widthOverflow = SlicePlan.validateRegion(PixelRect(0, 0, 1081, 800), 1080, 32360)
        assertTrue(widthOverflow != null && widthOverflow.contains("超出原图范围"))
        val heightOverflow = SlicePlan.validateRegion(PixelRect(0, 32000, 1080, 800), 1080, 32360)
        assertTrue(heightOverflow != null && heightOverflow.contains("超出原图范围"))
        val zero = SlicePlan.validateRegion(PixelRect(0, 0, 0, 800), 1080, 32360)
        assertTrue(zero != null && zero.contains("必须大于 0"))
    }

    @Test
    fun 计划标识随切分参数变化且保持稳定() {
        val first = SlicePlan.planTag(1536, 80)
        assertEquals(first, SlicePlan.planTag(1536, 80))
        assertTrue(first != SlicePlan.planTag(1600, 80))
        assertTrue(first != SlicePlan.planTag(1536, 120))
        assertTrue(first.length == 6)
    }

    @Test
    fun 切片上限至少覆盖常见超长截图() {
        assertTrue(SlicePlan.MAX_SLICES >= 64)
    }
}
