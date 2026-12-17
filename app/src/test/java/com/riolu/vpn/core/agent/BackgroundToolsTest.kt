package com.riolu.vpn.core.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundToolsTest {

    @Test
    fun 后台输出缓冲支持增量偏移与淘汰提示() {
        val buffer = JobLogBuffer(maxChars = 5)
        buffer.append("1234")
        buffer.append("5678")
        assertEquals(8L, buffer.total)
        assertEquals(3L, buffer.bufferedFrom)

        val old = buffer.readSince(0, 10)
        assertTrue(old.truncated)
        assertEquals("45678", old.text)
        assertEquals(8L, old.nextOffset)
        assertEquals(0L, old.remainingChars)

        val middle = buffer.readSince(4, 2)
        assertFalse(middle.truncated)
        assertEquals("56", middle.text)
        assertEquals(6L, middle.nextOffset)
        assertEquals(2L, middle.remainingChars)

        val tail = buffer.tail(lines = 1, limit = 3)
        assertEquals("678", tail)
    }

    @Test
    fun 任务清单校验状态与进行中数量() {
        val raw = JSONArray()
            .put(JSONObject().put("content", "调研方案").put("status", "completed"))
            .put(JSONObject().put("content", "实现工具").put("status", "in_progress"))
            .put(JSONObject().put("content", "补测试").put("status", "pending"))
        val (items, error) = TodoList.parseItems(raw)
        assertNull(error)
        assertEquals(3, items!!.size)
        assertEquals("in_progress", items[1].status)

        val multiple = JSONArray()
            .put(JSONObject().put("content", "A").put("status", "in_progress"))
            .put(JSONObject().put("content", "B").put("status", "in_progress"))
        assertNotNull(TodoList.parseItems(multiple).second)

        val badStatus = JSONArray().put(JSONObject().put("content", "A").put("status", "doing"))
        assertNotNull(TodoList.parseItems(badStatus).second)

        val empty = JSONArray().put(JSONObject().put("content", "  ").put("status", "pending"))
        assertNotNull(TodoList.parseItems(empty).second)

        val tooMany = JSONArray()
        repeat(TodoList.MAX_ITEMS + 1) { index ->
            tooMany.put(JSONObject().put("content", "任务 $index").put("status", "pending"))
        }
        assertNotNull(TodoList.parseItems(tooMany).second)
    }

    @Test
    fun 任务清单序列化后可还原并展示进度() {
        val items = listOf(
            TodoItem("调研", "completed"),
            TodoItem("实现", "in_progress"),
            TodoItem("验证", "pending"),
        )
        val json = TodoList.encode(items, "按顺序推进", 1234L)
        val (state, error) = TodoList.decode(json)
        assertNull(error)
        assertEquals(items, state!!.items)
        assertEquals("按顺序推进", state.explanation)
        assertEquals(1234L, state.updatedAt)

        val rendered = TodoList.render(state.items, state.explanation)
        assertTrue(rendered.contains("1/3 已完成"))
        assertTrue(rendered.contains("[in_progress] 实现"))
        assertTrue(rendered.contains("说明：按顺序推进"))

        assertNotNull(TodoList.decode("{broken").second)
        assertEquals("当前任务清单为空。", TodoList.render(emptyList()))
    }

    @Test
    fun 任务清单进度排除已取消项并支持文本还原() {
        val items = listOf(
            TodoItem("调研", "completed"),
            TodoItem("实现", "in_progress"),
            TodoItem("验证", "pending"),
            TodoItem("可选清理", "cancelled"),
        )
        val progress = TodoList.progress(items)
        assertEquals(1, progress.completed)
        assertEquals(3, progress.total)
        assertEquals(1, progress.cancelled)
        assertEquals(1, progress.active)
        assertFalse(progress.allDone)

        val rendered = "任务清单已更新。\n" + TodoList.render(items, "按顺序推进")
        assertTrue(rendered.contains("1/3 已完成"))
        val parsed = TodoList.parseRendered(rendered)
        assertNotNull(parsed)
        assertEquals(items, parsed!!.items)
        assertEquals("按顺序推进", parsed.explanation)
        assertTrue(TodoList.parseRendered("任务清单已清空。")!!.items.isEmpty())
        assertTrue(TodoList.parseRendered("当前没有任务清单。可以用 action=write 写入清单。")!!.items.isEmpty())
        assertNull(TodoList.parseRendered("无法识别的文本"))

        val args = JSONObject()
            .put("action", "write")
            .put("explanation", "即时预览")
            .put(
                "items",
                JSONArray()
                    .put(JSONObject().put("content", "步骤一").put("status", "completed"))
                    .put(JSONObject().put("content", "步骤二").put("status", "in_progress")),
            )
            .toString()
        val preview = TodoList.parseWriteArgs(args)
        assertNotNull(preview)
        assertEquals(2, preview!!.items.size)
        assertEquals("即时预览", preview.explanation)
        assertNull(TodoList.parseWriteArgs("{\"action\":\"read\"}"))
        assertNull(TodoList.parseWriteArgs("{\"action\":\"write\",\"items\":"))
    }

    @Test
    fun 检查点编号与说明经过校验和清理() {
        assertTrue(Checkpoints.validId("cp-20261217-034501"))
        assertTrue(Checkpoints.validId("cp-20261217-034501-2"))
        assertFalse(Checkpoints.validId("../etc"))
        assertFalse(Checkpoints.validId("cp-2026"))
        assertFalse(Checkpoints.validId(""))
        assertEquals("快照 说明/带竖线", Checkpoints.sanitizeNote(" 快照\n说明|带竖线 "))
        assertEquals(120, Checkpoints.sanitizeNote("长".repeat(200)).length)
    }

    @Test
    fun 检查点命令覆盖快照恢复与运行数据排除() {
        val id = "cp-20261217-034501"
        val create = Checkpoints.createCommand(id, "第一次修改前", "2026-12-17 03:45:01")
        assertTrue(create.contains("tar -czf"))
        assertTrue(create.contains("'.riolu-checkpoints' '.riolu' '.cache'"))
        assertTrue(create.contains("mkdir \"\$dir\""))
        assertTrue(create.contains("echo '${Checkpoints.OK_MARKER} $id' \$size"))
        assertTrue(create.contains("-gt ${Checkpoints.MAX_KEEP}"))

        val restore = Checkpoints.restoreCommand(id)
        assertTrue(restore.contains("tar -xzf"))
        assertTrue(restore.contains("! -name '.riolu-checkpoints' ! -name '.riolu' ! -name '.cache'"))
        assertTrue(restore.contains(Checkpoints.RESTORE_OK_MARKER))
        assertTrue(restore.contains("mv \"\$f\" /root/"))

        val diff = Checkpoints.diffCommand(id)
        assertTrue(diff.contains("diff -rq"))
        assertTrue(diff.contains("grep -v -E"))

        val list = Checkpoints.listCommand()
        assertTrue(list.contains("workspace.tar.gz"))
        assertTrue(list.contains(Checkpoints.EMPTY_MARKER))
    }

    @Test
    fun 检查点列表解析忽略标记并按编号倒序() {
        val raw = listOf(
            "${Checkpoints.EMPTY_MARKER}",
            "cp-20261217-034501|2026-12-17 03:45:01|2048|第一次",
            "bad-id|x|1|忽略",
            "cp-20261217-040501|2026-12-17 04:05:01|4096|第二次/带竖线说明",
        ).joinToString("\n")
        val items = Checkpoints.parseList(raw)
        assertEquals(2, items.size)
        assertEquals("cp-20261217-040501", items[0].id)
        assertEquals(4096L, items[0].sizeBytes)
        assertEquals("第二次/带竖线说明", items[0].note)
        assertEquals("cp-20261217-034501", items[1].id)
    }
}