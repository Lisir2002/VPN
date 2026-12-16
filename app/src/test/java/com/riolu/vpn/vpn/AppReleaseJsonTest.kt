package com.riolu.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppReleaseJsonTest {

    @Test
    fun 版本信息存成JSON再读回来保持一致() {
        val release = AppRelease(
            tag = "v0.0.1-rc45",
            name = "v0.0.1-rc45",
            body = "更新说明",
            publishedAt = 1_797_000_000_000L,
            prerelease = true,
            apkUrl = "https://github.com/Lisir2002/VPN/releases/download/v0.0.1-rc45/app-release.apk",
            apkSize = 12_345_678L,
            apkDigest = "sha256:" + "a".repeat(64),
        )
        val restored = AppRelease.fromJson(release.toJson())
        assertEquals(release, restored)
    }

    @Test
    fun 版本信息残缺时返回空() {
        assertNull(AppRelease.fromJson("{}"))
        assertNull(AppRelease.fromJson("not json"))
    }
}
