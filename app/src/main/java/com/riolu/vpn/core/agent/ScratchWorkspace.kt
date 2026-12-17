package com.riolu.vpn.core.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** 当前任务的轻量临时记忆；只保存任务过程，不等于长期记忆 */
data class ScratchMemory(
    val goal: String = "",
    val status: String = STATUS_IN_PROGRESS,
    val notes: String = "",
    val facts: List<String> = emptyList(),
    val next: List<String> = emptyList(),
    val artifacts: List<String> = emptyList(),
    val updatedAt: Long = 0L,
) {
    companion object {
        const val STATUS_IN_PROGRESS = "in_progress"
        const val STATUS_BLOCKED = "blocked"
        const val STATUS_DONE = "done"
    }
}

/** 临时目录的占用统计 */
data class ScratchStats(
    val files: Int = 0,
    val bytes: Long = 0L,
)

/** 清理当前任务临时目录的结果 */
data class ScratchClearResult(
    val existed: Boolean = false,
    val removedFiles: Int = 0,
    val freedBytes: Long = 0L,
)

/**
 * 每个任务专属的临时工作目录与轻量临时记忆。
 *
 * 宿主侧直接操作绑定到容器 /root 的工作区目录：临时文件统一放在
 * `.riolu/scratch/<taskId>/`，不进入项目顶层文件统计与检查点。
 * 所有删除都限定在 `.riolu/scratch` 的直属任务目录内，先校验真实路径，
 * 遇到 `..`、符号链接或越出根目录的路径一律拒绝。
 */
object ScratchWorkspace {

    const val ROOT_RELATIVE = ".riolu/scratch"
    const val CONTAINER_ROOT = "/root/.riolu/scratch"
    const val SCRIPTS_DIR = "scripts"
    const val SCREENSHOTS_DIR = "screenshots"
    const val LOGS_DIR = "logs"
    const val MEMORY_MD = "memory.md"
    const val MEMORY_JSON = "memory.json"

    const val MAX_RETAINED_TASKS = 5
    const val MAX_TOTAL_BYTES = 100L * 1024L * 1024L
    const val MAX_GOAL_CHARS = 300
    const val MAX_NOTES_CHARS = 4000
    const val MAX_ITEM_CHARS = 240
    const val MAX_FACTS = 20
    const val MAX_NEXT = 10
    const val MAX_ARTIFACTS = 20

    private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")

    /** 把任务标识收敛成安全的单级目录名，避免路径分隔符与 .. 越界 */
    fun safeTaskId(raw: String): String {
        val trimmed = raw.trim()
        if (SAFE_ID.matches(trimmed)) return trimmed
        if (trimmed.contains("..") || trimmed.contains('/') || trimmed.contains('\\')) return "default"
        val cleaned = trimmed.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(64)
        return cleaned.ifEmpty { "default" }
    }

    fun containerPath(taskId: String): String = CONTAINER_ROOT + "/" + safeTaskId(taskId)

    fun scratchRoot(workDir: File): File = File(File(workDir, ".riolu"), "scratch")

    fun taskDir(workDir: File, taskId: String): File = File(scratchRoot(workDir), safeTaskId(taskId))

    /** 确保当前任务的临时目录及子目录存在，顺带回收过期任务目录 */
    fun ensureTask(workDir: File, taskId: String, now: Long = System.currentTimeMillis()): File {
        val root = scratchRoot(workDir)
        if (!root.exists()) root.mkdirs()
        val dir = taskDir(workDir, taskId)
        if (!dir.exists()) dir.mkdirs()
        listOf(SCRIPTS_DIR, SCREENSHOTS_DIR, LOGS_DIR).forEach { sub ->
            val child = File(dir, sub)
            if (!child.exists()) child.mkdirs()
        }
        runCatching { dir.setLastModified(now) }
        runCatching { pruneOldTasks(workDir, safeTaskId(taskId)) }
        return dir
    }

    /** 规范化模型提交的临时记忆，限制长度与条目数后返回 */
    fun normalizeMemory(
        goal: String,
        status: String,
        notes: String,
        facts: List<String>,
        next: List<String>,
        artifacts: List<String>,
        updatedAt: Long,
    ): ScratchMemory {
        fun cleanItems(values: List<String>, max: Int): List<String> = values
            .asSequence()
            .map { it.trim().trimStart('-', '•', '*').trim() }
            .filter { it.isNotEmpty() }
            .map { it.take(MAX_ITEM_CHARS) }
            .distinct()
            .take(max)
            .toList()

        val normalizedStatus = when (status.trim().lowercase(Locale.ROOT)) {
            "done", "finished", "completed", "完成", "已完成" -> ScratchMemory.STATUS_DONE
            "blocked", "block", "阻塞", "卡住" -> ScratchMemory.STATUS_BLOCKED
            else -> ScratchMemory.STATUS_IN_PROGRESS
        }
        return ScratchMemory(
            goal = goal.trim().take(MAX_GOAL_CHARS),
            status = normalizedStatus,
            notes = notes.trim().take(MAX_NOTES_CHARS),
            facts = cleanItems(facts, MAX_FACTS),
            next = cleanItems(next, MAX_NEXT),
            artifacts = cleanItems(artifacts, MAX_ARTIFACTS),
            updatedAt = updatedAt,
        )
    }

