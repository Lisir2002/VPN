package com.riolu.vpn.log

import android.content.Context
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
 * 目录固定写应用内部目录 filesDir/logs（无需任何存储权限），
 * 不落外部存储，避免被其它应用读取。
 */
class LogFileStore(private val context: Context) {

    private val queue = LinkedBlockingQueue<LogRecord>(2000)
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
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("app-") }
            ?.sortedByDescending { it.lastModified() }
            ?: return emptyList()
        val out = ArrayDeque<String>()
        files.forEach { file ->
            val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
            for (index in lines.indices.reversed()) {
                out.addFirst(lines[index])
                if (out.size >= max) return out.toList()
            }
        }
        return out.toList()
    }

    /** 日志目录里全部文件的总大小，用于日志页显示占用 */
    fun totalBytes(): Long {
        val dir = ensureDir() ?: return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** 删除全部日志文件（含归档与崩溃快照），目录保留 */
    fun clearAll() {
        val dir = ensureDir() ?: return
        dir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
    }

    /** 清掉目录缓存并重新解析；目录不再依赖存储权限，保留给页面刷新用 */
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
        root = appLogDir()
        return root
    }

    /** 应用专属日志目录：固定写内部 filesDir/logs，不依赖外部存储 */
    private fun appLogDir(): File? {
        val internal = File(context.filesDir, "logs")
        return internal.takeIf { it.isDirectory || it.mkdirs() }
    }

    companion object {
        private const val MAX_FILE_BYTES = 2L * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 20L * 1024 * 1024
        private val RETAIN_MILLIS = TimeUnit.DAYS.toMillis(7)
        private val DAY_STAMP = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        private val CRASH_STAMP = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    }
}
