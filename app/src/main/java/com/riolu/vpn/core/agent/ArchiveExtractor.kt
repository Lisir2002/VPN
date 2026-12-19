package com.riolu.vpn.core.agent

import com.riolu.vpn.core.agent.text.TextNormalizer
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * ZIP 压缩包附件的清单检查与单文件选择性提取，纯 JDK 实现。
 *
 * 清单先行：按魔数/内容判定每个条目是目录、文本、二进制或未判定（超出单条上限等），
 * 文本条目给出大小与总行数，二进制不进入正文流；单文件提取复用 TextNormalizer 的编码探测与
 * 二进制识别，并按 document_extract 的行号/分页/错误码约定返回。
 */
object ArchiveExtractor {

    const val MAX_MANIFEST_ENTRIES = 2000
    const val MAX_ENTRY_BYTES = 2L * 1024 * 1024
    const val MAX_TOTAL_SCAN_BYTES = 32L * 1024 * 1024
    const val MAX_TEXT_CHARS = DocumentBodyExtractor.FULL_TEXT_LIMIT
    const val MANIFEST_PAGE_LIMIT = 200
    private const val HEADER_BYTES = 32

    data class EntryInfo(
        val path: String,
        val size: Long,
        val kind: String,
        val lines: Int = 0,
        val note: String = "",
    )

    data class Manifest(
        val entries: List<EntryInfo>,
        val totalCount: Int,
        val dirCount: Int,
        val textCount: Int,
        val binaryCount: Int,
        val otherCount: Int,
        val totalUncompressed: Long,
        val officeFormat: String = "",
        val errorCode: String = "",
        val error: String = "",
    )

    data class EntryResult(
        val path: String,
        val kind: String,
        val size: Long,
        val text: String? = null,
        val totalLines: Int = 0,
        val charset: String = "UTF-8",
        val language: String = "text",
        val notes: List<String> = emptyList(),
        val truncated: Boolean = false,
        val magicLabel: String = "",
        val magicHex: String = "",
        val dimensions: String = "",
        val binaryReason: String = "",
        val errorCode: String = "",
        val error: String = "",
    )

