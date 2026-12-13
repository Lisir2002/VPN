package com.riolu.vpn.data

import android.content.Context
import com.riolu.vpn.log.RioluLogger

/**
 * 旧诊断入口：保留调用点不变，实际转发到全局日志门面。
 */
object Diagnostics {

    fun init(context: Context) {
        RioluLogger.init(context)
    }

    fun note(tag: String, message: String) {
        RioluLogger.w(tag, message)
    }

    fun lines(): List<String> = RioluLogger.snapshot().map { it.line() }
}
