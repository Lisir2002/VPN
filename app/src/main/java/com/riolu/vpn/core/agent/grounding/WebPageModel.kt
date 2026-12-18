package com.riolu.vpn.core.agent.grounding

import java.util.Locale

/** 下载/抓取目标的文件类型，决定走网页解析还是复用既有文档提取链路 */
enum class FileKind {
    HTML,
    PDF,
    OFFICE,
    CSV,
    MARKDOWN,
    CODE,
    ARCHIVE,
    IMAGE,
    OTHER,
}

/** 抓取失败归类；失败页/验证页不得当作正文 */
enum class FetchError {
    /** 登录墙或付费墙 */
    LOGIN_PAYWALL,

    /** 依赖 JS 动态渲染，静态 HTML 无正文 */
    JS_RENDER,

    /** 连接或响应超时 */
    TIMEOUT,

    /** 页面体积超过上限 */
    OVERSIZED,

    /** 非文本文件（二进制、图片、压缩包等） */
    NON_TEXT,

    /** 编码损坏或无法解码 */
    ENCODING_CORRUPT,

    /** HTTP 错误状态码 */
    HTTP_ERROR,

    /** 被风控或访问策略拦截 */
    BLOCKED,

    /** 未归类失败 */
    UNKNOWN,
}

/** 标题层级 */
data class Heading(
    val level: Int,
    val text: String,
)

/** 表格行集合，单元格已去空白 */
data class Table(
    val rows: List<List<String>>,
)

/** 正文内链接，href 已相对 base URL 绝对化 */
data class PageLink(
    val href: String,
    val text: String,
)

/** 结构化抓取结果；字段缺失时保留空值，不臆造元数据 */
data class FetchedPage(
    val finalUrl: String,
    val canonicalUrl: String = "",
    val title: String = "",
    val author: String = "",
    val published: String = "",
    val site: String = "",
    val headings: List<Heading> = emptyList(),
    val lists: List<List<String>> = emptyList(),
    val tables: List<Table> = emptyList(),
    val codeBlocks: List<String> = emptyList(),
    val quotes: List<String> = emptyList(),
    val jsonLd: List<String> = emptyList(),
    val links: List<PageLink> = emptyList(),
    val text: String = "",
    val fetchedAtMs: Long = 0,
)

/** 文件类型与抓取失败的纯判定工具 */
object FileKindDetector {

    private val OFFICE_EXTENSIONS = setOf("doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp")
    private val CODE_EXTENSIONS = setOf(
        "kt", "java", "js", "ts", "py", "go", "rs", "c", "h", "cpp", "hpp", "css", "scss",
        "html", "xml", "json", "yaml", "yml", "toml", "sh", "sql", "md", "markdown",
    )
    private val ARCHIVE_EXTENSIONS = setOf("zip", "tar", "gz", "tgz", "rar", "7z", "jar", "aar")
    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "ico")

    /** 按扩展名与响应内容类型判定文件类型；无法识别归为 [FileKind.OTHER] */
    fun kindOf(url: String, contentType: String?): FileKind {
        val ext = extensionOf(url)
        val mime = contentType?.lowercase().orEmpty()
        when {
            ext in IMAGE_EXTENSIONS || mime.startsWith("image/") -> return FileKind.IMAGE
            ext in ARCHIVE_EXTENSIONS || mime.contains("zip") || mime.contains("tar") -> return FileKind.ARCHIVE
            ext == "pdf" || mime == "application/pdf" -> return FileKind.PDF
            ext in OFFICE_EXTENSIONS || mime.contains("officedocument") -> return FileKind.OFFICE
            ext == "csv" || mime == "text/csv" -> return FileKind.CSV
            ext == "md" || ext == "markdown" -> return FileKind.MARKDOWN
            ext in CODE_EXTENSIONS -> return FileKind.CODE
            mime.startsWith("text/") || mime.contains("html") -> return FileKind.HTML
            else -> return FileKind.OTHER
        }
    }

    private fun extensionOf(url: String): String {
        val path = runCatching { java.net.URI(url.trim()).path }.getOrNull().orEmpty()
        val name = path.substringAfterLast('/').substringBefore('?').substringBefore('#')
        return name.substringAfterLast('.').lowercase(Locale.ROOT)
    }
}
