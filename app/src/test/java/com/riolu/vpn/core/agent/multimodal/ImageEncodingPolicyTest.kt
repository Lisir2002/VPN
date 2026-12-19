package com.riolu.vpn.core.agent.multimodal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 图片编码纯策略回归：统一 JPEG 输出、等比缩放尺寸与采样率选择不依赖 Android 框架 */
class ImageEncodingPolicyTest {

    @Test
    fun `统一输出 MIME 为 JPEG`() {
        assertEquals("image/jpeg", ImageEncodingPolicy.OUTPUT_MIME)
    }

    @Test
    fun `长边在预算内保持原尺寸`() {
        val (w1, h1) = ImageEncodingPolicy.scaleDimensions(800, 600)
        assertEquals(800, w1)
        assertEquals(600, h1)
        val (w2, h2) = ImageEncodingPolicy.scaleDimensions(1536, 1024)
        assertEquals(1536, w2)
        assertEquals(1024, h2)
    }

    @Test
    fun `超长边等比缩放到预算长边`() {
        val (width, height) = ImageEncodingPolicy.scaleDimensions(3000, 2000)
        assertEquals(ImageEncodingPolicy.MAX_LONG_EDGE, width)
        assertEquals(1024, height)
        assertTrue(height < width)
    }

    @Test
    fun `采样率按 2 的幂次降低超长图解码占用`() {
        assertEquals(1, ImageEncodingPolicy.sampleSize(800, 600))
        assertEquals(2, ImageEncodingPolicy.sampleSize(4000, 3000))
        assertEquals(4, ImageEncodingPolicy.sampleSize(8000, 6000))
    }

    @Test
    fun `概览层长边预算小于原图与切片层`() {
        val (ovW, ovH) = ImageEncodingPolicy.scaleDimensions(3000, 2000, MediaTier.OVERVIEW)
        assertEquals(ImageEncodingPolicy.OVERVIEW_LONG_EDGE, ovW)
        assertTrue(ovW < ImageEncodingPolicy.MAX_LONG_EDGE)
        val (origW, origH) = ImageEncodingPolicy.scaleDimensions(3000, 2000, MediaTier.ORIGINAL)
        assertEquals(ImageEncodingPolicy.MAX_LONG_EDGE, origW)
        val (sliceW, sliceH) = ImageEncodingPolicy.scaleDimensions(3000, 2000, MediaTier.SLICE)
        assertEquals(ImageEncodingPolicy.MAX_LONG_EDGE, sliceW)
        val (coverW, coverH) = ImageEncodingPolicy.scaleDimensions(3000, 2000, MediaTier.COVER)
        assertEquals(ImageEncodingPolicy.MAX_LONG_EDGE, coverW)
    }

    @Test
    fun 输出计划保持请求宽高比例且长边不超预算() {
        val full = ImageEncodingPolicy.planOutput(1080, 800)
        assertEquals(1f, full.scale, 0.001f)
        assertEquals(1080, full.width)
        assertEquals(800, full.height)

        val scaled = ImageEncodingPolicy.planOutput(1080, 1600)
        assertEquals(0.96f, scaled.scale, 0.001f)
        assertEquals(1037, scaled.width)
        assertEquals(1536, scaled.height)
    }

    @Test
    fun 可读性自检拒绝被压成67宽的请求() {
        val ok = ImageEncodingPolicy.readabilityCheck(1080, 800, ImageEncodingPolicy.planOutput(1080, 800))
        assertTrue(ok.ok)
        assertNull(ok.issue)

        val squashed = ImageEncodingPolicy.OutputPlan(0.062f, 67, 800)
        val rejectedSquashed = ImageEncodingPolicy.readabilityCheck(1080, 800, squashed)
        assertFalse(rejectedSquashed.ok)
        assertTrue(rejectedSquashed.issue != null && rejectedSquashed.issue.contains("宽高比"))

        val lowScale = ImageEncodingPolicy.OutputPlan(0.4f, 432, 320)
        val rejectedScale = ImageEncodingPolicy.readabilityCheck(1080, 800, lowScale)
        assertFalse(rejectedScale.ok)
        assertTrue(rejectedScale.issue != null && rejectedScale.issue.contains("低于可读阈值"))

        val tooNarrow = ImageEncodingPolicy.OutputPlan(0.6f, 360, 267)
        val rejectedNarrow = ImageEncodingPolicy.readabilityCheck(600, 445, tooNarrow)
        assertFalse(rejectedNarrow.ok)
        assertTrue(rejectedNarrow.issue != null && rejectedNarrow.issue.contains("低于可读阈值"))

        val tooTall = ImageEncodingPolicy.planOutput(1080, 4000)
        val rejectedTall = ImageEncodingPolicy.readabilityCheck(1080, 4000, tooTall)
        assertFalse(rejectedTall.ok)
        assertTrue(rejectedTall.issue != null)

        val narrowSource = ImageEncodingPolicy.readabilityCheck(67, 800, ImageEncodingPolicy.OutputPlan(1f, 67, 800))
        assertTrue(narrowSource.ok)
        assertNotNull(narrowSource.warning)
    }

    @Test
    fun 长图初始预览改为可读首屏而不是细条() {
        val plan = ImageEncodingPolicy.initialPreviewPlan(1080, 32360)
        assertNotNull(plan)
        assertEquals(MediaTier.COVER, plan!!.tier)
        assertEquals(PixelRect(0, 0, 1080, 1536), plan.sourceRect)
        assertEquals(1080, plan.output.width)
        assertEquals(1536, plan.output.height)
        assertTrue(plan.partial)

        val portrait = ImageEncodingPolicy.initialPreviewPlan(1080, 1920)
        assertNotNull(portrait)
        assertEquals(MediaTier.OVERVIEW, portrait!!.tier)
        assertEquals(432, portrait.output.width)
        assertEquals(768, portrait.output.height)
        assertFalse(portrait.partial)

        val mediumLong = ImageEncodingPolicy.initialPreviewPlan(1080, 2400)
        assertNotNull(mediumLong)
        assertEquals(MediaTier.COVER, mediumLong!!.tier)
        assertTrue(mediumLong.partial)
    }

    @Test
    fun EXIF方向尺寸与原始坐标映射自洽() {
        assertEquals(3000 to 4000, ImageEncodingPolicy.orientedDimensions(4000, 3000, 6))
        assertEquals(4000 to 3000, ImageEncodingPolicy.orientedDimensions(4000, 3000, 1))
        val full = ImageEncodingPolicy.rawRectForSourceRect(0, 0, 3000, 4000, 4000, 3000, 6)
        assertEquals(PixelRect(0, 0, 4000, 3000), full)
        val region = ImageEncodingPolicy.rawRectForSourceRect(300, 200, 100, 150, 4000, 3000, 6)
        assertEquals(PixelRect(200, 2600, 150, 100), region)
        assertNull(ImageEncodingPolicy.rawRectForSourceRect(3000, 0, 10, 10, 4000, 3000, 6))
        assertNull(ImageEncodingPolicy.rawRectForSourceRect(-1, 0, 10, 10, 4000, 3000, 1))
    }
}
