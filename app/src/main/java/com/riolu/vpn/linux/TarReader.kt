package com.riolu.vpn.linux

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Paths

/**
 * 极简 tar 解包器。
 *
 * rootfs 以 tar.gz 下发，解开后要保留可执行位与符号链接：
 * Alpine 的 /bin/sh 指向 /bin/busybox，少了符号链接或执行位，
 * proot 里的 shell 就起不来。
 */
internal object TarReader {

    private const val BLOCK = 512

    /** 可执行位的三个位：属主、属组、其它 */
    private const val EXEC_BITS = 0b001_001_001

    /** 其它用户的写权限位：只有原本就对所有人可写的目录（如 /tmp）才放开 */
    private const val OTHER_WRITE_BIT = 0b000_010

    /** 解包到 [target]，返回解出的文件数 */
    fun extract(input: InputStream, target: File): Int {
        var count = 0
        var longName: String? = null
        var paxPath: String? = null
        while (true) {
            val header = readBlock(input) ?: break
            if (longName != null || paxPath != null) {
                header.name = longName ?: paxPath ?: header.name
            }
            longName = null
            paxPath = null
            val name = header.name
            val size = header.size
            val type = header.type
            val payload = readPayload(input, size)
            when (type) {
                'L' -> {
                    longName = String(payload).trimEnd('\u0000')
                    continue
                }

                'x', 'g' -> {
                    paxPath = parsePaxPath(payload) ?: paxPath
                    continue
                }
            }
            // 拒绝带上一级目录或绝对路径的条目，防止压缩包把文件写到 rootfs 之外
            val cleaned = name.removePrefix("./")
            if (cleaned.isEmpty() || cleaned == ".") {
                continue
            }
            if (cleaned.startsWith("/") || cleaned.split("/").contains("..")) {
                continue
            }
            val outFile = File(target, cleaned)
            when (type) {
                '5' -> {
                    outFile.mkdirs()
                    // 隔离进程拿着另一个 uid，目录必须允许它进入和读取
                    outFile.setReadable(true, false)
                    outFile.setExecutable(true, false)
                    if (header.mode and OTHER_WRITE_BIT != 0) {
                        outFile.setWritable(true, false)
                    }
                }

                '2' -> {
                    // 符号链接：目标在头部 linkname 字段（条目内容为空），
                    // 原样保留（如 /bin/busybox 或相对路径），由 proot 在 guest 根里解析
                    val link = header.linkName
                    if (link.isEmpty()) continue
                    outFile.parentFile?.mkdirs()
                    runCatching {
                        Files.deleteIfExists(outFile.toPath())
                        Files.createSymbolicLink(outFile.toPath(), Paths.get(link))
                    }
                }

                '1' -> {
                    // 硬链接：目标同样在头部 linkname 字段，目标已在前面解出，直接建链接
                    val link = header.linkName.removePrefix("./")
                    if (link.isEmpty() || link.startsWith("/") || link.split("/").contains("..")) continue
                    outFile.parentFile?.mkdirs()
                    val source = File(target, link)
                    runCatching {
                        Files.deleteIfExists(outFile.toPath())
                        Files.createLink(outFile.toPath(), source.toPath())
                    }
                }

                else -> {
                    if (size <= 0) {
                        outFile.parentFile?.mkdirs()
                        continue
                    }
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { output ->
                        output.write(payload)
                    }
                    if (header.mode and EXEC_BITS != 0) {
                        outFile.setExecutable(true, false)
                    }
                    outFile.setReadable(true, false)
                    count++
                }
            }
        }
        return count
    }

    /** 一个 tar 头 */
    private class Header(
        var name: String,
        val size: Long,
        val mode: Int,
        val type: Char,
        val linkName: String,
    )

    /** 读一个 512 字节的头；遇到全零块就跳过继续读 */
    private fun readBlock(input: InputStream): Header? {
        while (true) {
            val block = ByteArray(BLOCK)
            var read = 0
            while (read < BLOCK) {
                val count = input.read(block, read, BLOCK - read)
                if (count <= 0) return null
                read += count
            }
            if (block.all { it == 0.toByte() }) continue
            val name = field(block, 0, 100)
            val mode = field(block, 100, 8).toIntOrNull(8) ?: 0
            val size = field(block, 124, 12).trim().toLongOrNull(8) ?: 0L
            val type = block[156].toInt().toChar()
            val linkName = field(block, 157, 100)
            val prefix = field(block, 345, 155)
            val full = if (prefix.isEmpty()) name else prefix.trimEnd('\u0000') + "/" + name
            return Header(full.trimEnd('\u0000'), size, mode, type, linkName)
        }
    }

    /** 读出内容并跳过块对齐的填充 */
    private fun readPayload(input: InputStream, size: Long): ByteArray {
        if (size <= 0) return ByteArray(0)
        val data = ByteArray(size.toInt())
        var read = 0
        while (read < data.size) {
            val count = input.read(data, read, data.size - read)
            if (count <= 0) break
            read += count
        }
        val padding = (BLOCK - (data.size % BLOCK)) % BLOCK
        if (padding > 0) {
            var skip = padding
            val sink = ByteArray(1)
            while (skip > 0) {
                val count = input.read(sink, 0, minOf(skip, 1))
                if (count <= 0) break
                skip -= count
            }
        }
        return data
    }

    /** 取定长字段并去掉尾部空字符 */
    private fun field(block: ByteArray, offset: Int, length: Int): String {
        val end = (offset until offset + length).firstOrNull { block[it] == 0.toByte() } ?: (offset + length)
        return String(block, offset, end - offset).trimEnd('\u0000', ' ')
    }

    /** 解析 pax 头里的 path 字段 */
    private fun parsePaxPath(payload: ByteArray): String? {
        val text = String(payload)
        var index = 0
        while (index < text.length) {
            val space = text.indexOf(' ', index)
            if (space <= 0) return null
            val length = text.substring(index, space).toIntOrNull() ?: return null
            if (length <= 0 || index + length > text.length) return null
            val record = text.substring(space + 1, index + length)
            if (record.startsWith("path=")) return record.removePrefix("path=").trimEnd('\n')
            index += length
        }
        return null
    }
}
