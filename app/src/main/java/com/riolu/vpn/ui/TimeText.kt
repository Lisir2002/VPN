package com.riolu.vpn.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 相对时间：刚刚、12 分钟前、3 小时前、2 天前 */
fun relativeTime(millis: Long): String {
    val delta = System.currentTimeMillis() - millis
    return when {
        delta < 60_000L -> "刚刚"
        delta < 3_600_000L -> "${delta / 60_000L} 分钟前"
        delta < 86_400_000L -> "${delta / 3_600_000L} 小时前"
        else -> "${delta / 86_400_000L} 天前"
    }
}

/** 绝对时间：12-14 01:20 */
fun absoluteTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(millis))
