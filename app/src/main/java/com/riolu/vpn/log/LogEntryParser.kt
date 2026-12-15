package com.riolu.vpn.log

/** 一条结构化日志：落盘行解析后的结果，堆栈等续行收在 detail 里 */
data class LogEntry(
    val time: String,
    val level: String,
    val tag: String,
    val thread: String,
    val message: String,
    val detail: List<String>,
) {
    /** 列表用的短时间：有日期时显示 MM-dd HH:mm:ss，否则原样返回 */
    val shortTime: String
        get() = if (time.length >= 19 && time.contains('T')) {
            time.substring(5, 10) + " " + time.substring(11, 19)
        } else {
            time
        }
}

/** 日志行解析器：把落盘的文本行还原成条目，未匹配的续行并入上一条的 detail */
object LogEntryParser {

    private val LINE = Regex("""^(\S+)\s+(FATAL|ERROR|WARN|INFO|DEBUG)\s+(\S+)\s+\[([^\]]*)\]\s?(.*)$""")

    fun parse(lines: List<String>): List<LogEntry> {
        val out = mutableListOf<LogEntry>()
        var time = ""
        var level = ""
        var tag = ""
        var thread = ""
        var message = ""
        val detail = mutableListOf<String>()
        var hasEntry = false

        fun flush() {
            if (hasEntry) {
                out.add(LogEntry(time, level, tag, thread, message, detail.toList()))
                detail.clear()
                hasEntry = false
            }
        }

        lines.forEach { raw ->
            val match = LINE.matchEntire(raw)
            if (match != null) {
                flush()
                time = match.groupValues[1]
                level = match.groupValues[2]
                tag = match.groupValues[3]
                thread = match.groupValues[4]
                message = match.groupValues[5]
                hasEntry = true
            } else if (raw.isNotBlank()) {
                if (hasEntry) {
                    detail.add(raw)
                } else {
                    out.add(LogEntry("", "RAW", "", "", raw, emptyList()))
                }
            }
        }
        flush()
        return out
    }
}
