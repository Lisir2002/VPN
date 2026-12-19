package com.riolu.vpn.linux

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * 极简 tar 解包器。
 *
 * rootfs 以 tar.gz 下发，解开后要保留可执行位与符号链接：
 * Alpine 的 /bin/sh 指向 /bin/busybox，少了符号链接或执行位，
 * proot 里的 shell 就起不来。
 *
 * 安全约束：所有写入都先解析真实路径，确认仍落在目标目录内才落盘，
 * 防止压缩包用符号链接把后续条目引到目录外；正文按块流式拷贝，
 * 单条目与整包都有体积上限，避免损坏或恶意包撑爆内存与磁盘。
 */
internal object TarReader {

    private const val BLOCK = 512

    /** 可执行位的三个位：属主、属组、其它 */
    private const val EXEC_BITS = 0b001_001_001

    /** 其它用户的写权限位：只有原本就对所有人可写的目录（如 /tmp）才放开 */
    private const val OTHER_WRITE_BIT = 0b000_010

    /** 单个文件条目允许的最大字节数 */
    internal const val MAX_ENTRY_BYTES = 256L * 1024 * 1024

    /** 整包解出的总字节上限 */
    internal const val MAX_TOTAL_BYTES = 1024L * 1024 * 1024

    /** 长文件名与 pax 元数据条目的最大字节数 */
    private const val MAX_META_BYTES = 1024 * 1024

