package com.riolu.vpn.log

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一条结构化日志记录 */
data class LogRecord(
    val timestamp: Long,
    val level: LogLevel,
    val tag: String,
    val thread: String,
    val message: String,
    val throwable: String? = null,
) {

    /** 落盘与快照共用的单行格式：时间戳 级别 模块 线程 消息 异常栈 */
    fun line(): String {
        val head = "%s %-5s %-12s [%s] %s".format(
            STAMP.format(Date(timestamp)),
            level.label,
            tag,
            thread,
            message,
        )
        return if (throwable == null) head else head + "\n" + throwable
    }

    companion object {
        private val STAMP = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)
    }
}
