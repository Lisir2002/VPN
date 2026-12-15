package com.riolu.vpn.core.model

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters

/**
 * TrafficText 单元测试：formatBytes / formatSpeed / formatDuration。
 *
 * 边界关注点：0 与 1023/1024 的进位、负值、TB 之后不再换算、
 * 时长的 0/不足 1 秒/进小时/跨天与负值钳制。
 */

/** formatBytes 的边界值表 */
@RunWith(Parameterized::class)
class FormatBytesBoundaryTest(
    private val bytes: Long,
    private val expected: String,
) {
    companion object {
        @JvmStatic
        @Parameters(name = "{index}: formatBytes({0}) = {1}")
        fun data(): Array<Array<Any>> = arrayOf(
            arrayOf(0L, "0 B"),
            arrayOf(1L, "1 B"),
            arrayOf(512L, "512 B"),
            // 1023 仍是 B，1024 才进位到 KB
            arrayOf(1023L, "1023 B"),
            arrayOf(1024L, "1.00 KB"),
            arrayOf(1025L, "1.00 KB"),
            // 负值不换算单位，按 B 原样输出
            arrayOf(-1L, "-1 B"),
            arrayOf(-2048L, "-2048 B"),
            // KB 区间上下界
            arrayOf(1023L * 1024, "1023.00 KB"),
            arrayOf(1024L * 1024 - 1, "1024.00 KB"), // 四舍五入到 1024.00 KB
            arrayOf(1024L * 1024, "1.00 MB"),
            // 更大单位
            arrayOf(1024L * 1024 * 1024, "1.00 GB"),
            arrayOf(1024L * 1024 * 1024 * 1024, "1.00 TB"),
            // 超过 TB 不再换算单位，数值继续累进
            arrayOf(1024L * 1024 * 1024 * 1024 * 1024, "1024.00 TB"),
        )
    }

    @Test
    fun 字节量按1024进位并保留两位小数() {
        assertEquals(expected, formatBytes(bytes))
    }
}

/** formatDuration 的边界值表：进位、跨天、负值钳制 */
@RunWith(Parameterized::class)
class FormatDurationBoundaryTest(
    private val millis: Long,
    private val expected: String,
) {
    companion object {
        @JvmStatic
        @Parameters(name = "{index}: formatDuration({0}) = {1}")
        fun data(): Array<Array<Any>> = arrayOf(
            arrayOf(0L, "00:00"),
            // 不足 1 秒按 0 秒算
            arrayOf(999L, "00:00"),
            arrayOf(1_000L, "00:01"),
            arrayOf(59_000L, "00:59"),
            arrayOf(60_000L, "01:00"),
            arrayOf(3_599_000L, "59:59"),
            // 进小时：小时不为 0 时带秒位
            arrayOf(3_600_000L, "1:00:00"),
            arrayOf(3_661_000L, "1:01:01"),
            arrayOf(86_399_000L, "23:59:59"),
            // 跨天：写成「N天HH:MM」，秒位省略
            arrayOf(86_400_000L, "1天00:00"),
            arrayOf(90_061_000L, "1天01:01"),
            arrayOf(2 * 86_400_000L + 3 * 3_600_000L + 4 * 60_000L, "2天03:04"),
            // 负值钳制到 0
            arrayOf(-1L, "00:00"),
            arrayOf(-5_000L, "00:00"),
        )
    }

    @Test
    fun 时长按天小时分钟进位并钳制负值() {
        assertEquals(expected, formatDuration(millis))
    }
}

/** formatSpeed 的常规场景：在字节量文案后追加 /s */
class TrafficTextTest {

    @Test
    fun 速率复用字节量文案并追加每秒后缀() {
        assertEquals("0 B/s", formatSpeed(0))
        assertEquals("1023 B/s", formatSpeed(1023))
        assertEquals("2.00 KB/s", formatSpeed(2048))
    }

    @Test
    fun 负速率同样按字节量口径输出() {
        assertEquals("-1 B/s", formatSpeed(-1))
        assertEquals("-2048 B/s", formatSpeed(-2048))
    }
}
