package com.riolu.vpn.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files

class TarReaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun 正常解出目录文件与符号链接() {
        val bytes = tar {
            dir("bin")
            file("bin/hello.txt", "hello".toByteArray(), mode = 0b110_100_100)
            file("bin/tool", "#!/bin/sh\n".toByteArray(), mode = 0b111_101_101)
            symlink("bin/sh", "/bin/tool")
        }
        val target = temp.newFolder("rootfs")

        val count = TarReader.extract(bytes.inputStream(), target)

        assertEquals(2, count)
        assertEquals("hello", File(target, "bin/hello.txt").readText())
        val tool = File(target, "bin/tool")
        assertTrue(tool.canExecute())
        val link = File(target, "bin/sh").toPath()
        assertTrue(Files.isSymbolicLink(link))
        assertEquals("/bin/tool", Files.readSymbolicLink(link).toString())
    }

    @Test
    fun 符号链接不能把后续文件引出解包目录() {
        val outside = temp.newFolder("outside")
        val bytes = tar {
            symlink("escape", outside.absolutePath)
            file("escape/pwned.txt", "pwned".toByteArray())
            symlink("rel", "../outside")
            file("rel/pwned2.txt", "pwned".toByteArray())
        }
        val target = temp.newFolder("rootfs")

        TarReader.extract(bytes.inputStream(), target)

        assertFalse(File(outside, "pwned.txt").exists())
        assertFalse(File(outside, "pwned2.txt").exists())
    }

    @Test
    fun 已存在的符号链接不会被当普通文件写入() {
        val outside = temp.newFolder("outside")
        val target = temp.newFolder("rootfs")
        val victim = File(outside, "victim.txt").apply { writeText("original") }
        Files.createSymbolicLink(File(target, "link").toPath(), victim.toPath())
        val bytes = tar {
            file("link", "overwritten".toByteArray())
        }

        TarReader.extract(bytes.inputStream(), target)

        assertEquals("original", victim.readText())
    }

    @Test
    fun 带上一级目录的路径被跳过() {
        val bytes = tar {
            file("../evil.txt", "bad".toByteArray())
            file("ok.txt", "ok".toByteArray())
        }
        val target = temp.newFolder("rootfs")

        val count = TarReader.extract(bytes.inputStream(), target)

        assertEquals(1, count)
        assertFalse(File(target.parentFile, "evil.txt").exists())
        assertEquals("ok", File(target, "ok.txt").readText())
    }

    @Test
    fun 超过单条目上限的条目被拒绝() {
        val bytes = tar {
            header("huge.bin", TarReader.MAX_ENTRY_BYTES + 1L, '0')
        }
        val target = temp.newFolder("rootfs")

        var threw = false
        try {
            TarReader.extract(bytes.inputStream(), target)
        } catch (error: IOException) {
            threw = true
        }

        assertTrue(threw)
    }

    @Test
    fun 硬链接目标必须在解包目录内() {
        val outside = temp.newFolder("outside")
        val secret = File(outside, "secret.txt").apply { writeText("secret") }
        val bytes = tar {
            hardlink("steal.txt", secret.absolutePath)
        }
        val target = temp.newFolder("rootfs")

        TarReader.extract(bytes.inputStream(), target)

        assertFalse(File(target, "steal.txt").exists())
    }

    private fun tar(build: TarBuilder.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        TarBuilder(out).apply(build).finish()
        return out.toByteArray()
    }

    private class TarBuilder(private val out: ByteArrayOutputStream) {
        fun dir(name: String) = header(name, 0L, '5', mode = 0b111_101_101)

        fun file(name: String, data: ByteArray, mode: Int = 0b110_100_100) {
            header(name, data.size.toLong(), '0', mode = mode)
            out.write(data)
            pad(data.size.toLong())
        }

        fun symlink(name: String, target: String) = header(name, 0L, '2', link = target)

        fun hardlink(name: String, target: String) = header(name, 0L, '1', link = target)

        /** 只写头与原样的数量：用于测试超限条目，不写正文 */
        fun header(
            name: String,
            size: Long,
            type: Char,
            mode: Int = 0b110_100_100,
            link: String = "",
        ) {
            val block = ByteArray(512)
            put(block, 0, 100, name)
            put(block, 100, 8, String.format("%07o", mode))
            put(block, 124, 12, String.format("%011o", size))
            block[156] = type.code.toByte()
            put(block, 157, 100, link)
            put(block, 257, 6, "ustar")
            put(block, 263, 2, "00")
            out.write(block)
        }

        fun finish() {
            out.write(ByteArray(1024))
        }

        private fun pad(size: Long) {
            val padding = ((512 - (size % 512)) % 512).toInt()
            if (padding > 0) out.write(ByteArray(padding))
        }

        private fun put(block: ByteArray, offset: Int, length: Int, value: String) {
            val bytes = value.toByteArray(Charsets.US_ASCII)
            System.arraycopy(bytes, 0, block, offset, minOf(bytes.size, length))
        }
    }
}
