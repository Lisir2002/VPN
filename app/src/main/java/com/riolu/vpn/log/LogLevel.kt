package com.riolu.vpn.log

/**
 * 日志级别，编号对齐 RFC 5424 syslog 严重度：数值越小越严重。
 *
 * FATAL 致命崩溃，ERROR 单步失败，WARN 可自愈的异常，
 * INFO 关键流程节点，DEBUG 调试细节（发布默认不打印）。
 */
enum class LogLevel(val syslog: Int, val label: String) {
    FATAL(2, "FATAL"),
    ERROR(3, "ERROR"),
    WARN(4, "WARN"),
    INFO(6, "INFO"),
    DEBUG(7, "DEBUG"),
}
