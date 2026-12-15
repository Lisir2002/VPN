package com.riolu.vpn.log

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

/**
 * 日志落盘：单线程异步追加，按大小与天数滚动归档。
 *
 * 目录优先写外部公共目录 /RioluVPN/logs/；未授予所有文件访问权限时，
 * 回退到应用专属外部目录（无需权限，但文件管理器看不到）。
 */
class LogFileStore(private val context: Context) {

    private val queue = LinkedBlockingQueue<LogRecord>(600)
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile
    private var root: File? = null

    init {
        executor.submit {
            while (!Thread.currentThread().isInterrupted) {
                val record = queue.take()
                runCatching { append(record) }
            }
        }
    }

    fun enqueue(record: LogRecord) {
        queue.offer(record)
    }

    /**
     * 崩溃快照：独立文件，带机型与系统信息头。
     * 同步写盘——崩溃后进程可能立刻被杀，不能排进日志队列（那条线程正被消费循环占着），
     * 也不能再丢给别的异步线程赌调度时机。
     */
    fun writeCrash(record: LogRecord, deviceInfo: String) {
        val dir = ensureDir() ?: return
        val file = File(dir, "crash-${CRASH_STAMP.format(Date())}.log")
        runCatching {
            FileOutputStream(file, false).bufferedWriter().use {
                it.appendLine(deviceInfo)
                it.appendLine()
                it.appendLine(record.line())
            }
        }
    }

    fun currentDir(): File? = root ?: ensureDir()

    /**
     * 读取最近落盘的日志行。
     * 页面快照只存进程内的记录，重启就没了；展示与复制以文件为准才留得住历史。
     */
    fun tailLines(max: Int): List<String> {
        val dir = ensureDir() ?: return emptyList()
        val file = dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("app-") }
            ?.maxByOrNull { it.lastModified() }
            ?: return emptyList()
        return runCatching { file.readLines().takeLast(max) }.getOrDefault(emptyList())
    }

    /** 存储权限变化后重新解析目录，让新授权立即生效 */
    fun refreshDir(): File? {
        root = null
        return ensureDir()
    }

    private fun append(record: LogRecord) {
        val dir = ensureDir() ?: return
        val today = DAY_STAMP.format(Date())
        val file = File(dir, "app-$today.log")
        if (file.exists() && file.length() > MAX_FILE_BYTES) {
            rotate(file, dir)
        }
        FileOutputStream(file, true).bufferedWriter().use {
            it.appendLine(record.line())
        }
        cleanup(dir)
    }

    private fun rotate(file: File, dir: File) {
        val archive = File(dir, "archive").apply { mkdirs() }
        val target = File(archive, file.name + ".gz")
        runCatching {
            FileInputStream(file).use { input ->
                GZIPOutputStream(FileOutputStream(target)).use { output ->
                    input.copyTo(output)
                }
            }
            file.delete()
        }
    }

    private fun cleanup(dir: File) {
        val now = System.currentTimeMillis()
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        // 超期删除
        files.filter { now - it.lastModified() > RETAIN_MILLIS }.forEach { runCatching { it.delete() } }
        // 总量超限，从最旧开始删，删到 remaining 降回限额为止
        val total = files.filter { it.exists() }.sumOf { it.length() }
        if (total > MAX_TOTAL_BYTES) {
            var remaining = total
            files.sortedBy { it.lastModified() }.forEach {
                if (remaining <= MAX_TOTAL_BYTES) return@forEach
                val size = it.length()
                if (runCatching { it.delete() }.getOrDefault(false)) {
                    remaining -= size
                }
            }
        }
    }

    private fun ensureDir(): File? {
        root?.let { return it }
        val public = publicDir()
        root = when {
            public != null && (public.isDirectory || public.mkdirs()) -> public
            else -> fallbackDir()
        }
        return root
    }

    private fun publicDir(): File? {
        val external = Environment.getExternalStorageDirectory() ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            return null
        }
        return File(external, "RioluVPN/logs")
    }

    private fun fallbackDir(): File? {
        val ext = context.getExternalFilesDir(null)
        return (ext ?: context.filesDir).resolve("RioluVPN/logs")
    }

    companion object {
        private const val MAX_FILE_BYTES = 2L * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 20L * 1024 * 1024
        private val RETAIN_MILLIS = TimeUnit.DAYS.toMillis(7)
        private val DAY_STAMP = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        private val CRASH_STAMP = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    }
}
