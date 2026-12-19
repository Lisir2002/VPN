package com.riolu.vpn.core.agent.multimodal

import org.junit.Assert.assertEquals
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
    }
}
