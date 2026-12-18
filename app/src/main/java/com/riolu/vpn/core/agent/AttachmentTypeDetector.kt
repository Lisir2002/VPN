package com.riolu.vpn.core.agent

/** 一次类型判定结果：主类型、交叉标签与尽力而为推断的 MIME */
data class AttachmentDetection(
    val mainType: String,
    val tags: List<String>,
    val mime: String,
)

/**
 * 按扩展名与文件头魔数判定附件类型。
 *
 * 先读魔数识别容器与二进制格式，再用扩展名兜底；两者都认不出时归为未知二进制。
 * 判定只看字节与后缀，不解析文件内容，也不联网。
 */
object AttachmentTypeDetector {

    private val EXT_TYPE: Map<String, String> = buildMap {
        listOf("jpg", "jpeg", "png", "gif", "bmp", "webp", "svg", "ico", "heic", "heif", "avif", "heifs")
            .forEach { put(it, AttachmentType.IMAGE) }
        listOf("txt", "md", "markdown", "csv", "tsv", "json", "xml", "yaml", "yml", "html", "htm",
            "js", "ts", "java", "kt", "py", "c", "cpp", "h", "sh", "sql", "go", "rs", "lua",
            "css", "ini", "conf", "log", "properties", "toml", "rst", "adoc")
            .forEach { put(it, AttachmentType.TEXT) }
        listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "rtf", "odt", "ods", "odp", "epub", "mobi")
            .forEach { put(it, AttachmentType.DOCUMENT) }
        listOf("zip", "tar", "gz", "tgz", "bzip2", "bz2", "xz", "7z", "rar", "iso", "jar", "war", "apk", "apks", "xapk", "aab")
            .forEach { put(it, AttachmentType.ARCHIVE) }
        listOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "flv", "wmv", "ts", "m2ts")
            .forEach { put(it, AttachmentType.VIDEO) }
        listOf("mp3", "wav", "flac", "ogg", "m4a", "aac", "opus", "aiff", "wma", "ape", "amr")
            .forEach { put(it, AttachmentType.AUDIO) }
        listOf("exe", "msi", "dmg", "deb", "rpm", "ipa", "dylib", "so", "dll", "appimage")
            .forEach { put(it, AttachmentType.PACKAGE) }
    }

    private fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot < 0 || dot == name.length - 1) return ""
        return name.substring(dot + 1).lowercase()
    }

    /** 读取前 [max] 个字节作为魔数判定输入；字节不足时按已有内容判定 */
    fun detect(originalName: String, header: ByteArray, max: Int = 16): AttachmentDetection {
        val ext = extensionOf(originalName)
        val magicType = magicType(header)
        val extType = EXT_TYPE[ext] ?: AttachmentType.UNKNOWN
        val mainType = magicType ?: extType
        val tags = linkedSetOf<String>()
        tags += mainType

        // 交叉标签：SVG 同时是图像与文本；安装包同时是压缩包；Office OpenXML 本质是 zip
        if (ext == "svg") tags += AttachmentType.TEXT
        if (mainType == AttachmentType.PACKAGE) tags += AttachmentType.ARCHIVE
        if (ext in listOf("docx", "xlsx", "pptx", "epub", "jar", "war", "apk", "apks", "xapk", "aab")) {
            tags += AttachmentType.ARCHIVE
        }
        if (mainType == AttachmentType.ARCHIVE && ext in listOf("apk", "apks", "xapk", "aab", "ipa", "exe", "msi", "dmg", "deb", "rpm")) {
            tags += AttachmentType.PACKAGE
        }
        if (mainType == AttachmentType.VIDEO) tags += AttachmentType.AUDIO

        val mime = guessMime(ext, mainType, header)
        return AttachmentDetection(mainType = mainType, tags = tags.toList(), mime = mime)
    }

    private fun magicType(b: ByteArray): String? {
        fun starts(prefix: ByteArray): Boolean {
            if (b.size < prefix.size) return false
            prefix.forEachIndexed { i, v -> if (b[i] != v) return false }
            return true
        }
        when {
            starts(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())) -> return AttachmentType.IMAGE
            starts(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)) -> return AttachmentType.IMAGE
            starts("GIF8".toByteArray()) -> return AttachmentType.IMAGE
            starts("BM".toByteArray()) -> return AttachmentType.IMAGE
            starts("RIFF".toByteArray()) -> {
                val kind = if (b.size >= 12) String(b.copyOfRange(8, 12)) else ""
                return if (kind == "WEBP") AttachmentType.IMAGE else AttachmentType.AUDIO
            }
            starts("%PDF".toByteArray()) -> return AttachmentType.DOCUMENT
            starts("fLaC".toByteArray()) -> return AttachmentType.AUDIO
            starts("OggS".toByteArray()) -> return AttachmentType.AUDIO
            starts("Rar!".toByteArray()) -> return AttachmentType.ARCHIVE
            starts(byteArrayOf(0x37.toByte(), 0x7A.toByte(), 0xBC.toByte(), 0xAF.toByte(), 0x27.toByte(), 0x1C.toByte())) -> return AttachmentType.ARCHIVE
            starts(byteArrayOf(0x1F.toByte(), 0x8B.toByte())) -> return AttachmentType.ARCHIVE
            starts("PK".toByteArray()) -> return AttachmentType.ARCHIVE
            starts(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())) -> return AttachmentType.PACKAGE
            starts("ID3".toByteArray()) -> return AttachmentType.AUDIO
            b.size >= 12 && String(b.copyOfRange(4, 8)) == "ftyp" -> return AttachmentType.VIDEO
        }
        return null
    }

    private fun guessMime(ext: String, mainType: String, header: ByteArray): String = when (mainType) {
        AttachmentType.IMAGE -> when (ext) {
            "png" -> "image/png"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "ico" -> "image/x-icon"
            "heic", "heif" -> "image/heic"
            "avif" -> "image/avif"
            else -> "image/*"
        }
        AttachmentType.TEXT -> when (ext) {
            "json" -> "application/json"
            "csv" -> "text/csv"
            "html", "htm" -> "text/html"
            "xml" -> "application/xml"
            "md", "markdown" -> "text/markdown"
            else -> "text/plain"
        }
        AttachmentType.DOCUMENT -> when (ext) {
            "pdf" -> "application/pdf"
            "epub" -> "application/epub+zip"
            else -> "application/octet-stream"
        }
        AttachmentType.ARCHIVE -> when (ext) {
            "zip", "jar", "war", "apk", "apks", "xapk", "aab" -> "application/zip"
            "gz", "tgz" -> "application/gzip"
            "7z" -> "application/x-7z-compressed"
            "rar" -> "application/x-rar-compressed"
            "tar" -> "application/x-tar"
            "iso" -> "application/x-iso9660-image"
            else -> "application/octet-stream"
        }
        AttachmentType.VIDEO -> "video/*"
        AttachmentType.AUDIO -> "audio/*"
        AttachmentType.PACKAGE -> "application/octet-stream"
        else -> "application/octet-stream"
    }.let { mime ->
        if (mime == "application/octet-stream" && header.isEmpty()) "application/octet-stream" else mime
    }
}