    /** 列出压缩包清单；不产出正文，二进制与目录只记录元信息，文本条目统计总行数 */
    fun inspect(file: File): Manifest {
        val zip = runCatching { ZipFile(file) }.getOrElse { error ->
            return failedManifest(
                DocumentBodyExtractor.ERR_CORRUPT,
                "检测到：文件无法作为 ZIP 容器打开。\n原因：" + (error.message ?: "无法打开") + "\n" +
                    "建议：确认文件是有效的 ZIP；tar/gz/7z 等格式当前不支持在线清单，请先 attachment_import 解压到工作区再查看。",
            )
        }
        zip.use { archive ->
            val rawEntries = runCatching { archive.entries().toList() }.getOrElse { error ->
                return failedManifest(
                    DocumentBodyExtractor.ERR_CORRUPT,
                    "检测到：读取压缩包条目失败。\n原因：" + (error.message ?: "条目异常") + "\n建议：确认文件未损坏后重新上传。",
                )
            }
            for (entry in rawEntries) {
                if (isUnsafeName(entry.name)) {
                    return failedManifest(
                        DocumentBodyExtractor.ERR_CORRUPT,
                        "检测到：压缩包包含越界路径条目 " + entry.name + "，已按安全策略拒绝解析。\n" +
                            "建议：确认文件来源；正常压缩包不会包含 ../ 或绝对路径条目。",
                    )
                }
            }
            val names = rawEntries.map { normalizeName(it.name) }.toSet()
            val officeFormat = detectOfficeFormat(archive, names)
            val entries = mutableListOf<EntryInfo>()
            var dirCount = 0
            var textCount = 0
            var binaryCount = 0
            var otherCount = 0
            var totalUncompressed = 0L
            var scannedBytes = 0L
            for (entry in rawEntries.take(MAX_MANIFEST_ENTRIES)) {
                val path = normalizeName(entry.name)
                val size = entry.size.coerceAtLeast(0L)
                totalUncompressed += size
                if (entry.isDirectory || path.endsWith("/")) {
                    dirCount++
                    entries += EntryInfo(path, size, "dir")
                    continue
                }
                val header = readHeader(archive, entry)
                val magic = magicLabel(header)
                if (magic != null) {
                    binaryCount++
                    entries += EntryInfo(path, size, "binary", 0, magic)
                    continue
                }
                if (size > MAX_ENTRY_BYTES) {
                    otherCount++
                    entries += EntryInfo(
                        path, size, "other", 0,
                        "超过单条读取上限 " + DocumentExtractView.formatBytes(MAX_ENTRY_BYTES) + "，未判定内容",
                    )
                    continue
                }
                if (scannedBytes + size > MAX_TOTAL_SCAN_BYTES) {
                    otherCount++
                    entries += EntryInfo(path, size, "other", 0, "超过清单扫描预算，未判定内容")
                    continue
                }
                val bytes = readEntryBytes(archive, entry, MAX_ENTRY_BYTES)
                if (bytes == null) {
                    otherCount++
                    entries += EntryInfo(path, size, "other", 0, "读取条目失败")
                    continue
                }
                scannedBytes += bytes.size
                if (bytes.isEmpty()) {
                    textCount++
                    entries += EntryInfo(path, 0L, "text", 0, "空文件")
                    continue
                }
                val binary = TextNormalizer.detectBinary(bytes)
                if (!binary.readable) {
                    binaryCount++
                    entries += EntryInfo(path, size, "binary", 0, binary.reason)
                    continue
                }
                val normalized = TextNormalizer.normalize(bytes, path, Int.MAX_VALUE)
                if (normalized.text.isEmpty() && normalized.totalLines == 0) {
                    binaryCount++
                    entries += EntryInfo(path, size, "binary", 0, normalized.notes.joinToString("；").ifBlank { "不是可读文本" })
                    continue
                }
                textCount++
                entries += EntryInfo(path, size, "text", normalized.totalLines, "编码 " + normalized.charset)
            }
            return Manifest(
                entries = entries,
                totalCount = rawEntries.size,
                dirCount = dirCount,
                textCount = textCount,
                binaryCount = binaryCount,
                otherCount = otherCount,
                totalUncompressed = totalUncompressed,
                officeFormat = officeFormat,
            )
        }
    }

