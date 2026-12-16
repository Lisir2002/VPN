package com.riolu.vpn.core.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceToolsTest {

    @Test
    fun 提问工具校验问题数量与选项规则() {
        val valid = JSONArray()
            .put(
                JSONObject().put("question", "选择哪种实现？")
                    .put("options", JSONArray()
                        .put(JSONObject().put("label", "方案 A").put("description", "改动小"))
                        .put(JSONObject().put("label", "方案 B").put("description", "更通用"))),
            )
            .put(JSONObject().put("question", "还需要哪些平台？").put("multiSelect", true)
                .put("options", JSONArray()
                    .put(JSONObject().put("label", "Android"))
                    .put(JSONObject().put("label", "iOS"))))
        val (parsed, error) = AskUser.parseQuestions(valid)
        assertNull(error)
        assertEquals(2, parsed!!.size)
        assertEquals("问题 1", parsed[0].header)
        assertEquals(2, parsed[0].options.size)
        assertFalse(parsed[0].multiSelect)
        assertTrue(parsed[1].multiSelect)

        val freeText = JSONArray().put(JSONObject().put("question", "项目名叫什么？"))
        assertEquals(1, AskUser.parseQuestions(freeText).first!!.size)

        assertNotNull(AskUser.parseQuestions(null).second)
        assertNotNull(AskUser.parseQuestions(JSONArray()).second)
        val tooManyQuestions = JSONArray()
        repeat(5) { tooManyQuestions.put(JSONObject().put("question", "Q$it")) }
        assertNotNull(AskUser.parseQuestions(tooManyQuestions).second)

        val oneOption = JSONArray().put(
            JSONObject().put("question", "只有一个选项？")
                .put("options", JSONArray().put(JSONObject().put("label", "唯一"))),
        )
        assertNotNull(AskUser.parseQuestions(oneOption).second)

        val duplicateLabel = JSONArray().put(
            JSONObject().put("question", "重复标签？")
                .put("options", JSONArray()
                    .put(JSONObject().put("label", "A"))
                    .put(JSONObject().put("label", "a"))),
        )
        assertNotNull(AskUser.parseQuestions(duplicateLabel).second)

        val emptyText = JSONArray().put(JSONObject().put("question", "  "))
        assertNotNull(AskUser.parseQuestions(emptyText).second)
    }

    @Test
    fun 提问结果按问题顺序整理并保留未回答提示() {
        val questions = listOf(
            AskQuestion("选哪个方案？", "方案", listOf(AskOption("A"), AskOption("B"))),
            AskQuestion("叫什么名字？", "名称"),
        )
        val text = AskUser.formatAnswers(questions, mapOf(0 to "B", 1 to "  小助手  "))
        assertTrue(text.contains("1. 选哪个方案？\n   回答：B"))
        assertTrue(text.contains("2. 叫什么名字？\n   回答：小助手"))

        val missing = AskUser.formatAnswers(questions, emptyMap())
        assertTrue(missing.contains("回答：（未回答）"))
    }

    @Test
    fun 文件差异命令覆盖检查点与双文件模式() {
        val cp = FileDiff.checkpointCommand("/root/src/Main.kt", "cp-20261217-034501", 3, 0, 120)
        assertTrue(cp.contains("archive='/root/.riolu-checkpoints/cp-20261217-034501/workspace.tar.gz'"))
        assertTrue(cp.contains("member='./src/Main.kt'"))
        assertTrue(cp.contains("diff -U 3 -L 'a/src/Main.kt' -L 'b/src/Main.kt'"))
        assertTrue(cp.contains(FileDiff.META_MARKER))
        assertTrue(cp.contains("trap 'rm -rf \"\$tmp\"' EXIT"))

        val two = FileDiff.twoFilesCommand("/root/a.txt", "/root/dir/b.txt", 0, 10, 40)
        assertTrue(two.contains("oldPath='/root/a.txt'"))
        assertTrue(two.contains("newPath='/root/dir/b.txt'"))
        assertTrue(two.contains("diff -U 0 -L 'a/a.txt' -L 'b/dir/b.txt'"))
        assertTrue(two.contains("echo '__RIOLU_DIFF_META__|'"))

        var rejected = false
        try {
            FileDiff.checkpointCommand("/root/a.txt", "../bad", 3, 0, 120)
        } catch (error: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
        rejected = false
        try {
            FileDiff.twoFilesCommand("/etc/a", "/root/b", 3, 0, 120)
        } catch (error: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun 文件差异结果解析统计与截断信息() {
        val sample = """
            ${FileDiff.META_MARKER}|8|2|1|0|8|1|1
            --- a/src/Main.kt
            +++ b/src/Main.kt
            @@ -1,3 +1,4 @@
             val a = 1
            -val b = 2
            +val b = 3
            +val c = 4
             val d = 5
        """.trimIndent() + "\n"
        val diff = FileDiff.parse(sample) as FileDiffResult.Diff
        assertEquals(8, diff.totalLines)
        assertEquals(2, diff.added)
        assertEquals(1, diff.removed)
        assertEquals(0, diff.offset)
        assertEquals(8, diff.shownLines)
        assertTrue(diff.oldExists)
        assertTrue(diff.newExists)
        assertTrue(diff.text.contains(" val a = 1"))
        assertTrue(diff.text.contains("-val b = 2"))
        assertTrue(diff.text.contains("+val c = 4"))

        assertEquals(FileDiffResult.Same, FileDiff.parse(FileDiff.NONE_MARKER + "\n"))
        val failure = FileDiff.parse(FileDiff.ERROR_MARKER + "检查点不存在" + "\n") as FileDiffResult.Failure
        assertEquals("检查点不存在", failure.message)
        assertTrue(FileDiff.parse("unexpected output") is FileDiffResult.Failure)
    }
}