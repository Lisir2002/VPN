package com.riolu.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkProgressParserTest {

    @Test
    fun 解析百分号进度并去重() {
        val parser = ApkProgressParser()
        val first = parser.feed("Downloading python3 (12/120) \u001B[32m5%\u001B[0m")
        assertNotNull(first)
        assertEquals(5, first!!.percent)
        assertTrue(first.text.contains("下载"))

        assertNull(parser.feed("\r5%"))

        val second = parser.feed("\rDownloading python3 42%")
        assertNotNull(second)
        assertEquals(42, second!!.percent)

        val finished = parser.finish(true)
        assertEquals(100, finished.percent)
    }

    @Test
    fun 无百分比时按输出阶段提示() {
        val parser = ApkProgressParser()
        val update = parser.feed("(1/3) Installing python3")
        assertNotNull(update)
        assertEquals(null, update!!.percent)
        assertTrue(update.text.contains("安装"))
    }
}