    /** 读取压缩包内单个文本条目；二进制条目返回元信息，不返回正文 */
    fun readEntry(file: File, requestedPath: String): EntryResult {
        val normalizedPath = normalizeRequestedPath(requestedPath)
            ?: return failedEntry(
                requestedPath, DocumentBodyExtractor.ERR_INVALID_PATH,
                "检测到：条目路径 " + requestedPath + " 不合法（不能是绝对路径或包含 ..）。\n" +
                    "建议：传压缩包清单里的相对路径，例如 src/main.py。",
            )
        val zip = runCatching { ZipFile(file) }.getOrElse { error ->
            return failedEntry(
                normalizedPath, DocumentBodyExtractor.ERR_CORRUPT,
                "检测到：文件无法作为 ZIP 容器打开。\n原因：" + (error.message ?: "无法打开") + "\n建议：确认文件未损坏后重新上传。",
            )
        }
        zip.use { archive ->
            val entry = archive.getEntry(normalizedPath)
                ?: archive.entries().asSequence().firstOrNull { normalizeName(it.name) == normalizedPath }
                ?: return failedEntry(
                    normalizedPath, DocumentBodyExtractor.ERR_NOT_FOUND,
                    "检测到：压缩包内没有条目 " + normalizedPath + "。\n" +
                        "建议：先用 document_extract(id=...) 或 attachment_inspect 查看压缩包清单，再用清单里的相对路径传 file。",
                )
            if (entry.isDirectory || normalizeName(entry.name).endsWith("/")) {
                return failedEntry(
                    normalizedPath, DocumentBodyExtractor.ERR_INVALID_PATH,
                    "检测到：" + normalizedPath + " 是目录而不是文件。\n建议：在清单中选择具体的文本文件路径。",
                )
            }
            val size = entry.size.coerceAtLeast(0L)
            if (size > MAX_ENTRY_BYTES) {
                return failedEntry(
                    normalizedPath, DocumentBodyExtractor.ERR_UNSUPPORTED,
                    "检测到：条目 " + normalizedPath + " 大小 " + DocumentExtractView.formatBytes(size) +
                        "，超过单条读取上限 " + DocumentExtractView.formatBytes(MAX_ENTRY_BYTES) + "。\n" +
                        "建议：先用 attachment_import 解压到工作区，再用 read_file 分页读取。",
                )
            }
            val bytes = readEntryBytes(archive, entry, MAX_ENTRY_BYTES)
                ?: return failedEntry(
                    normalizedPath, DocumentBodyExtractor.ERR_CORRUPT,
                    "检测到：读取条目 " + normalizedPath + " 失败（可能已损坏或超过上限）。\n" +
                        "建议：确认压缩包完整后重试，或先 attachment_import 解压到工作区。",
                )
            val header = if (bytes.size > HEADER_BYTES) bytes.copyOf(HEADER_BYTES) else bytes
            val magic = magicLabel(header)
            if (magic != null) {
                return binaryEntry(normalizedPath, size, bytes, header, magic, magic)
            }
            if (bytes.isEmpty()) {
                return EntryResult(
                    path = normalizedPath,
                    kind = "text",
                    size = 0L,
                    text = "",
                    totalLines = 0,
                    charset = "UTF-8",
                    notes = listOf("空文件"),
                )
            }
            val binary = TextNormalizer.detectBinary(bytes)
            if (!binary.readable) {
                return binaryEntry(normalizedPath, size, bytes, header, "", binary.reason)
            }
            val normalized = TextNormalizer.normalize(bytes, normalizedPath, Int.MAX_VALUE)
            if (normalized.text.isEmpty() && normalized.totalLines == 0) {
                val reason = normalized.notes.joinToString("；").ifBlank { "不是可读文本" }
                return binaryEntry(normalizedPath, size, bytes, header, "", reason)
            }
            val totalLines = normalized.totalLines
            val truncated = normalized.text.length > MAX_TEXT_CHARS
            val text = if (truncated) normalized.text.take(MAX_TEXT_CHARS) else normalized.text
            return EntryResult(
                path = normalizedPath,
                kind = "text",
                size = size,
                text = text,
                totalLines = totalLines,
                charset = normalized.charset,
                language = normalized.language,
                notes = normalized.notes,
                truncated = truncated,
            )
        }
    }

    private fun binaryEntry(
        path: String,
        size: Long,
        bytes: ByteArray,
        header: ByteArray,
        magic: String,
        reason: String,
    ): EntryResult {
        val label = magic.ifBlank { magicLabel(header).orEmpty() }
        return EntryResult(
            path = path,
            kind = "binary",
            size = size,
            magicLabel = label,
            magicHex = header.joinToString(" ") { String.format("%02X", it.toInt() and 0xFF) },
            dimensions = imageDimensions(bytes),
            binaryReason = reason,
        )
    }

    /** 二进制条目的元信息输出（不输出正文） */
    fun renderBinaryInfo(result: EntryResult): String {
        val builder = StringBuilder()
        builder.append("[二进制条目]\n")
        builder.append("路径：").append(result.path).append("\n")
        builder.append("大小：").append(DocumentExtractView.formatBytes(result.size)).append("\n")
        if (result.magicLabel.isNotBlank()) builder.append("类型：").append(result.magicLabel).append("\n")
        if (result.magicHex.isNotBlank()) builder.append("魔数：").append(result.magicHex).append("\n")
        if (result.dimensions.isNotBlank()) builder.append("尺寸：").append(result.dimensions).append("\n")
        if (result.binaryReason.isNotBlank()) builder.append("判定：").append(result.binaryReason).append("\n")
        builder.append("说明：二进制内容未输出，避免占用正文额度；如需查看内容，请用 attachment_import 解压到工作区后用 image_slice 或对应工具处理。")
        return builder.toString()
    }