    fun statusLabel(status: String): String = when (status) {
        ScratchMemory.STATUS_DONE -> "已完成"
        ScratchMemory.STATUS_BLOCKED -> "阻塞"
        else -> "进行中"
    }

    fun renderMarkdown(memory: ScratchMemory): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(memory.updatedAt))
        return buildString {
            append("# 当前任务临时记忆\n\n")
            append("- 目标：").append(memory.goal.ifBlank { "（未填写）" }).append('\n')
            append("- 状态：").append(statusLabel(memory.status)).append('\n')
            append("- 更新时间：").append(time).append("\n\n")
            if (memory.facts.isNotEmpty()) {
                append("## 已验证结论\n\n")
                memory.facts.forEach { append("- ").append(it).append('\n') }
                append('\n')
            }
            if (memory.notes.isNotBlank()) {
                append("## 工作笔记\n\n")
                append(memory.notes).append("\n\n")
            }
            if (memory.next.isNotEmpty()) {
                append("## 下一步\n\n")
                memory.next.forEach { append("- ").append(it).append('\n') }
                append('\n')
            }
            if (memory.artifacts.isNotEmpty()) {
                append("## 产物\n\n")
                memory.artifacts.forEach { append("- ").append(it).append('\n') }
                append('\n')
            }
        }.trimEnd() + "\n"
    }

    fun encodeJson(memory: ScratchMemory): String = JSONObject()
        .put("version", 1)
        .put("goal", memory.goal)
        .put("status", memory.status)
        .put("notes", memory.notes)
        .put("facts", JSONArray().apply { memory.facts.forEach { put(it) } })
        .put("next", JSONArray().apply { memory.next.forEach { put(it) } })
        .put("artifacts", JSONArray().apply { memory.artifacts.forEach { put(it) } })
        .put("updatedAt", memory.updatedAt)
        .toString()

    fun decodeJson(raw: String): ScratchMemory? {
        if (raw.isBlank()) return null
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        fun stringList(key: String): List<String> {
            val array = root.optJSONArray(key) ?: return emptyList()
            return (0 until array.length()).mapNotNull { index ->
                array.optString(index).trim().takeIf { it.isNotEmpty() }
            }
        }
        val goal = root.optString("goal").trim()
        val notes = root.optString("notes").trim()
        val facts = stringList("facts")
        val next = stringList("next")
        val artifacts = stringList("artifacts")
        if (goal.isEmpty() && notes.isEmpty() && facts.isEmpty() && next.isEmpty() && artifacts.isEmpty()) {
            return null
        }
        return ScratchMemory(
            goal = goal.take(MAX_GOAL_CHARS),
            status = when (root.optString("status")) {
                ScratchMemory.STATUS_DONE -> ScratchMemory.STATUS_DONE
                ScratchMemory.STATUS_BLOCKED -> ScratchMemory.STATUS_BLOCKED
                else -> ScratchMemory.STATUS_IN_PROGRESS
            },
            notes = notes.take(MAX_NOTES_CHARS),
            facts = facts.take(MAX_FACTS),
            next = next.take(MAX_NEXT),
            artifacts = artifacts.take(MAX_ARTIFACTS),
            updatedAt = root.optLong("updatedAt", 0L),
        )
    }

    /** 把临时记忆同时原子写入 memory.md 与 memory.json */
    fun writeMemory(workDir: File, taskId: String, memory: ScratchMemory): ScratchMemory {
        val dir = ensureTask(workDir, taskId, memory.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis())
        atomicWriteText(File(dir, MEMORY_MD), renderMarkdown(memory))
        atomicWriteText(File(dir, MEMORY_JSON), encodeJson(memory))
        return memory
    }

    /** 把被截断的大输出自动落到临时目录 logs/ 下，保证内容可继续分页或按字段检查 */
    fun writeScratchLog(workDir: File, taskId: String, fileName: String, content: String, now: Long = System.currentTimeMillis()): File {
        val dir = ensureTask(workDir, taskId, now)
        val safeName = fileName.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(80)
            .ifBlank { "output.log" }
        val target = File(File(dir, LOGS_DIR), safeName)
        atomicWriteText(target, content)
        return target
    }

    fun readMemory(workDir: File, taskId: String): ScratchMemory? {
        val dir = taskDir(workDir, taskId)
        if (!dir.isDirectory) return null
        val jsonFile = File(dir, MEMORY_JSON)
        if (jsonFile.isFile) {
            val raw = readTextLimited(jsonFile, 64 * 1024)
            decodeJson(raw)?.let { return it }
        }
        val mdFile = File(dir, MEMORY_MD)
        if (!mdFile.isFile) return null
        val md = readTextLimited(mdFile, 8 * 1024).trim()
        if (md.isEmpty()) return null
        val goal = Regex("(?m)^- 目标：(.*)$").find(md)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        return ScratchMemory(
            goal = goal.take(MAX_GOAL_CHARS),
            notes = md.take(MAX_NOTES_CHARS),
            updatedAt = mdFile.lastModified(),
        )
    }

    /** 注入提示词的临时记忆摘要，没有记录时返回空串 */
    fun readSummary(workDir: File, taskId: String): String {
        val memory = readMemory(workDir, taskId) ?: return ""
        return formatSummary(memory)
    }

    fun formatSummary(memory: ScratchMemory): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(memory.updatedAt))
        return buildString {
            append("目标：").append(memory.goal.ifBlank { "（未填写）" }).append('\n')
            append("状态：").append(statusLabel(memory.status)).append("（更新于 ").append(time).append("）\n")
            if (memory.facts.isNotEmpty()) {
                append("已验证结论：\n")
                memory.facts.take(6).forEach { append("- ").append(it.take(160)).append('\n') }
            }
            if (memory.notes.isNotBlank()) {
                append("工作笔记：").append(memory.notes.replace(Regex("\\s+"), " ").take(360)).append('\n')
            }
            if (memory.next.isNotEmpty()) {
                append("下一步：\n")
                memory.next.take(6).forEach { append("- ").append(it.take(160)).append('\n') }
            }
            if (memory.artifacts.isNotEmpty()) {
                append("产物：").append(memory.artifacts.take(8).joinToString("；") { it.take(120) }).append('\n')
            }
        }.trim().take(1400)
    }

    fun stats(taskDir: File): ScratchStats {
        if (!taskDir.exists()) return ScratchStats()
        var files = 0
        var bytes = 0L
        runCatching {
            Files.walkFileTree(taskDir.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    files++
                    bytes += attrs.size()
                    return FileVisitResult.CONTINUE
                }
            })
        }
        return ScratchStats(files, bytes)
    }

    /** 清理当前任务目录；只允许删除 scratch 根目录下的直属任务目录 */
    fun clearTask(workDir: File, taskId: String): ScratchClearResult {
        val root = scratchRoot(workDir)
        val target = taskDir(workDir, taskId)
        if (!root.exists() || !target.exists()) return ScratchClearResult()
        val before = stats(target)
        deleteTaskDirSafely(root, target)
        return ScratchClearResult(existed = true, removedFiles = before.files, freedBytes = before.bytes)
    }

    /**
     * 定期回收旧任务目录：按最近使用时间保留最近若干个，并把总占用控制在预算内。
     * 当前任务目录永远不会被自动回收。
     */
    fun pruneOldTasks(workDir: File, keepTaskId: String): Int {
        val root = scratchRoot(workDir)
        if (!root.isDirectory) return 0
        val keepName = safeTaskId(keepTaskId)
        val children = root.listFiles().orEmpty().filter { child ->
            child.name != keepName && Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(child.toPath())
        }
        if (children.isEmpty()) return 0
        val sorted = children.sortedByDescending { it.lastModified() }
        var removed = 0
        val keepOthers = (MAX_RETAINED_TASKS - 1).coerceAtLeast(0)
        sorted.drop(keepOthers).forEach { old ->
            if (runCatching { deleteTaskDirSafely(root, old) }.isSuccess) removed++
        }
        // 总容量超预算时继续从最旧的非当前任务回收
        val remaining = sorted.take(keepOthers).filter { it.exists() }.sortedBy { it.lastModified() }
        var total = remaining.sumOf { stats(it).bytes } + stats(taskDir(workDir, keepTaskId)).bytes
        if (total > MAX_TOTAL_BYTES) {
            for (old in remaining) {
                if (total <= MAX_TOTAL_BYTES) break
                val size = stats(old).bytes
                if (runCatching { deleteTaskDirSafely(root, old) }.isSuccess) {
                    removed++
                    total -= size
                }
            }
        }
        return removed
    }

    private fun deleteTaskDirSafely(root: File, target: File) {
        val rootPath = root.canonicalFile.toPath()
        val targetPath = target.canonicalFile.toPath()
        if (Files.isSymbolicLink(target.toPath())) {
            throw IOException("临时目录是符号链接，拒绝清理")
        }
        if (targetPath == rootPath || targetPath.parent != rootPath) {
            throw IOException("临时目录不在允许的清理范围内")
        }
        Files.walkFileTree(targetPath, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun atomicWriteText(target: File, content: String) {
        val parent = target.parentFile ?: throw IOException("目标目录不存在")
        if (!parent.exists()) parent.mkdirs()
        val temp = File(parent, "." + target.name + "." + UUID.randomUUID().toString().take(8) + ".tmp")
        try {
            FileOutputStream(temp).use { output ->
                output.write(content.toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) runCatching { temp.delete() }
        }
    }

    private fun readTextLimited(file: File, maxBytes: Int): String = runCatching {
        file.inputStream().use { input ->
            val buffer = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val read = input.read(buffer, total, maxBytes - total)
                if (read < 0) break
                total += read
            }
            String(buffer, 0, total, Charsets.UTF_8)
        }
    }.getOrDefault("")
}