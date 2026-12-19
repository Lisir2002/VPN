package com.riolu.vpn.core.agent

import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/**
 * 把收件箱附件整理成模型友好的产物。
 *
 * 文本与代码生成可读副本；图像读取尺寸并保留原件路径供后续视觉输入；压缩包列出安全条目；
 * 暂不支持的解析只记录原因，不伪装成已提取内容。产物写在附件缓存内，不写入工作区。
 */
object AttachmentExtractor {

    private const val TEXT_COPY_LIMIT = 20_000

    /** 按扩展名推断代码/文本语言，用于给模型标注副本类型 */
    fun languageOf(originalName: String): String {
        val ext = originalName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "kt" -> "kotlin"
            "java" -> "java"
            "py" -> "python"
            "js" -> "javascript"
            "ts" -> "typescript"
            "c" -> "c"
            "cpp", "cc", "cxx" -> "cpp"
            "h", "hpp" -> "c-header"
            "sh" -> "shell"
            "sql" -> "sql"
            "go" -> "go"
            "rs" -> "rust"
            "lua" -> "lua"
            "css" -> "css"
            "html", "htm" -> "html"
            "xml" -> "xml"
            "json" -> "json"
            "yaml", "yml" -> "yaml"
            "md", "markdown" -> "markdown"
            "csv", "tsv" -> "tabular"
            else -> "text"
        }
    }

    /** 生成可读文本副本；非文本类型返回空路径 */
    fun textCopy(record: AttachmentRecord, inboxRoot: File): String? {
        if (record.mainType != AttachmentType.TEXT) return null
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return null
        val bytes = source.readBytes()
        val decoded = String(bytes, Charsets.UTF_8)
            .replace(Regex("\u0000"), "")
        val copy = decoded.take(TEXT_COPY_LIMIT)
        val sidecar = File(inboxRoot, record.storageName.removeSuffix(extensionOf(record.storageName)).trimEnd('.') + ".txt")
        sidecar.parentFile?.mkdirs()
        sidecar.writeText(copy)
        return sidecar.relativeTo(inboxRoot).path
    }

    /** 读取图像尺寸；非图像或解码失败返回空 meta 字段 */
    fun imageMeta(record: AttachmentRecord, inboxRoot: File): JSONObject {
        val meta = JSONObject()
        if (record.mainType != AttachmentType.IMAGE) return meta
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return meta
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, opts)
        if (opts.outWidth > 0 && opts.outHeight > 0) {
            meta.put("width", opts.outWidth)
            meta.put("height", opts.outHeight)
        }
        return meta
    }

    /**
     * 提取文档正文副本；返回提取结果与副本 sidecar 的相对路径。
     * 非文档类型、原件缺失或解析失败时不带副本，状态与原因写在结果里。
     */
    fun documentCopy(record: AttachmentRecord, inboxRoot: File): Pair<DocumentExtractResult, String?> {
        if (record.mainType != AttachmentType.DOCUMENT) {
            return DocumentExtractResult("unknown", null, 0, AttachmentStatus.PARTIAL, "非文档类型", false) to null
        }
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) {
            return DocumentExtractResult(
                DocumentBodyExtractor.documentFormat(record.originalName), null, 0,
                AttachmentStatus.FAILED, "附件原件不存在，无法提取正文。", false,
            ) to null
        }
        val result = DocumentBodyExtractor.extract(source, record.originalName)
        val sidecar = result.text?.let { copy ->
            val sidecar = File(inboxRoot, record.id + "-doc.txt")
            sidecar.parentFile?.mkdirs()
            sidecar.writeText(copy)
            sidecar.relativeTo(inboxRoot).path
        }
        return result to sidecar
    }

    /** 列出 zip 类压缩包条目；返回条目清单文本与条目数，非压缩包返回空 */
    fun archiveListing(record: AttachmentRecord, inboxRoot: File): Pair<String?, Int> {
        if (record.mainType != AttachmentType.ARCHIVE) return null to 0
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return null to 0
        return runCatching {
            ZipFile(source).use { zip ->
                val entries = zip.entries().toList()
                val lines = entries.joinToString("\n") { entry ->
                    val size = if (entry.isDirectory) "目录" else "${entry.size} 字节"
                    "- ${entry.name}（$size）"
                }
                val sidecar = File(inboxRoot, record.id + "-listing.txt")
                sidecar.parentFile?.mkdirs()
                sidecar.writeText(lines.ifBlank { "（压缩包内没有条目）" })
                sidecar.relativeTo(inboxRoot).path to entries.size
            }
        }.getOrDefault(null to 0)
    }

    private fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
    }

    /** 各类型当前可提供的产物与尚未支持的原因，供 inspect/extract 统一展示 */
    fun capabilityNote(record: AttachmentRecord): String = when (record.mainType) {
        AttachmentType.IMAGE -> "原图作为多模态图像直接提供给模型；OCR 只是可选的文字识别通道，未就绪不影响读图。长图或细节看不清时用 image_slice 切分或 ROI 裁剪，切片图像会直接随下一次模型请求返回给模型查看，不需要在容器里寻找 OCR。"
        AttachmentType.TEXT -> "已生成 UTF-8 可读副本并标注语言；超长内容已截断到副本上限。"
        AttachmentType.ARCHIVE -> "已列出安全条目清单；解压到工作区需经确认，可执行内容不自动展开。"
        AttachmentType.DOCUMENT -> when (DocumentBodyExtractor.documentFormat(record.originalName)) {
            "pdf" -> "PDF 已离线提取文本层与页数；扫描件、图片型 PDF 与加密 PDF 不提供文字。"
            "docx" -> "Word 文档已提取段落文本与段落数；超长内容已截断到副本上限。"
            "xlsx" -> "表格已提取单元格文本与工作表数；超长内容已截断到副本上限。"
            "pptx" -> "幻灯片已提取文本与幻灯片数；超长内容已截断到副本上限。"
            "legacy" -> "旧版 .doc/.xls/.ppt 与 RTF/OpenDocument 暂不支持正文提取，请另存为 PDF 或 OOXML。"
            else -> "该文档格式尚未接入正文提取，仅保留原件与元信息。"
        }
        AttachmentType.VIDEO -> "已读取时长与分辨率等基础元信息；抽帧、音频提取与字幕转写待后续能力。"
        AttachmentType.AUDIO -> "已读取时长等基础元信息；音频提取与转写待后续能力。"
        AttachmentType.PACKAGE -> "仅做静态识别与元信息记录，不在本机安装；IPA/EXE/DMG/DEB 等不承诺安装运行。"
        else -> "未知二进制：已记录大小、SHA-256 与文件头，未做内容解析。"
    }
}
