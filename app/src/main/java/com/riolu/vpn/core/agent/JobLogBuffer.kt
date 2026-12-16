package com.riolu.vpn.core.agent

/** 读取后台任务输出后的结果：本次文本、下一次读取位置、是否因为缓冲区淘汰丢了前文 */
data class JobLogSlice(
    val text: String,
    val nextOffset: Long,
    val truncated: Boolean,
    val retainedFrom: Long,
    val remainingChars: Long,
)

/**
 * 后台任务输出的内存环形缓冲。
 *
 * 只保留最近 [maxChars] 个字符，避免任务持续输出把进程内存撑爆；
 * 每个字符都有从 0 开始的累计偏移，调用方用 next_offset 增量读取，
 * 完整输出另外由容器内的日志文件保存。
 */
class JobLogBuffer(private val maxChars: Int = DEFAULT_MAX_CHARS) {

    private val builder = StringBuilder()
    private var retainedFrom: Long = 0L
    private var totalChars: Long = 0L

    init {
        require(maxChars > 0) { "maxChars 必须大于 0" }
    }

    val bufferedFrom: Long
        @Synchronized get() = retainedFrom

    val total: Long
        @Synchronized get() = totalChars

    @Synchronized
    fun append(text: String) {
        if (text.isEmpty()) return
        totalChars += text.length
        builder.append(text)
        if (builder.length > maxChars) {
            val drop = builder.length - maxChars
            builder.delete(0, drop)
            retainedFrom += drop
        }
    }

    /** 从指定偏移开始读取最多 [limit] 个字符；偏移早于保留范围时从最早保留位置开始 */
    @Synchronized
    fun readSince(offset: Long, limit: Int): JobLogSlice {
        val safeLimit = limit.coerceAtLeast(1)
        val requested = offset.coerceAtLeast(0L)
        val start = maxOf(requested, retainedFrom).coerceAtMost(totalChars)
        val truncated = offset in 0 until retainedFrom
        val startIndex = (start - retainedFrom).toInt().coerceIn(0, builder.length)
        val count = minOf(safeLimit, builder.length - startIndex)
        val text = if (count > 0) builder.substring(startIndex, startIndex + count) else ""
        val next = start + text.length
        return JobLogSlice(
            text = text,
            nextOffset = next,
            truncated = truncated,
            retainedFrom = retainedFrom,
            remainingChars = (totalChars - next).coerceAtLeast(0L),
        )
    }

    /** 返回最近 [lines] 行，并限制总字符数不超过 [limit] */
    @Synchronized
    fun tail(lines: Int, limit: Int): String {
        val content = builder.toString()
        if (content.isEmpty()) return ""
        val safeLines = lines.coerceAtLeast(1)
        val parts = content.split('\n')
        val selected = if (parts.size > safeLines) parts.takeLast(safeLines) else parts
        var text = selected.joinToString("\n")
        val safeLimit = limit.coerceAtLeast(1)
        if (text.length > safeLimit) {
            text = text.takeLast(safeLimit)
        }
        return text
    }

    companion object {
        const val DEFAULT_MAX_CHARS = 128 * 1024
    }
}