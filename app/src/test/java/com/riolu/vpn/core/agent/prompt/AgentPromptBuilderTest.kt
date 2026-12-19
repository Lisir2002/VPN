package com.riolu.vpn.core.agent.prompt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class AgentPromptBuilderTest {

    private val timeZone = TimeZone.getTimeZone("Asia/Shanghai")

    private fun fixedTime(): Long {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
        format.timeZone = timeZone
        return format.parse("2026-12-17 12:30")!!.time
    }

    private fun fullContext() = AgentPromptContext(
        nowMillis = fixedTime(),
        timeZone = timeZone,
        model = "mimo-v2.6-flash",
        workspacePath = "/root",
        toolNames = setOf(
            "list_tools", "shell", "read_file", "write_file", "todo", "job", "checkpoint",
            "workspace_status", "memory_search", "memory_save", "memory_review", "task_memory", "scratch",
            "ask_user", "context_compress", "web_search", "web_fetch", "diff_file",
        ),
        userInstructions = "回答尽量简洁，代码注释用中文。",
        workspaceInstructions = "项目目录是 /root/site，构建后启动 8080 端口。",
        todoSummary = "任务清单（1/2 已完成）\n1. [completed] 创建文件\n2. [in_progress] 启动服务",
        memories = listOf("用户喜欢简洁的回答", "用户常做 Android 开发"),
        extraBlocks = mapOf("skills" to "当前启用了网页检索技能"),
    )

    @Test
    fun 完整提示词按静态基底和动态上下文分层() {
        val prompt = AgentPromptBuilder().build(fullContext())
        val staticText = prompt.staticText
        val dynamicText = prompt.dynamicText

        listOf("身份定位", "目标与完成标准", "编排与工具策略", "上下文与记忆规则", "安全护栏", "升级兜底", "回复契约")
            .forEach { title -> assertTrue("缺少静态区块：$title", staticText.contains("## $title")) }
        listOf("用户自定义指令", "工作区规则", "当前任务清单", "相关长期记忆", "扩展模块上下文", "运行信息")
            .forEach { title -> assertTrue("缺少动态区块：$title", dynamicText.contains("### $title")) }

        assertTrue(staticText.contains("code_search"))
        assertTrue(staticText.contains("code_describe"))
        assertTrue(staticText.contains("code_execute"))
        assertTrue(staticText.contains("挂起"))
        assertTrue(staticText.contains("三分钟"))
        assertTrue(staticText.contains("stage"))
        assertTrue(staticText.contains("敏感信息"))
        assertFalse(staticText.contains("/root"))
        assertTrue(dynamicText.contains("回答尽量简洁"))
        assertTrue(dynamicText.contains("用户喜欢简洁的回答"))
        assertTrue(dynamicText.contains("2026-12-17 12:30 星期四"))
        assertTrue(dynamicText.contains("mimo-v2.6-flash"))
        assertTrue(prompt.text.startsWith(staticText))
        assertTrue(prompt.text.endsWith(dynamicText))

        val ids = prompt.sectionIds
        assertTrue(ids.indexOf("identity") < ids.indexOf("runtime"))
        assertTrue(ids.indexOf("user-instructions") < ids.indexOf("runtime"))
        assertTrue(ids.indexOf("workspace-rules") < ids.indexOf("runtime"))
        assertTrue(ids.indexOf("todo-context") < ids.indexOf("runtime"))
        assertEquals("runtime", ids.last())
        assertTrue(prompt.sections.first { it.id == "identity" }.cacheable)
        assertFalse(prompt.sections.first { it.id == "runtime" }.cacheable)
    }

    @Test
    fun 对话文件目录与提问规则进入动态上下文() {
        val context = fullContext().copy(
            conversationPath = "/root/.riolu/chats/conv-1",
            toolNames = fullContext().toolNames + setOf("attachment_import", "attachment_extract"),
        )
        val prompt = AgentPromptBuilder().build(context)
        assertTrue(prompt.dynamicText.contains("本对话文件目录：/root/.riolu/chats/conv-1"))
        assertTrue(prompt.dynamicText.contains("根目录只放用户明确要求保存的项目文件"))
        assertTrue(prompt.text.contains("不传 target 时默认放进本对话文件目录"))
        assertTrue(prompt.dynamicText.contains("保留在会话目录"))
        assertTrue(prompt.dynamicText.contains("移到项目工作区"))
        assertTrue(prompt.dynamicText.contains("删除副本"))
        assertTrue(prompt.dynamicText.contains("未回答按保留处理"))
    }

    @Test
    fun 纯聊天不注入工具相关区块() {
        val context = AgentPromptContext(
            nowMillis = fixedTime(),
            timeZone = timeZone,
            model = "test-model",
            toolNames = emptySet(),
        )
        val prompt = AgentPromptBuilder().build(context)
        assertTrue(prompt.staticText.contains("## 身份定位"))
        assertFalse(prompt.staticText.contains("## 编排与工具策略"))
        assertFalse(prompt.staticText.contains("## 上下文与记忆规则"))
        assertFalse(prompt.staticText.contains("## 升级兜底"))
        assertFalse(prompt.staticText.contains("todo"))
        assertFalse(prompt.dynamicText.contains("### 当前任务清单"))
        assertTrue(prompt.dynamicText.contains("可编排工具：0 个"))
    }

    @Test
    fun 静态前缀不随时间与动态内容变化() {
        val builder = AgentPromptBuilder()
        val first = builder.build(fullContext())
        val second = builder.build(
            fullContext().copy(
                nowMillis = fixedTime() + 3_600_000L,
                userInstructions = "另一套偏好",
                memories = emptyList(),
            ),
        )
        assertEquals(first.staticText, second.staticText)
        assertEquals(first.staticHash, second.staticHash)
        assertTrue(first.dynamicText != second.dynamicText)
    }

    @Test
    fun 扩展区块和自定义贡献者都能接入() {
        val custom = object : PromptContributor {
            override val id = "future-skill"
            override val title = "技能说明"
            override val tier = PromptTier.DYNAMIC
            override val priority = 135
            override fun contribute(context: AgentPromptContext): String = "技能正文"
        }
        val prompt = AgentPromptBuilder(AgentPromptContributors.defaults() + custom).build(fullContext())
        assertTrue(prompt.dynamicText.contains("### 扩展模块上下文"))
        assertTrue(prompt.dynamicText.contains("<extension name=\"skills\">"))
        assertTrue(prompt.dynamicText.contains("当前启用了网页检索技能"))
        assertTrue(prompt.dynamicText.contains("### 技能说明\n技能正文"))
        val ids = prompt.sectionIds
        assertTrue(ids.indexOf("memory-recall") < ids.indexOf("future-skill"))
        assertTrue(ids.indexOf("future-skill") < ids.indexOf("extensions"))
    }

    @Test
    fun 超出预算时截断并标记() {
        val longContext = AgentPromptContext(
            toolNames = setOf("shell"),
            workspaceInstructions = "规则".repeat(2000),
            memories = listOf("记忆".repeat(1000)),
        )
        val builder = AgentPromptBuilder(
            contributors = AgentPromptContributors.defaults(),
            staticBudgetChars = 200,
            dynamicBudgetChars = 600,
        )
        val prompt = builder.build(longContext)
        val staticChars = prompt.sections.filter { it.tier == PromptTier.STATIC }.sumOf { it.content.length }
        val dynamicChars = prompt.sections.filter { it.tier == PromptTier.DYNAMIC }.sumOf { it.content.length }
        assertTrue(staticChars <= 200)
        assertTrue(dynamicChars <= 600)
        assertTrue(prompt.sections.any { it.truncated })
        assertFalse(prompt.dynamicText.contains("规则规则规则规则".repeat(200)))
    }

    @Test
    fun 七段式静态区块顺序稳定且在预算内() {
        val prompt = AgentPromptBuilder().build(fullContext())
        val ids = prompt.sectionIds
        val ordered = listOf("identity", "goal", "orchestration", "context-memory", "safety", "escalation", "response")
        ordered.forEach { id -> assertTrue("缺少静态区块：$id", ids.contains(id)) }
        for (i in 1 until ordered.size) {
            assertTrue(ids.indexOf(ordered[i - 1]) < ids.indexOf(ordered[i]))
        }
        assertTrue(prompt.staticChars <= 6_000)
        assertTrue(prompt.dynamicChars <= 5_000)
        assertFalse(prompt.staticText.contains("mimo-v2.6-flash"))
        assertFalse(prompt.staticText.contains("2026-12-17"))
        assertTrue(prompt.staticText.contains("目标与完成标准"))
        assertTrue(prompt.staticText.contains("安全护栏"))
        assertTrue(prompt.staticText.contains("回复契约"))
    }

    @Test
    fun 自定义贡献者异常不会影响整体构建() {
        val broken = object : PromptContributor {
            override val id = "broken-module"
            override val title = "异常模块"
            override val tier = PromptTier.DYNAMIC
            override val priority = 105
            override fun contribute(context: AgentPromptContext): String? = throw IllegalStateException("boom")
        }
        val prompt = AgentPromptBuilder(AgentPromptContributors.defaults() + broken).build(fullContext())
        assertFalse(prompt.sectionIds.contains("broken-module"))
        assertTrue(prompt.staticText.contains("## 身份定位"))
        assertTrue(prompt.dynamicText.contains("### 运行信息"))
    }
}