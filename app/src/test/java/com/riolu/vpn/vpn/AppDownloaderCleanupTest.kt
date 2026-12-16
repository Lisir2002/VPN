package com.riolu.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class AppDownloaderCleanupTest {

    @Test
    fun 保留要安装的版本其余都清掉() {
        val names = listOf(
            "riolu-0.0.1-rc45.apk",
            "riolu-0.0.1-rc45.apk.json",
            "riolu-0.0.1-rc45.apk.part0",
            "riolu-0.0.1-rc44.apk",
            "riolu-0.0.1-rc44.apk.json",
            "riolu-0.0.1-rc44.apk.part1",
            "temp.txt",
        )
        assertEquals(
            listOf(
                "riolu-0.0.1-rc44.apk",
                "riolu-0.0.1-rc44.apk.json",
                "riolu-0.0.1-rc44.apk.part1",
                "temp.txt",
            ),
            AppDownloader.staleNames(names, "0.0.1-rc45"),
        )
        assertEquals(names, AppDownloader.staleNames(names, null))
    }

    @Test
    fun 启动清理删掉已装好的旧包与残留片段() {
        val names = listOf(
            "riolu-0.0.1-rc45.apk",
            "riolu-0.0.1-rc45.apk.json",
            "riolu-0.0.1-rc44.apk",
            "riolu-0.0.1-rc46.apk",
            "riolu-0.0.1-rc46.apk.json",
            "riolu-0.0.1-rc45.apk.part0",
        )
        assertEquals(
            listOf(
                "riolu-0.0.1-rc45.apk",
                "riolu-0.0.1-rc45.apk.json",
                "riolu-0.0.1-rc44.apk",
                "riolu-0.0.1-rc45.apk.part0",
            ),
            AppDownloader.installedNames(names, "0.0.1-rc45"),
        )
    }
}
