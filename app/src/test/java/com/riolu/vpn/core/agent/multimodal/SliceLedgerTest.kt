package com.riolu.vpn.core.agent.multimodal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SliceLedgerTest {

    @Test
    fun `连续块号压缩成区间`() {
        assertEquals("无", SliceLedger.ranges(emptyList()))
        assertEquals("1", SliceLedger.ranges(listOf(1)))
        assertEquals("1-3、7-8", SliceLedger.ranges(listOf(8, 7, 1, 3, 2)))
        assertEquals("1-8、17-23", SliceLedger.ranges((1..8) + (17..23)))
    }

    @Test
    fun `台账汇总已返回与尚未返回的块`() {
        val coverage = SliceLedger.coverage(23, (1..8) + (17..23))
        assertEquals(23, coverage.totalBlocks)
        assertEquals("1-8、17-23", coverage.deliveredRanges)
        assertEquals("9-16", coverage.missingRanges)
        assertEquals(15, coverage.delivered.size)
        assertEquals(8, coverage.missing.size)
        assertFalse(coverage.complete)
    }

    @Test
    fun `全部返回时缺口为空且忽略越界块号`() {
        val coverage = SliceLedger.coverage(12, listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 99))
        assertTrue(coverage.complete)
        assertEquals("无", coverage.missingRanges)
        assertEquals(0, coverage.missing.size)
        assertEquals(12, coverage.delivered.size)
        val empty = SliceLedger.coverage(0, listOf(1, 2))
        assertEquals(0, empty.totalBlocks)
        assertTrue(empty.delivered.isEmpty())
        assertTrue(empty.missing.isEmpty())
    }
}