    /** 解包到 [target]，返回解出的文件数 */
    fun extract(input: InputStream, target: File): Int {
        val root = target.canonicalFile
        val rootPath = root.toPath()
        var count = 0
        var totalBytes = 0L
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
            if (size < 0L || size > MAX_ENTRY_BYTES) {
                throw IOException("压缩包条目体积异常：" + size)
            }
            when (type) {
                'L' -> {
                    val payload = readPayloadBytes(input, size)
                    longName = String(payload).trimEnd('\u0000')
                    continue
                }

                'x', 'g' -> {
                    val payload = readPayloadBytes(input, size)
                    paxPath = parsePaxPath(payload) ?: paxPath
                    continue
                }
            }

            // 拒绝带上一级目录或绝对路径的条目，防止压缩包把文件写到 rootfs 之外
            val cleaned = cleanName(name)
            if (cleaned == null) {
                skipPayload(input, size)
                continue
            }
            totalBytes += size
            if (totalBytes > MAX_TOTAL_BYTES) {
                throw IOException("压缩包解压后体积超过上限")
            }
            val outFile = File(root, cleaned)
            when (type) {
                '5' -> {
                    if (!parentInside(root, rootPath, outFile)) {
                        skipPayload(input, size)
                        continue
                    }
                    // 同名符号链接先删掉，避免把目录权限改到链接指向的位置
                    deleteIfSymlink(outFile)
                    outFile.mkdirs()
                    // 目录保持其他用户可读可执行，兼容独立进程布局与历史 rootfs 权限
                    outFile.setReadable(true, false)
                    outFile.setExecutable(true, false)
                    if (header.mode and OTHER_WRITE_BIT != 0) {
                        outFile.setWritable(true, false)
                    }
                    skipPayload(input, size)
                }

                '2' -> {
                    // 符号链接：目标在头部 linkname 字段（条目内容为空），
                    // 原样保留（如 /bin/busybox 或相对路径），由 proot 在 guest 根里解析；
                    // 宿主侧不会顺着它写文件，因为所有写入前都做过真实路径校验
                    val link = header.linkName
                    if (link.isEmpty() || !parentInside(root, rootPath, outFile)) {
                        skipPayload(input, size)
                        continue
                    }
                    runCatching {
                        Files.deleteIfExists(outFile.toPath())
                        Files.createSymbolicLink(outFile.toPath(), Paths.get(link))
                    }
                    skipPayload(input, size)
                }

                '1' -> {
                    // 硬链接：目标同样在头部 linkname 字段，目标已在前面解出且必须仍在 rootfs 内
                    val link = cleanName(header.linkName)
                    val source = if (link == null) null else File(root, link)
                    if (source == null || !parentInside(root, rootPath, outFile) ||
                        !source.canonicalFile.toPath().startsWith(rootPath)
                    ) {
                        skipPayload(input, size)
                        continue
                    }
                    runCatching {
                        Files.deleteIfExists(outFile.toPath())
                        Files.createLink(outFile.toPath(), source.toPath())
                    }
                    skipPayload(input, size)
                }

                '0', '\u0000' -> {
                    if (size <= 0L || !parentInside(root, rootPath, outFile)) {
                        skipPayload(input, size)
                        continue
                    }
                    // 目标位置若已存在符号链接，先删链接本身，避免写入跟随到目录外
                    deleteIfSymlink(outFile)
                    FileOutputStream(outFile).use { output ->
                        copyPayload(input, size, output)
                    }
                    if (header.mode and EXEC_BITS != 0) {
                        outFile.setExecutable(true, false)
                    }
                    outFile.setReadable(true, false)
                    count++
                }

                else -> skipPayload(input, size)
            }
        }
        return count
    }

    /** 去掉 ./ 前缀；空路径、绝对路径与含 .. 的路径一律拒绝 */
    private fun cleanName(name: String): String? {
        val cleaned = name.removePrefix("./")
        if (cleaned.isEmpty() || cleaned == ".") return null
        if (cleaned.startsWith("/") || cleaned.split("/").contains("..")) return null
        return cleaned
    }

    /**
     * 确认要写入的条目父目录真实路径仍在 rootfs 内。
     * 父目录实际解析到符号链接指向的目录时也能拦下来。
     */
    private fun parentInside(root: File, rootPath: Path, outFile: File): Boolean {
        val parent = outFile.parentFile ?: return false
        // 先找最近的已存在祖先确认真实路径在 rootfs 内，再补建缺失的目录，
        // 避免 mkdirs 顺着已有的符号链接在 rootfs 外建目录
        var probe: File? = parent
        while (probe != null && !probe.exists()) probe = probe.parentFile
        if (probe == null) return false
        val canonicalExisting = runCatching { probe.canonicalFile.toPath() }.getOrNull() ?: return false
        if (!canonicalExisting.startsWith(rootPath)) return false
        if (!parent.exists() && !parent.mkdirs()) return false
        val canonicalParent = runCatching { parent.canonicalFile.toPath() }.getOrNull() ?: return false
        if (!canonicalParent.startsWith(rootPath)) return false
        // 条目本身在写入前若已经是指向 rootfs 外的符号链接，也不允许
        if (Files.isSymbolicLink(outFile.toPath())) return false
        return true
    }

    private fun deleteIfSymlink(file: File) {
        runCatching {
            if (Files.isSymbolicLink(file.toPath())) Files.deleteIfExists(file.toPath())
        }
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

    /** 读出元数据条目的内容（体积受限）并跳过块对齐的填充 */
    private fun readPayloadBytes(input: InputStream, size: Long): ByteArray {
        if (size <= 0) return ByteArray(0)
        if (size > MAX_META_BYTES) {
            throw IOException("压缩包元数据条目过大：" + size)
        }
        val data = ByteArray(size.toInt())
        var read = 0
        while (read < data.size) {
            val count = input.read(data, read, data.size - read)
            if (count <= 0) break
            read += count
        }
        skipPadding(input, size)
        return data
    }

    /** 把文件正文按块流式写到输出，并消费掉块对齐的填充 */
    private fun copyPayload(input: InputStream, size: Long, output: OutputStream) {
        var remaining = size
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val want = minOf(buffer.size.toLong(), remaining).toInt()
            val count = input.read(buffer, 0, want)
            if (count <= 0) throw IOException("压缩包内容意外结束")
            output.write(buffer, 0, count)
            remaining -= count
        }
        skipPadding(input, size)
    }

    /** 跳过不需要保留的条目正文与填充 */
    private fun skipPayload(input: InputStream, size: Long) {
        var remaining = size
        val buffer = ByteArray(8 * 1024)
        while (remaining > 0) {
            val want = minOf(buffer.size.toLong(), remaining).toInt()
            val count = input.read(buffer, 0, want)
            if (count <= 0) break
            remaining -= count
        }
        skipPadding(input, size)
    }

    private fun skipPadding(input: InputStream, size: Long) {
        val padding = (BLOCK - (size % BLOCK)) % BLOCK
        if (padding <= 0) return
        var skip = padding.toInt()
        val sink = ByteArray(1)
        while (skip > 0) {
            val count = input.read(sink, 0, 1)
            if (count <= 0) break
            skip -= count
        }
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