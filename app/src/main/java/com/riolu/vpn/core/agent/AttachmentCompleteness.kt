package com.riolu.vpn.core.agent

/**
 * 文本与文档副本的完整性描述：把“是否读全”变成返回结果里可直接引用的事实。
 *
 * 行号统一为 1 起始，并在标头注明，避免与 attachment_read 的 0 起始行段混淆。
 */
object AttachmentCompleteness {

    /** 文本/代码副本的完整性行：行段 1–X / 总行数 · truncated，并附未截断或截断说明 */
    fun text(lineCount: Int, totalLines: Int, truncated: Boolean): String {
        val safeLines = lineCount.coerceAtLeast(0)
        val headTotal = if (totalLines > 0) maxOf(totalLines, safeLines) else safeLines
        val head = "行段：" + lineRange(safeLines) + " / " + headTotal + "（行号从 1 起） · truncated: " + truncated
        return when {
            !truncated -> head + "（未截断：副本即全文，已包含全部 " + safeLines + " 行）"
            totalLines > 0 -> head + "（副本已截断：仅保留前 " + safeLines + " / 原文共 " + headTotal + " 行；其余内容不在当前副本中）"
            else -> head + "（副本已截断：仅保留前 " + safeLines + " 行；原文总行数未记录）"
        }
    }

    /** 文档正文副本的完整性行：区分截断与未截断，并给出原文总行数 */
    fun document(lineCount: Int, totalLines: Int, truncated: Boolean): String {
        val safeLines = lineCount.coerceAtLeast(0)
        val headTotal = if (totalLines > 0) maxOf(totalLines, safeLines) else safeLines
        val head = "行段：" + lineRange(safeLines) + " / " + headTotal + "（行号从 1 起） · truncated: " + truncated
        return if (truncated) {
            head + "（已截断：副本只包含前 " + safeLines + " / 原文共 " + headTotal + " 行，其余不在副本中）"
        } else {
            head + "（未截断：副本即全部可提取正文，共 " + headTotal + " 行）"
        }
    }

    /** 压缩包清单完整性行：以条目数为度量单位，明确区别于文本行数，避免 footer 度量错位 */
    fun archive(
        listed: Int,
        totalCount: Int,
        textCount: Int,
        binaryCount: Int,
        dirCount: Int,
        otherCount: Int,
    ): String {
        val safeListed = listed.coerceAtLeast(0)
        val safeTotal = maxOf(totalCount, safeListed)
        val range = if (safeListed <= 0) "0" else "1–" + safeListed
        val kinds = buildString {
            append("文本 ").append(textCount).append(" · 二进制 ").append(binaryCount).append(" · 目录 ").append(dirCount)
            if (otherCount > 0) append(" · 未判定 ").append(otherCount)
        }
        val status = if (safeListed < safeTotal) "已列出前 $safeListed / 共 $safeTotal 个" else "全部列出"
        return "条目：" + range + " / " + safeTotal + "（此处为条目数，不是文本行数） · truncated: " +
            (safeListed < safeTotal).toString() + "（" + status + "；" + kinds + "）"
    }

    /** 0 行时输出 0，避免出现 1–0 的异常区间 */
    private fun lineRange(lines: Int): String = if (lines <= 0) "0" else "1–" + lines
}