    /** 分页渲染压缩包清单（offset/limit 以条目为单位，1 起始） */
    fun renderManifestPage(
        manifest: Manifest,
        displayName: String,
        sizeBytes: Long,
        offset: Int = 1,
        limit: Int = MANIFEST_PAGE_LIMIT,
    ): String {
        val safeLimit = limit.coerceIn(1, MANIFEST_PAGE_LIMIT)
        val entries = manifest.entries
        val start = offset.coerceAtLeast(1)
        if (entries.isEmpty()) {
            return manifestHeader(manifest, displayName) + "（压缩包内没有条目）\n---\n" +
                "条目：0 / " + manifest.totalCount + " · truncated: false（此处为条目数，不是文本行数）\n" +
                "源：" + displayName + "（zip, " + DocumentExtractView.formatBytes(sizeBytes) + "）"
        }
        if (start > entries.size) {
            return "offset=" + start + " 超出清单条目数（已列出 " + entries.size + " 个，共 " +
                manifest.totalCount + " 个条目），请把 offset 调到 1-" + entries.size + "。"
        }
        val end = minOf(start + safeLimit - 1, entries.size)
        val builder = StringBuilder()
        builder.append(manifestHeader(manifest, displayName))
        builder.append("---\n")
        for (index in start - 1 until end) {
            builder.append(entryLine(entries[index])).append("\n")
        }
        builder.append("---\n")
        val listTruncated = manifest.totalCount > entries.size || end < entries.size
        builder.append("条目：").append(start).append("–").append(end).append(" / ").append(manifest.totalCount)
            .append(" · truncated: ").append(listTruncated).append("（此处为条目数，不是文本行数）\n")
        builder.append("源：").append(displayName).append("（zip, ")
            .append(DocumentExtractView.formatBytes(sizeBytes)).append("）\n")
        if (manifest.totalCount > entries.size) {
            builder.append("说明：仅解析前 ").append(entries.size).append(" 个条目（共 ")
                .append(manifest.totalCount).append(" 个）；其余条目请先 attachment_import 解压到工作区查看。\n")
        }
        if (end < entries.size) {
            builder.append("续读：还有 ").append(entries.size - end)
                .append(" 个条目未列出，继续读取请传 offset=").append(end + 1).append("&limit=").append(safeLimit).append("\n")
        }
        return builder.toString().trimEnd()
    }

    /** 供附件产物 sidecar 写入的完整清单文本（最多展示已解析条目） */
    fun renderFullManifest(manifest: Manifest, displayName: String, sizeBytes: Long): String {
        val builder = StringBuilder()
        builder.append(manifestHeader(manifest, displayName))
        builder.append("---\n")
        manifest.entries.forEach { builder.append(entryLine(it)).append("\n") }
        builder.append("---\n")
        builder.append("条目：").append(manifest.entries.size).append(" / ").append(manifest.totalCount)
            .append(" · truncated: ").append(manifest.totalCount > manifest.entries.size)
            .append("（此处为条目数，不是文本行数）\n")
        builder.append("源：").append(displayName).append("（zip, ")
            .append(DocumentExtractView.formatBytes(sizeBytes)).append("）\n")
        return builder.toString().trimEnd()
    }

