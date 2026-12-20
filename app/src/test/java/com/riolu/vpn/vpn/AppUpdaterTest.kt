package com.riolu.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun 订阅流解析出版本号与发布时间() {
        val xml = """<feed xmlns="http://www.w3.org/2005/Atom">
            <entry>
                <updated>2026-12-15T18:36:51Z</updated>
                <link rel="alternate" href="https://github.com/Lisir2002/VPN/releases/tag/v0.0.1-rc42"/>
            </entry>
            <entry>
                <updated>2026-12-15T17:04:43Z</updated>
                <link rel="alternate" href="https://github.com/Lisir2002/VPN/releases/tag/v0.0.1-rc41"/>
            </entry>
        </feed>"""
        assertTrue(AppUpdater.isAtomFeed(xml))
        val list = AppUpdater.parseAtom(xml)
        assertEquals(2, list.size)
        assertEquals("v0.0.1-rc42", list[0].first)
        assertEquals("v0.0.1-rc41", list[1].first)
        assertTrue(list[0].second > 0L)
    }

    @Test
    fun 镜像返回的网页不算订阅流() {
        val html = "<!DOCTYPE html><html><head><title>404 Not Found</title></head><body>nope</body></html>"
        assertFalse(AppUpdater.isAtomFeed(html))
        assertTrue(AppUpdater.parseAtom(html).isEmpty())
    }

    @Test
    fun 缺结尾标签的订阅流视为不完整() {
        assertFalse(AppUpdater.isAtomFeed("<feed><entry></entry>"))
    }

    @Test
    fun 环境包标签不参与应用更新() {
        assertTrue(AppUpdater.isAppReleaseTag("v0.0.1-rc64"))
        assertFalse(AppUpdater.isAppReleaseTag("rootfs-v1.0.0"))
        assertFalse(AppUpdater.isAppReleaseTag("v0.0.1-rc1-kernel"))
        assertFalse(AppUpdater.isAppReleaseTag("ocr-v1.0.0"))
    }
}
