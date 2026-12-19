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
}
