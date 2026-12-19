package com.riolu.vpn.core.agent

import java.util.Locale

/**
 * 文档正文分页与输出契约的纯函数实现，供 document_extract 与 attachment_extract 共用。
 *
 * 行号统一为 1 起始（与 read_file 的 offset 同语义），正文副本可直接用 read_file 按相同行号续读；
 * 单次输出同时受行数上限与字符上限约束，截断时在 footer 给出可直接使用的续读参数。
 */
object DocumentExtractView {

    const val DEFAULT_CHAR_LIMIT = 12_000
    const val DEFAULT_LINE_LIMIT = 200
    const val MAX_LINE_LIMIT = 2_000

    data class Page(
        val body: String,
        val startLine: Int,
        val endLine: Int,
        val totalLines: Int,
        val copyLines: Int,
        val stoppedByChars: Boolean,
        val partialLine: Boolean,
        val nextOffset: Int?,
    )

    /**
     * 按 1 起始行号切片。
     *
     * [offset] 从 1 开始，[limit] 为本次最多返回行数；[charLimit] 为本次正文最多字符数。
     * 单行本身超过字符上限时只返回该行前 [charLimit] 个字符并标记 partialLine。
     */
    fun page(
        text: String,
        totalLines: Int,
        offset: Int = 1,
        limit: Int = DEFAULT_LINE_LIMIT,
        charLimit: Int = DEFAULT_CHAR_LIMIT,
    ): Page {
        val safeLimit = limit.coerceIn(1, MAX_LINE_LIMIT)
        val safeCharLimit = charLimit.coerceAtLeast(1)
        val allLines = if (text.isEmpty()) emptyList() else text.split('\n')
        val copyLines = allLines.size
        val total = maxOf(totalLines.coerceAtLeast(0), copyLines)
        val start = offset.coerceAtLeast(1)
        if (copyLines == 0) {
            return Page("", start, 0, total, 0, false, false, null)
        }
        if (start > copyLines) {
            return Page("", start, 0, total, copyLines, false, false, null)
        }
        val builder = StringBuilder()
        var end = start - 1
        var usedChars = 0
        var stoppedByChars = false
        var partialLine = false
        var line = start
        while (line <= copyLines && line < start + safeLimit) {
            val raw = allLines[line - 1]
            val addition = if (builder.isEmpty()) raw.length else raw.length + 1
            if (usedChars + addition > safeCharLimit) {
                stoppedByChars = true
                if (builder.isEmpty()) {
                    builder.append(raw.take(safeCharLimit))
                    end = line
                    usedChars = builder.length
                    partialLine = true
                    line++
                }
                break
            }
            if (builder.isNotEmpty()) builder.append('\n')
            builder.append(raw)
            usedChars += addition
            end = line
            line++
        }
        val nextOffset = if (end < copyLines) end + 1 else null
        return Page(
            body = builder.toString(),
            startLine = start,
            endLine = end,
            totalLines = total,
            copyLines = copyLines,
            stoppedByChars = stoppedByChars,
            partialLine = partialLine,
            nextOffset = nextOffset,
        )
    }

    /**
     * 渲染 [正文] + footer 三段式输出。
     *
     * [truncated] 表示底稿是否在提取上限处被截断；[sourceLabel] 为工作区路径或附件名。
     */
    fun render(
        page: Page,
        sourceLabel: String,
        format: String,
        sizeBytes: Long,
        detail: String,
        copyGuestPath: String?,
        truncated: Boolean,
        limit: Int,
        charLimit: Int = DEFAULT_CHAR_LIMIT,
        emptyNote: String = "",
        structureNote: String = "",
        profileNote: String = "",
    ): String {
        val builder = StringBuilder()
        builder.append("[正文]\n")
        builder.append(if (page.body.isEmpty()) emptyNote.ifBlank { "（无正文）" } else page.body)
        builder.append("\n---\n")
        if (page.endLine <= 0) {
            builder.append("行段：0 / ").append(page.totalLines).append(" · truncated: ").append(truncated)
            builder.append("（行号从 1 起）\n")
        } else {
            builder.append("行段：").append(page.startLine).append("–").append(page.endLine)
                .append(" / ").append(page.totalLines)
                .append(" · truncated: ").append(truncated).append("（行号从 1 起")
            if (truncated) {
                builder.append("；副本仅保留前 ").append(page.copyLines)
                    .append(" / 原文共 ").append(page.totalLines).append(" 行")
            }
            builder.append("）\n")
        }
        val sourceDetail = if (detail.isBlank()) format else format + ", " + formatBytes(sizeBytes) + ", " + detail
        builder.append("源：").append(sourceLabel).append("（").append(sourceDetail).append("）\n")
        if (structureNote.isNotBlank()) {
            builder.append("结构：").append(structureNote).append("\n")
        }
        if (profileNote.isNotBlank()) {
            builder.append("分析摘要：\n").append(profileNote).append("\n")
        }
        if (!copyGuestPath.isNullOrBlank()) {
            builder.append("正文副本：").append(copyGuestPath).append("\n")
        }
        val next = page.nextOffset
        if (next != null) {
            val remaining = page.totalLines - page.endLine
            builder.append("续读：还有 ").append(remaining.coerceAtLeast(0)).append(" 行未返回，继续读取请传 offset=")
                .append(next).append("&limit=").append(limit)
            if (!copyGuestPath.isNullOrBlank()) {
                builder.append("；也可用 read_file(path=").append(copyGuestPath)
                    .append(", offset=").append(next).append(", limit=").append(limit).append(") 按相同行号续读")
            }
            builder.append("\n")
        } else if (truncated && page.endLine >= page.copyLines && page.copyLines > 0 && page.totalLines > page.copyLines) {
            builder.append("续读：副本已在提取上限处截断，剩余原文行无法继续分页读取；请拆分或另存更小的文档。\n")
        }
        if (page.partialLine) {
            builder.append("说明：第 ").append(page.endLine).append(" 行超过单次字符上限（").append(charLimit)
                .append(" 字符），已截断显示；完整内容见正文副本第 ").append(page.endLine).append(" 行。\n")
        } else if (page.stoppedByChars && next != null) {
            builder.append("说明：本次在单次字符上限（约 ").append(charLimit).append(" 字符）处停止，已返回第 ")
                .append(page.startLine).append("–").append(page.endLine).append(" 行。\n")
        }
        return builder.toString().trimEnd()
    }

    fun formatBytes(size: Long): String = when {
        size >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", size / (1024.0 * 1024.0))
        size >= 1024L -> String.format(Locale.ROOT, "%.1f KB", size / 1024.0)
        else -> size.toString() + " 字节"
    }
}
