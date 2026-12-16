package com.riolu.vpn.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class TarReaderTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun 解包文件目录符号链接硬链接与长文件名() {
        val longPath = "./usr/share/" + "a".repeat(120) + "/deep.txt"
        val tar = buildTar(
            listOf(
                Entry("./bin/", "0000755", '5'),
                Entry("./bin/busybox", "0000755", '0', payload = "bb".toByteArray()),
                Entry("./bin/sh", "0000777", '2', link = "/bin/busybox"),
                Entry("./bin/ash", "0000755", '1', link = "./bin/busybox"),
                Entry("./lib/libz.so.1", "0000777", '2', link = "libz.so.1.4"),
                Entry("./lib/libz.so.1.4", "0000644", '0', payload = "libz".toByteArray()),
                Entry("././@LongLink", "0000644", 'L', payload = longPath.toByteArray()),
                Entry("./placeholder", "0000644", '0', payload = "hi".toByteArray()),
            ),
        )
        val target = temp.newFolder("rootfs")

        val count = TarReader.extract(ByteArrayInputStream(tar), target)

        assertEquals(3, count)
        assertEquals("bb", File(target, "bin/busybox").readText())
        // 符号链接目标来自头部 linkname 字段，条目内容为空也不会出错
        val sh = File(target, "bin/sh").toPath()
        assertTrue(Files.isSymbolicLink(sh))
        assertEquals("/bin/busybox", Files.readSymbolicLink(sh).toString())
        val libLink = File(target, "lib/libz.so.1").toPath()
        assertTrue(Files.isSymbolicLink(libLink))
        assertEquals("libz.so.1.4", Files.readSymbolicLink(libLink).toString())
        // 硬链接指向已解出的文件
        assertEquals("bb", File(target, "bin/ash").readText())
        // GNU 长文件名作用于下一个条目
        assertEquals("hi", File(target, longPath.removePrefix("./")).readText())
    }

    @Test
    fun 空链接目标与越界硬链接直接跳过() {
        val tar = buildTar(
            listOf(
                Entry("./bad-link", "0000777", '2', link = ""),
                Entry("./bad-hard", "0000755", '1', link = "../etc/passwd"),
                Entry("./ok.txt", "0000644", '0', payload = "ok".toByteArray()),
            ),
        )
        val target = temp.newFolder("rootfs2")

        val count = TarReader.extract(ByteArrayInputStream(tar), target)

        assertEquals(1, count)
        assertTrue(File(target, "ok.txt").isFile)
        assertTrue(!Files.exists(File(target, "bad-link").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(!Files.exists(File(target, "bad-hard").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
    }

    private class Entry(
        val name: String,
        val mode: String,
        val type: Char,
        val link: String = "",
        val payload: ByteArray = ByteArray(0),
    )

    private fun buildTar(entries: List<Entry>): ByteArray {
        val out = ByteArrayOutputStream()
        for (entry in entries) {
            val header = ByteArray(512)
            put(header, 0, 100, entry.name)
            put(header, 100, 8, entry.mode)
            put(header, 124, 12, java.lang.Long.toOctalString(entry.payload.size.toLong()))
            header[156] = entry.type.code.toByte()
            put(header, 157, 100, entry.link)
            out.write(header)
            if (entry.payload.isNotEmpty()) {
                out.write(entry.payload)
                val padding = (512 - entry.payload.size % 512) % 512
                if (padding > 0) out.write(ByteArray(padding))
            }
        }
        // 归档结尾的两个全零块
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    private fun put(block: ByteArray, offset: Int, length: Int, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= length) { "字段过长：$text" }
        System.arraycopy(bytes, 0, block, offset, bytes.size)
    }
}
