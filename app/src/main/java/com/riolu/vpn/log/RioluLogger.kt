package com.riolu.vpn.log

import android.content.Context
import android.util.Log
import com.riolu.vpn.BuildConfig

/**
 * 全局日志门面：双写内存环形缓冲（页面快照）与滚动文件（落盘排查），
 * 同时映射到系统 logcat，开发期可直接抓现场。
 *
 * release 构建（!BuildConfig.DEBUG）默认只放行 WARN 及以上写入 logcat 与日志文件，
 * DEBUG/INFO 直接丢弃，只保留 ERROR/FATAL/WARN。
 */
object RioluLogger {

    private const val RING_SIZE = 500
    private val ring = ArrayDeque<LogRecord>(RING_SIZE)

    @Volatile
    private var store: LogFileStore? = null

    fun init(context: Context) {
        if (store == null) {
            store = LogFileStore(context.applicationContext)
        }
    }

    fun log(level: LogLevel, tag: String, message: String, throwable: Throwable? = null) {
        // release 构建只放行 WARN 及以上（syslog 数值越小越严重），DEBUG/INFO 不落任何地方
        if (!BuildConfig.DEBUG && level.syslog > LogLevel.WARN.syslog) return
        val record = LogRecord(
            timestamp = System.currentTimeMillis(),
            level = level,
            tag = tag,
            thread = Thread.currentThread().name,
            message = message,
            throwable = throwable?.stackTraceToString(),
        )
        synchronized(ring) {
            ring.addLast(record)
            while (ring.size > RING_SIZE) ring.removeFirst()
        }
        store?.enqueue(record)
        when (level) {
            LogLevel.DEBUG -> Log.d(tag, message, throwable)
            LogLevel.INFO -> Log.i(tag, message, throwable)
            LogLevel.WARN -> Log.w(tag, message, throwable)
            LogLevel.ERROR -> Log.e(tag, message, throwable)
            LogLevel.FATAL -> Log.wtf(tag, message, throwable)
        }
    }

    fun snapshot(): List<LogRecord> = synchronized(ring) { ring.toList() }

    /**
     * 最近日志行，以落盘文件为准，进程重启后仍能看到历史；
     * 文件还没有内容时退回进程内的环形缓冲。
     */
    fun tailLines(max: Int): List<String> {
        val lines = store?.tailLines(max).orEmpty()
        if (lines.isNotEmpty()) return lines
        return snapshot().takeLast(max).map { it.line() }
    }

    fun currentStore(): LogFileStore? = store

    fun clear() {
        synchronized(ring) { ring.clear() }
    }

    fun d(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.DEBUG, tag, message, throwable)

    fun i(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.INFO, tag, message, throwable)

    fun w(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.WARN, tag, message, throwable)

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.ERROR, tag, message, throwable)

    fun f(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.FATAL, tag, message, throwable)
}
