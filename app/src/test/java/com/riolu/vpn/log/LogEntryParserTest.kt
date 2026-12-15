package com.riolu.vpn.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogEntryParserTest {

    @Test
    fun parsesStructuredLine() {
        val line = "2026-12-15T19:20:04.123+0800 INFO  Repository   [main] 登录成功"
        val entries = LogEntryParser.parse(listOf(line))
        assertEquals(1, entries.size)
        val entry = entries.first()
        assertEquals("2026-12-15T19:20:04.123+0800", entry.time)
        assertEquals("INFO", entry.level)
        assertEquals("Repository", entry.tag)
        assertEquals("main", entry.thread)
        assertEquals("登录成功", entry.message)
        assertTrue(entry.detail.isEmpty())
    }

    @Test
    fun attachesContinuationLinesToPreviousEntry() {
        val lines = listOf(
            "2026-12-15T19:20:04.123+0800 ERROR Repository   [main] 请求失败",
            "java.io.IOException: timeout",
            "    at com.riolu.vpn.net.PortalClient.execute(PortalClient.kt:1)",
            "2026-12-15T19:20:05.000+0800 WARN  Portal       [main] 切换线路",
        )
        val entries = LogEntryParser.parse(lines)
        assertEquals(2, entries.size)
        assertEquals("请求失败", entries[0].message)
        assertEquals(2, entries[0].detail.size)
        assertEquals("java.io.IOException: timeout", entries[0].detail[0])
        assertEquals("切换线路", entries[1].message)
        assertTrue(entries[1].detail.isEmpty())
    }

    @Test
    fun keepsRawLinesBeforeFirstEntry() {
        val entries = LogEntryParser.parse(listOf("未识别的旧格式日志行"))
        assertEquals(1, entries.size)
        assertEquals("RAW", entries.first().level)
        assertEquals("未识别的旧格式日志行", entries.first().message)
    }

    @Test
    fun formatsShortTimeFromTimestamp() {
        val entry = LogEntryParser.parse(
            listOf("2026-12-15T19:20:04.123+0800 DEBUG Log          [main] 测试"),
        ).first()
        assertEquals("12-15 19:20:04", entry.shortTime)
    }
}
