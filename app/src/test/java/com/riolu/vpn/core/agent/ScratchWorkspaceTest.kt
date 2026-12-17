package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ScratchWorkspaceTest {

    private fun tempWorkspace(): File = Files.createTempDirectory("riolu-scratch-test").toFile()

    @Test
    fun 每个任务使用专属临时目录并创建子目录() {
        val workDir = tempWorkspace()
        try {
            val dir = ScratchWorkspace.ensureTask(workDir, "task-a")
            assertTrue(dir.isDirectory)
            listOf("scripts", "screenshots", "logs").forEach { sub ->
                assertTrue("缺少 $sub", File(dir, sub).isDirectory)
            }
            assertEquals("/root/.riolu/scratch/task-a", ScratchWorkspace.containerPath("task-a"))
            assertEquals("default", ScratchWorkspace.safeTaskId("../../etc/passwd"))
            assertFalse(ScratchWorkspace.safeTaskId("../evil").contains(".."))
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun 临时记忆同时写入md和json并可读回() {
        val workDir = tempWorkspace()
        try {
            val memory = ScratchWorkspace.normalizeMemory(
                goal = "完成个人主页",
                status = "in_progress",
                notes = "已确认结构",
                facts = listOf("页面使用 HTML/CSS", "- 无外部依赖"),
                next = listOf("生成本地截图"),
                artifacts = listOf("screenshots/home.png"),
                updatedAt = 1_700_000_000_000L,
            )
            ScratchWorkspace.writeMemory(workDir, "task-memory", memory)
            val dir = ScratchWorkspace.taskDir(workDir, "task-memory")
            val md = File(dir, ScratchWorkspace.MEMORY_MD).readText()
            val json = File(dir, ScratchWorkspace.MEMORY_JSON).readText()
            assertTrue(md.contains("# 当前任务临时记忆"))
            assertTrue(md.contains("完成个人主页"))
            assertTrue(md.contains("已验证结论"))
            assertTrue(json.contains("\"goal\""))
            val restored = ScratchWorkspace.readMemory(workDir, "task-memory")
            assertNotNull(restored)
            assertEquals("完成个人主页", restored!!.goal)
            assertEquals(listOf("页面使用 HTML/CSS", "无外部依赖"), restored.facts)
            assertEquals(listOf("生成本地截图"), restored.next)
            assertTrue(ScratchWorkspace.readSummary(workDir, "task-memory").contains("完成个人主页"))
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun 清理只删除当前任务目录不影响项目文件和其他任务() {
        val workDir = tempWorkspace()
        try {
            File(workDir, "index.html").writeText("<h1>project</h1>")
            val current = ScratchWorkspace.ensureTask(workDir, "task-current")
            File(current, "scripts/test.sh").writeText("echo hi")
            File(current, "screenshots/a.png").writeBytes(ByteArray(128) { 1 })
            val other = ScratchWorkspace.ensureTask(workDir, "task-other")
            File(other, "memory.md").writeText("other")

            val result = ScratchWorkspace.clearTask(workDir, "task-current")
            assertTrue(result.existed)
            assertEquals(2, result.removedFiles)
            assertTrue(result.freedBytes >= 128L)
            assertFalse(current.exists())
            assertTrue(File(workDir, "index.html").isFile)
            assertTrue(other.isDirectory)
            assertFalse(ScratchWorkspace.clearTask(workDir, "task-current").existed)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun 自动回收旧任务目录并保留当前任务() {
        val workDir = tempWorkspace()
        try {
            val root = ScratchWorkspace.scratchRoot(workDir)
            root.mkdirs()
            val oldTime = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
            for (index in 0 until ScratchWorkspace.MAX_RETAINED_TASKS + 2) {
                val task = File(root, "old-$index").apply { mkdirs() }
                File(task, "log.txt").writeText("x".repeat(100))
                task.setLastModified(oldTime + index * 1000L)
            }
            val current = ScratchWorkspace.ensureTask(workDir, "current")
            assertTrue(current.isDirectory)
            val remaining = root.listFiles().orEmpty().map { it.name }.toSet()
            assertEquals(ScratchWorkspace.MAX_RETAINED_TASKS, remaining.size)
            assertTrue(remaining.contains("current"))
            assertTrue(remaining.contains("old-6"))
            assertFalse(remaining.contains("old-0"))
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun 临时目录符号链接会拒绝清理() {
        val workDir = tempWorkspace()
        try {
            val outside = File(workDir, "outside.txt").apply { writeText("keep") }
            val root = ScratchWorkspace.scratchRoot(workDir).apply { mkdirs() }
            val link = File(root, "task-link")
            runCatching { Files.createSymbolicLink(link.toPath(), outside.toPath()) }.getOrNull() ?: return
            assertTrue(runCatching { ScratchWorkspace.clearTask(workDir, "task-link") }.isFailure)
            assertTrue(outside.isFile)
        } finally {
            workDir.deleteRecursively()
        }
    }
}