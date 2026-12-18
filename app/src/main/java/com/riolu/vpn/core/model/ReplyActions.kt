package com.riolu.vpn.core.model

/**
 * 最终回复底部操作栏的显示判定与纯文本提取。
 *
 * 判定与提取都不依赖 Android 与 Compose，便于 JVM 单测；操作栏只服务于助手一轮
 * 已经稳定完成的正式回复，不覆盖思考、工具调用、中间回复与取消/失败状态。
 */
object ReplyActionsPolicy {

    /**
     * 是否在最终回复正文下方显示复制 / 分享操作栏。
     *
     * @param replyText 正式回复正文；空正文不显示
     * @param streaming 是否仍在流式生成中；流式期间不显示
     * @param stopped 是否被用户中途停止；停止后的残留正文不按完成态展示操作栏
     * @param hasFinal 是否存在正式回复段（区别于中间回复）
     */
    fun shouldShow(
        replyText: String,
        streaming: Boolean,
        stopped: Boolean,
        hasFinal: Boolean,
    ): Boolean = !streaming && !stopped && hasFinal && replyText.isNotBlank()
}

/** 把最终回复 Markdown 转成可复制 / 系统分享的纯文本，代码块保留原始代码 */
object ReplyPlainText {

    fun extract(markdown: String): String {
        val source = markdown.trim()
        if (source.isEmpty()) return ""
        val blocks = MarkdownParser.parse(source)
        if (blocks.isEmpty()) return stripInlineMarkdown(source)
        return blocks.mapNotNull { block -> blockToPlain(block) }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
            .trim()
    }

    private fun blockToPlain(block: MarkdownBlock): String? = when (block) {
        is MarkdownBlock.Heading -> inlineToPlain(block.text)
        is MarkdownBlock.Paragraph -> inlineToPlain(block.text)
        is MarkdownBlock.Quote -> inlineToPlain(block.text)
        is MarkdownBlock.CodeBlock -> block.code.trimEnd()
        is MarkdownBlock.ListBlock -> block.items.mapIndexed { index, item ->
            val bullet = if (block.ordered) "${index + 1}." else "•"
            "$bullet ${inlineToPlain(item)}"
        }.joinToString("\n")
        is MarkdownBlock.Table -> {
            val rows = listOf(block.headers) + block.rows
            rows.filter { it.isNotEmpty() }.joinToString("\n") { row ->
                row.joinToString(" | ") { inlineToPlain(it) }
            }
        }
        is MarkdownBlock.Formula -> block.latex
        MarkdownBlock.Divider -> null
    }

    private fun inlineToPlain(source: String): String {
        val linked = source.replace(Regex("""\[([^\]]+)\]\([^)]*\)"""), "$1")
        return MarkdownParser.parseInline(linked).joinToString("") { token ->
            when (token) {
                is MarkdownInline.Text -> token.text
                is MarkdownInline.Formula -> token.latex
            }
        }.trim()
    }

    /** 解析不出块结构时的兜底：去掉常见行内 Markdown 标记，尽量保留可读文字 */
    private fun stripInlineMarkdown(source: String): String = source
        .replace(Regex("""\[([^\]]+)\]\([^)]*\)"""), "$1")
        .replace(Regex("""`([^`]+)`"""), "$1")
        .replace(Regex("""\*\*([^*]+)\*\*"""), "$1")
        .replace(Regex("""~~([^~]+)~~"""), "$1")
        .replace(Regex("""\*([^*\n]+)\*"""), "$1")
        .replace(Regex("""^\s{0,3}#{1,6}\s""", RegexOption.MULTILINE), "")
        .replace(Regex("""^\s*>\s?""", RegexOption.MULTILINE), "")
        .trim()
}