    private fun manifestHeader(manifest: Manifest, displayName: String): String {
        val builder = StringBuilder()
        builder.append("压缩包清单：").append(displayName).append("（共 ").append(manifest.totalCount)
            .append(" 个条目：目录 ").append(manifest.dirCount).append(" · 文本 ").append(manifest.textCount)
            .append(" · 二进制 ").append(manifest.binaryCount)
        if (manifest.otherCount > 0) builder.append(" · 未判定 ").append(manifest.otherCount)
        builder.append("）\n")
        if (manifest.officeFormat.isNotBlank()) {
            builder.append("提示：检测到这是 Office 包（office.").append(manifest.officeFormat)
                .append("），它实际是 Office 文档；请直接用 document_extract 按 Office 文档读取（会自动转交解析）。\n")
        }
        builder.append("读取提示：单文件用 document_extract(id=..., file=\"相对路径\", offset=1, limit=200) 分页读取；" +
            "二进制条目用 file= 只返回元信息；目录不提供内容。\n")
        return builder.toString()
    }

    /** 单条目展示行，供清单增量更新与 attachment_inspect 复用 */
    fun entryLine(entry: EntryInfo): String = when (entry.kind) {
        "dir" -> "- [目录] " + entry.path
        "text" -> "- [文本] " + entry.path + " · " + DocumentExtractView.formatBytes(entry.size) + " · " +
            entry.lines + " 行" + (if (entry.note.isNotBlank()) "（" + entry.note + "）" else "")
        "binary" -> "- [二进制] " + entry.path + " · " + DocumentExtractView.formatBytes(entry.size) +
            (if (entry.note.isNotBlank()) " · " + entry.note else "")
        else -> "- [未判定] " + entry.path + " · " + DocumentExtractView.formatBytes(entry.size) +
            (if (entry.note.isNotBlank()) " · " + entry.note else "")
    }

    private fun detectOfficeFormat(archive: ZipFile, names: Set<String>): String {
        if ("word/document.xml" in names) return "docx"
        if ("xl/workbook.xml" in names) return "xlsx"
        if ("ppt/presentation.xml" in names) return "pptx"
        if ("content.xml" in names && "mimetype" in names) {
            val mimeEntry = archive.getEntry("mimetype") ?: return ""
            val mime = readEntryBytes(archive, mimeEntry, 200L)?.toString(Charsets.UTF_8).orEmpty()
            return when {
                mime.contains("opendocument.text") -> "odt"
                mime.contains("opendocument.spreadsheet") -> "ods"
                mime.contains("opendocument.presentation") -> "odp"
                else -> ""
            }
        }
        return ""
    }

    private fun readHeader(archive: ZipFile, entry: ZipEntry): ByteArray {
        return runCatching {
            archive.getInputStream(entry).use { input ->
                val buffer = ByteArray(HEADER_BYTES)
                val read = input.read(buffer)
                if (read <= 0) ByteArray(0) else buffer.copyOf(read)
            }
        }.getOrDefault(ByteArray(0))
    }

