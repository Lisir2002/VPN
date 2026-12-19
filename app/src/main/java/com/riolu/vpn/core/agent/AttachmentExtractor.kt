package com.riolu.vpn.core.agent

import android.graphics.BitmapFactory
import android.media.ExifInterface
import com.riolu.vpn.core.agent.multimodal.ImageEncodingPolicy
import org.json.JSONObject
import java.io.File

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

    /** 读取图像尺寸（按 EXIF 方向校正并记录方向）；非图像或解码失败返回空 meta 字段 */
    fun imageMeta(record: AttachmentRecord, inboxRoot: File): JSONObject {
        val meta = JSONObject()
        if (record.mainType != AttachmentType.IMAGE) return meta
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return meta
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, opts)
        if (opts.outWidth > 0 && opts.outHeight > 0) {
            val orientation = runCatching {
                ExifInterface(source.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val (width, height) = ImageEncodingPolicy.orientedDimensions(
                opts.outWidth, opts.outHeight, orientation,
            )
            meta.put("width", width)
            meta.put("height", height)
            meta.put("rawWidth", opts.outWidth)
            meta.put("rawHeight", opts.outHeight)
            if (orientation != ExifInterface.ORIENTATION_NORMAL) meta.put("orientation", orientation)
        }
        return meta
    }

    /**
     * 提取文档正文副本；返回提取结果与副本 sidecar 的相对路径。
     * 非文档类型、原件缺失或解析失败时不带副本，状态与原因写在结果里。
     */
    fun documentCopy(record: AttachmentRecord, inboxRoot: File, archiveOfficeFormat: String = ""): Pair<DocumentExtractResult, String?> {
        // 旧版本把 docx/xlsx/pptx 按魔数记成 ARCHIVE，这里按扩展名兜底识别，避免历史记录仍只给条目清单；
        // 改名成 .zip 的 Office 包由清单检查识别出内部 Office 部件，再按该格式解析
        val knownDocument = DocumentBodyExtractor.isKnownDocument(record.originalName)
        val officeFromArchive = record.mainType == AttachmentType.ARCHIVE && !knownDocument && archiveOfficeFormat.isNotBlank()
        if (record.mainType != AttachmentType.DOCUMENT && !knownDocument && !officeFromArchive) {
            return DocumentExtractResult("unknown", null, 0, AttachmentStatus.PARTIAL, "非文档类型", false) to null
        }
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) {
            return DocumentExtractResult(
                DocumentBodyExtractor.documentFormat(record.originalName), null, 0,
                AttachmentStatus.FAILED, "附件原件不存在，无法提取正文。", false,
            ) to null
        }
        val result = DocumentBodyExtractor.extract(
            source,
            record.originalName,
            if (officeFromArchive) archiveOfficeFormat else "auto",
        )
        val fullText = result.text ?: return result to null
        // 附件产物副本维持 20,000 字符上限；document_extract 走完整文本（上限更高）以支持分页续读
        val (copy, sidecarTruncated) = DocumentBodyExtractor.truncate(fullText, TEXT_COPY_LIMIT)
        val sidecar = File(inboxRoot, record.id + "-doc.txt")
        sidecar.parentFile?.mkdirs()
        sidecar.writeText(copy)
        val adjusted = if (sidecarTruncated) {
            result.copy(
                text = copy,
                status = AttachmentStatus.PARTIAL,
                error = result.error.ifBlank { "正文超出副本上限（" + TEXT_COPY_LIMIT + " 字符），副本已截断。" },
                truncated = true,
            )
        } else {
            result
        }
        return adjusted to sidecar.relativeTo(inboxRoot).path
    }

    /**
     * 检查压缩包并生成逐文件清单（目录/文本/二进制/未判定、大小、文本行数、编码）；
     * 非压缩包或 OOXML/ODF/PDF 文档返回 null，避免用条目清单冒充正文。
     */
    fun archiveManifest(record: AttachmentRecord, inboxRoot: File): ArchiveExtractor.Manifest? {
        if (record.mainType != AttachmentType.ARCHIVE) return null
        if (DocumentBodyExtractor.documentFormat(record.originalName) in setOf("docx", "xlsx", "pptx", "odt", "ods", "odp", "pdf")) {
            return null
        }
        val source = File(inboxRoot, record.relativePath)
        if (!source.isFile) return null
        return ArchiveExtractor.inspect(source)
    }

    private fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot < 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
    }

    /** 各类型当前可提供的产物与尚未支持的原因，供 inspect/extract 统一展示 */
    fun capabilityNote(record: AttachmentRecord): String {
        val docFormat = DocumentBodyExtractor.documentFormat(record.originalName)
        if (record.mainType != AttachmentType.TEXT && docFormat in setOf("pdf", "docx", "xlsx", "pptx", "odt", "ods", "odp", "legacy")) {
            val base = when (docFormat) {
                "pdf" -> "PDF 已离线提取文本层与页数；扫描件、图片型 PDF 与加密 PDF 不提供文字。"
                "docx" -> documentCapability("Word 文档已提取段落文本与段落数", record)
                "xlsx" -> documentCapability("表格已提取单元格文本、工作表名与工作表顺序", record)
                "pptx" -> documentCapability("幻灯片已提取文本，并按演示顺序排列", record)
                "odt", "ods", "odp" -> documentCapability("OpenDocument 已提取正文与结构计数", record)
                else -> "旧版二进制 Office（.doc/.xls/.ppt）与 RTF 暂不支持正文提取；请另存为 PDF 或 OOXML（docx/xlsx/pptx）后用 document_extract 重试。若文件实际是 zip/PDF，可用 document_extract(path=...) 核对文件头。"
            }
            return base + "；正文解析在应用内完成，不依赖容器里的 unzip/python3（需要在容器内安装命令时先 list_tools 并用 apk_tool，经用户确认）。"
        }
        return when (record.mainType) {
        AttachmentType.IMAGE -> "初始上下文按需提供整图概览或长图可读首屏预览（部分预览会标注覆盖的原图范围，不是完整原图）；OCR 只是可选的文字识别通道，未就绪不影响读图。" +
            "长图或细节看不清时用 image_slice 按原图像素坐标分页切分或 ROI 裁剪，越界会报错并返回原图尺寸，请求区域被压到低于可读阈值会被拒绝；" +
            "切片图像会直接随下一次模型请求返回给模型查看（不限制张数，默认一次返回全部剩余切片）；返回附切片台账与当前上下文可见块清单，若上下文压缩或截断导致旧块滑出，按台账缺口用 cursor 重取；不需要在容器里寻找 OCR。"
        AttachmentType.TEXT -> when {
            !record.meta.has("truncated") -> "已生成 UTF-8 可读副本并标注语言；提取后会标明行段、总行数与 truncated 状态。"
            record.meta.optBoolean("truncated", false) -> "已生成 UTF-8 可读副本并标注语言；副本已截断到上限（truncated: true），原文更长，其余内容不在当前副本中。"
            else -> "已生成 UTF-8 可读副本并标注语言；本次未截断（truncated: false），副本即全文。"
        }
        AttachmentType.ARCHIVE -> "已按清单逐条识别（目录/文本/二进制/未判定）：文本条目给出大小与总行数，二进制只记录魔数与元信息、不混入正文流；单文件用 document_extract(id=..., file=\"相对路径\", offset=1, limit=200) 分页读取。解压到工作区需经确认，可执行内容不自动展开。"
        AttachmentType.DOCUMENT -> when (DocumentBodyExtractor.documentFormat(record.originalName)) {
            "pdf" -> "PDF 已离线提取文本层与页数；扫描件、图片型 PDF 与加密 PDF 不提供文字。"
            "docx" -> documentCapability("Word 文档已提取段落文本与段落数", record)
            "xlsx" -> documentCapability("表格已提取单元格文本、工作表名与工作表顺序", record)
            "pptx" -> documentCapability("幻灯片已提取文本，并按演示顺序排列", record)
            "odt", "ods", "odp" -> documentCapability("OpenDocument 已提取正文与结构计数", record)
            "legacy" -> "旧版二进制 Office（.doc/.xls/.ppt）与 RTF 暂不支持正文提取，请另存为 PDF 或 OOXML（docx/xlsx/pptx）。"
            else -> "该文档格式尚未接入正文提取，仅保留原件与元信息。"
        }
        AttachmentType.VIDEO -> when {
            !record.meta.has("videoParsed") -> "视频元数据会在 attachment_inspect 查看时按容器实时解析（attachment_extract 后写入记录）；" +
                "未能解析时会明确写未解析，不编造字段。画面内容用 video_frames 按时间间隔抽帧（帧图像直接随请求发送，不限制张数）；" +
                "软字幕文本用 attachment_extract 提取；音频转写依赖 ASR，当前未就绪，不提供虚假转写。"
            record.meta.optBoolean("videoParsed", false) -> "视频元数据已解析（来源 " + record.meta.optString("videoSource").ifBlank { "未知" } + "）：" +
                "可查看时长、分辨率、帧率、视频编码与音轨/字幕轨摘要；画面内容用 video_frames 均匀抽帧并以图片通道查看，" +
                "每次返回附帧台账与内容通道状态；软字幕文本用 attachment_extract 提取（图形字幕不支持文字提取）；" +
                "音频转写依赖 ASR，当前未就绪，不提供转写文本。"
            else -> "视频元数据未解析成功（" + record.meta.optString("videoError").ifBlank { "未读取到时长或分辨率" } + "）；" +
                "不能假设时长或分辨率，也无法抽帧；请确认容器/编码受支持，或转为 MP4 后重试。"
        }
        AttachmentType.AUDIO -> "音频仅读取平台可探测的时长、容器与编码等基础元数据（未解析时明确标注）；" +
            "音频转写依赖 ASR，当前未就绪，不提供转写文本，也不会假装已识别音频内容。"
        AttachmentType.PACKAGE -> "仅做静态识别与元信息记录，不在本机安装；IPA/EXE/DMG/DEB 等不承诺安装运行。"
        else -> "未知二进制：已记录大小、SHA-256 与文件头，未做内容解析。"
        }
    }

    /** 文档能力说明按元信息里的 truncated 状态条件化，未提取前不预设已截断 */
    private fun documentCapability(prefix: String, record: AttachmentRecord): String = when {
        !record.meta.has("truncated") -> "$prefix；提取后会标明是否截断（truncated）。"
        record.meta.optBoolean("truncated", false) -> "$prefix；正文已截断到副本上限（truncated: true），副本只包含已提取部分。"
        else -> "$prefix；本次未截断（truncated: false），副本即全文。"
    }
}
