package com.riolu.vpn.vpn

import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class AppDownloaderVerifyTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun file(content: String): File =
        folder.newFile().apply { writeBytes(content.toByteArray()) }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }

    private fun release(size: Long, digest: String?): AppRelease = AppRelease(
        tag = "v0.0.1-rc36",
        name = "v0.0.1-rc36",
        body = "",
        publishedAt = 0L,
        prerelease = true,
        apkUrl = "https://example.com/app-release.apk",
        apkSize = size,
        apkDigest = digest?.let { "sha256:$it" },
    )

    @Test
    fun 摘要匹配且长度一致时通过() {
        val apk = file("installer")
        AppDownloader.verify(apk, release(apk.length(), sha256(apk)))
    }

    @Test
    fun 摘要缺失时拒绝安装() {
        val apk = file("installer")
        assertThrows(IOException::class.java) {
            AppDownloader.verify(apk, release(apk.length(), null))
        }
    }

    @Test
    fun 摘要格式非法时拒绝安装() {
        val apk = file("installer")
        assertThrows(IOException::class.java) {
            AppDownloader.verify(apk, release(apk.length(), "abc123"))
        }
        assertThrows(IOException::class.java) {
            AppDownloader.verify(apk, release(apk.length(), "z".repeat(64)))
        }
    }

    @Test
    fun 长度不符时拒绝安装() {
        val apk = file("installer")
        assertThrows(IOException::class.java) {
            AppDownloader.verify(apk, release(apk.length() + 1, sha256(apk)))
        }
    }

    @Test
    fun 摘要不符时拒绝安装() {
        val apk = file("installer")
        assertThrows(IOException::class.java) {
            AppDownloader.verify(apk, release(apk.length(), "0".repeat(64)))
        }
    }
}