    private fun readEntryBytes(archive: ZipFile, entry: ZipEntry, limit: Long): ByteArray? {
        return runCatching {
            archive.getInputStream(entry).use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > limit) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        }.getOrNull()
    }

    private fun magicLabel(header: ByteArray): String? {
        fun starts(prefix: ByteArray): Boolean {
            if (header.size < prefix.size) return false
            for (i in prefix.indices) if (header[i] != prefix[i]) return false
            return true
        }
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val ico = byteArrayOf(0x00, 0x00, 0x01, 0x00)
        val gif = "GIF8".toByteArray(Charsets.US_ASCII)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val bmp = "BM".toByteArray(Charsets.US_ASCII)
        val pdf = "%PDF".toByteArray(Charsets.US_ASCII)
        val zip = "PK".toByteArray(Charsets.US_ASCII)
        val gzip = byteArrayOf(0x1F, 0x8B.toByte())
        val rar = "Rar!".toByteArray(Charsets.US_ASCII)
        val sevenZip = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
        val elf = byteArrayOf(0x7F, 0x45, 0x4C, 0x46)
        val mp3 = "ID3".toByteArray(Charsets.US_ASCII)
        val ogg = "OggS".toByteArray(Charsets.US_ASCII)
        val flac = "fLaC".toByteArray(Charsets.US_ASCII)
        val wasm = byteArrayOf(0x00, 0x61, 0x73, 0x6D)
        val sqlite = "SQLite format 3".toByteArray(Charsets.US_ASCII)
        return when {
            starts(png) -> "PNG 图像"
            starts(ico) -> "ICO 图标"
            starts(gif) -> "GIF 图像"
            starts(jpeg) -> "JPEG 图像"
            starts(bmp) -> "BMP 图像"
            starts(pdf) -> "PDF 文档"
            starts(zip) -> "ZIP 容器"
            starts(gzip) -> "GZIP 数据"
            starts(rar) -> "RAR 压缩包"
            starts(sevenZip) -> "7Z 压缩包"
            starts(elf) -> "ELF 可执行文件"
            starts(mp3) -> "MP3 音频"
            starts(ogg) -> "OGG 音频"
            starts(flac) -> "FLAC 音频"
            starts(wasm) -> "WASM 模块"
            starts(sqlite) -> "SQLite 数据库"
            header.size >= 12 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp" -> "MP4/媒体文件"
            header.size >= 12 && String(header, 0, 4, Charsets.US_ASCII) == "RIFF" -> "RIFF 媒体文件"
            else -> null
        }
    }

    private fun imageDimensions(bytes: ByteArray): String {
        fun be16(offset: Int): Int = ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
        fun be32(offset: Int): Int = ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or (bytes[offset + 3].toInt() and 0xFF)
        fun le16(offset: Int): Int = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        fun le32(offset: Int): Int = (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        if (bytes.size >= 24 && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) {
            if (String(bytes, 12, 4, Charsets.US_ASCII) == "IHDR") {
                return be32(16).toString() + "x" + be32(20) + "（PNG）"
            }
        }
        if (bytes.size >= 22 && bytes[0] == 0x00.toByte() && bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x01.toByte() && bytes[3] == 0x00.toByte()
        ) {
            val width = (bytes[6].toInt() and 0xFF).let { if (it == 0) 256 else it }
            val height = (bytes[7].toInt() and 0xFF).let { if (it == 0) 256 else it }
            return width.toString() + "x" + height + "（ICO 首个图像）"
        }
        if (bytes.size >= 10 && String(bytes, 0, 4, Charsets.US_ASCII) == "GIF8") {
            return le16(6).toString() + "x" + le16(8) + "（GIF）"
        }
        if (bytes.size >= 26 && bytes[0].toInt() == 'B'.code && bytes[1].toInt() == 'M'.code) {
            val width = kotlin.math.abs(le32(18))
            val height = kotlin.math.abs(le32(22))
            return width.toString() + "x" + height + "（BMP）"
        }
        if (bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
            var i = 2
            val end = minOf(bytes.size, 65536)
            while (i + 9 < end) {
                if (bytes[i] == 0xFF.toByte()) {
                    val marker = bytes[i + 1].toInt() and 0xFF
                    if (marker in 0xC0..0xC3) {
                        return be16(i + 7).toString() + "x" + be16(i + 5) + "（JPEG）"
                    }
                }
                i++
            }
        }
        return ""
    }

    private fun normalizeName(raw: String): String {
        var name = raw.replace('\\', '/')
        while (name.startsWith("./")) name = name.removePrefix("./")
        return name
    }

    private fun normalizeRequestedPath(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val name = normalizeName(trimmed)
        if (name.isEmpty() || name.startsWith("/") || name.split('/').any { it == ".." }) return null
        return name
    }

    private fun isUnsafeName(raw: String): Boolean {
        val name = raw.replace('\\', '/')
        if (name.startsWith("/")) return true
        return name.split('/').any { it == ".." }
    }

    private fun failedManifest(code: String, message: String): Manifest =
        Manifest(emptyList(), 0, 0, 0, 0, 0, 0L, "", code, "错误码：" + code + "\n" + message)

    private fun failedEntry(path: String, code: String, message: String): EntryResult =
        EntryResult(path = path, kind = "error", size = 0L, errorCode = code, error = "错误码：" + code + "\n" + message)
}
