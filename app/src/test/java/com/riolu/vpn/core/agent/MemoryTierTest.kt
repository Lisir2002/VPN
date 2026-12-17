package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTierTest {

    @Test
    fun 三级作用域解析与配额() {
        assertEquals(MemoryScope.GLOBAL, MemoryScope.parseOrNull("global"))
        assertEquals(MemoryScope.WORKSPACE, MemoryScope.parseOrNull("工作区"))
        assertEquals(MemoryScope.CONVERSATION, MemoryScope.parseOrNull("conversation"))
        assertEquals(MemoryScope.WORKSPACE, MemoryScope.normalize(""))
        assertEquals(3, MemoryTierPolicy.quota(MemoryScope.CONVERSATION))
        assertEquals(3, MemoryTierPolicy.quota(MemoryScope.WORKSPACE))
        assertEquals(2, MemoryTierPolicy.quota(MemoryScope.GLOBAL))
        assertTrue(
            MemoryTierPolicy.priority(MemoryScope.CONVERSATION) >
                MemoryTierPolicy.priority(MemoryScope.WORKSPACE),
        )
        assertTrue(
            MemoryTierPolicy.priority(MemoryScope.WORKSPACE) >
                MemoryTierPolicy.priority(MemoryScope.GLOBAL),
        )
        assertEquals("global", MemoryTierPolicy.scopeKey(MemoryScope.GLOBAL, "w1", "c1"))
        assertEquals("w1", MemoryTierPolicy.scopeKey(MemoryScope.WORKSPACE, "w1", "c1"))
        assertEquals("c1", MemoryTierPolicy.scopeKey(MemoryScope.CONVERSATION, "w1", "c1"))
        assertEquals("w1", MemoryTierPolicy.parentWorkspaceId(MemoryScope.CONVERSATION, "w1"))
        assertEquals("", MemoryTierPolicy.parentWorkspaceId(MemoryScope.WORKSPACE, "w1"))
    }

    @Test
    fun 检索严格按作用域过滤() {
        val now = 1_800_000_000_000L
        val records = listOf(
            record(1, "VPN 项目使用 Kotlin 开发", 0.9, MemoryScope.CONVERSATION, "c1", "w1"),
            record(2, "VPN 项目使用 Kotlin 开发", 0.9, MemoryScope.WORKSPACE, "w1", ""),
            record(3, "VPN 项目使用 Kotlin 开发", 0.9, MemoryScope.GLOBAL, "global", ""),
            record(4, "其他工作区的 VPN 项目记忆", 0.95, MemoryScope.WORKSPACE, "w2", ""),
            record(5, "其他对话的 VPN 项目记忆", 0.95, MemoryScope.CONVERSATION, "c2", "w1"),
        )
        val result = MemoryRanking.retrieve(
            query = "VPN 项目",
            candidates = records,
            workspaceId = "w1",
            conversationId = "c1",
            limit = 8,
            nowMillis = now,
        )
        assertTrue(result.hits.isNotEmpty())
        assertFalse(result.hits.any { it.record.id == 4L })
        assertFalse(result.hits.any { it.record.id == 5L })
        assertTrue(result.trace.contains("越界"))
        // 跨级重复只保留最具体的对话级
        assertEquals(1, result.hits.count { it.record.id == 1L })
        assertFalse(result.hits.any { it.record.id == 2L || it.record.id == 3L })
    }

    @Test
    fun 作用域配额生效且按级别排序() {
        val now = 1_800_000_000_000L
        val records = mutableListOf<MemoryRecord>()
        for (i in 1..6) {
            records += record(i.toLong(), "VPN 项目结论 $i", 0.9, MemoryScope.CONVERSATION, "c1", "w1")
        }
        for (i in 7..12) {
            records += record(i.toLong(), "VPN 项目契约 $i", 0.92, MemoryScope.WORKSPACE, "w1", "")
        }
        records += record(13, "VPN 项目全局约束", 0.9, MemoryScope.GLOBAL, "global", "")
        val result = MemoryRanking.retrieve(
            query = "VPN 项目",
            candidates = records,
            workspaceId = "w1",
            conversationId = "c1",
            limit = 8,
            nowMillis = now,
        )
        val conv = result.hits.filter { it.scope == MemoryScope.CONVERSATION }
        val ws = result.hits.filter { it.scope == MemoryScope.WORKSPACE }
        val global = result.hits.filter { it.scope == MemoryScope.GLOBAL }
        assertTrue(conv.size <= MemoryTierPolicy.CONVERSATION_QUOTA)
        assertTrue(ws.size <= MemoryTierPolicy.WORKSPACE_QUOTA)
        assertTrue(global.size <= MemoryTierPolicy.GLOBAL_QUOTA)
        assertEquals(MemoryTierPolicy.CONVERSATION_QUOTA, conv.size)
        // 对话级必须排在所有工作区级之前
        val firstWorkspaceIndex = result.hits.indexOfFirst { it.scope == MemoryScope.WORKSPACE }
        val lastConversationIndex = result.hits.indexOfLast { it.scope == MemoryScope.CONVERSATION }
        assertTrue(lastConversationIndex < firstWorkspaceIndex)
    }

    @Test
    fun 全局记忆需要强匹配() {
        val now = 1_800_000_000_000L
        val weakGlobal = record(1, "用户周末喜欢爬山", 0.55, MemoryScope.GLOBAL, "global", "")
        val strongGlobal = record(2, "用户偏好回答直接给结论", 0.88, MemoryScope.GLOBAL, "global", "")
        val result = MemoryRanking.retrieve(
            query = "回答偏好",
            candidates = listOf(weakGlobal, strongGlobal),
            workspaceId = "w1",
            conversationId = "c1",
            limit = 8,
            nowMillis = now,
        )
        assertFalse(result.hits.any { it.record.id == 1L })
        assertTrue(result.hits.any { it.record.id == 2L })
        val globalHit = result.hits.first { it.record.id == 2L }
        assertEquals(MemoryScope.GLOBAL, globalHit.scope)
        assertEquals("全局（背景约束）", globalHit.scope.displayLabel)
    }

    @Test
    fun 稀有标识必须字面匹配() {
        val now = 1_800_000_000_000L
        val unrelated = record(1, "用户喜欢深色主题", 0.98, MemoryScope.WORKSPACE, "w1", "")
        val related = record(2, "版本 0.0.1 修复了启动崩溃", 0.5, MemoryScope.WORKSPACE, "w1", "")
        val result = MemoryRanking.retrieve(
            query = "0.0.1 的启动崩溃怎么修",
            candidates = listOf(unrelated, related),
            workspaceId = "w1",
            conversationId = "c1",
            limit = 5,
            nowMillis = now,
        )
        assertFalse(result.hits.any { it.record.id == 1L })
        assertTrue(result.hits.any { it.record.id == 2L })
        assertTrue(result.trace.contains("标识未命中"))
    }

    @Test
    fun 检索留痕包含级别得分与关键词() {
        val now = 1_800_000_000_000L
        val records = listOf(
            record(1, "VPN 项目的清单文件在 /root/AGENTS.md", 0.9, MemoryScope.CONVERSATION, "c1", "w1"),
            record(2, "VPN 项目采用 Compose 界面", 0.85, MemoryScope.WORKSPACE, "w1", ""),
        )
        val result = MemoryRanking.retrieve(
            query = "VPN 项目怎么组织",
            candidates = records,
            workspaceId = "w1",
            conversationId = "c1",
            limit = 8,
            nowMillis = now,
        )
        assertTrue(result.hits.isNotEmpty())
        assertTrue(result.trace.contains("检索留痕"))
        assertTrue(result.trace.contains("工作区"))
        assertTrue(result.trace.contains("关键词") || result.hits.any { it.matchedKeywords.isNotEmpty() })
        assertTrue(result.trace.contains("0."))
    }

    @Test
    fun 写入合并只在同一作用域内() {
        val sql = MemorySql.store(
            text = "用户偏好简洁回答",
            kind = "preference",
            importance = 0.8,
            workspaceId = "w1",
            scope = MemoryScope.WORKSPACE,
            scopeKey = "w1",
        )
        assertTrue(sql.contains("scope = 'workspace' AND scope_key = 'w1'"))
        assertTrue(sql.contains("INSERT INTO riolu_memories"))
        assertFalse(sql.contains("scope_key = 'global'"))
        val globalSql = MemorySql.store(
            text = "用户偏好简洁回答",
            kind = "preference",
            importance = 0.8,
            workspaceId = "global",
            scope = MemoryScope.GLOBAL,
            scopeKey = "global",
        )
        assertTrue(globalSql.contains("scope = 'global' AND scope_key = 'global'"))
    }

    @Test
    fun 检索与清理SQL按作用域过滤() {
        val search = MemorySql.search(MemoryVector.literal("VPN"), "", "w1", "c1")
        assertTrue(search.contains("scope = 'conversation'"))
        assertTrue(search.contains("scope_key = 'c1'"))
        assertTrue(search.contains("parent_workspace_id = 'w1'"))
        assertTrue(search.contains("scope = 'workspace'"))
        assertTrue(search.contains("scope_key = 'w1'"))
        assertTrue(search.contains("scope = 'global'"))
        assertTrue(search.contains("scope_key = 'global'"))

        val purgeWs = MemorySql.purgeWorkspace("w1")
        assertTrue(purgeWs.contains("scope = 'workspace'"))
        assertTrue(purgeWs.contains("scope = 'conversation'"))
        assertTrue(purgeWs.contains("parent_workspace_id = 'w1'"))
        assertFalse(purgeWs.contains("scope = 'global'"))

        val purgeConv = MemorySql.purgeConversation("c1", "w1")
        assertTrue(purgeConv.contains("scope = 'conversation'"))
        assertTrue(purgeConv.contains("scope_key = 'c1'"))
        assertFalse(purgeConv.contains("scope = 'workspace'"))
        assertFalse(purgeConv.contains("scope = 'global'"))

        val queued = MemorySql.queuePromotion("用户偏好简洁回答", "preference", 0.8, "c1", "conversation:c1#1")
        assertTrue(queued.contains("riolu_memory_promotions"))
        assertTrue(queued.contains("'global'"))
        assertTrue(queued.contains("status = 'pending'"))
        assertFalse(queued.contains("INSERT INTO riolu_memories"))
    }

    @Test
    fun 对话结束提炼只提升稳定内容() {
        val records = listOf(
            MemoryRecord(1, "VPN 项目使用 Kotlin 与 Compose", 0.0, "fact", 0.8),
            MemoryRecord(2, "用户偏好回答直接给结论", 0.0, "preference", 0.9),
            MemoryRecord(3, "刚才引用的临时链接稍后再看", 0.0, "task", 0.4),
            MemoryRecord(4, "模型猜测可能是缓存问题", 0.0, "conclusion", 0.3),
            MemoryRecord(5, "这个报错可能是权限不足", 0.0, "fact", 0.5),
        )
        val drafts = MemoryRefinement.refine(records, "c1")
        val workspaceDraft = drafts.firstOrNull { it.content.contains("Kotlin") }
        val globalDraft = drafts.firstOrNull { it.content.contains("直接给结论") }
        assertNotNull(workspaceDraft)
        assertEquals("workspace", workspaceDraft!!.scope)
        assertTrue(workspaceDraft.promotedFrom.contains("conversation:c1#1"))
        assertNotNull(globalDraft)
        assertEquals("global", globalDraft!!.scope)
        assertTrue(globalDraft.promotedFrom.contains("conversation:c1#2"))
        assertFalse(drafts.any { it.content.contains("引用") })
        assertFalse(drafts.any { it.content.contains("猜测") })
        assertFalse(drafts.any { it.content.contains("可能") })
    }

    @Test
    fun 提升审计结果解析与过滤() {
        val reply = """
            ```json
            {"memories":[
              {"content":"项目使用 PostgreSQL 存储记忆","kind":"fact","importance":0.8,"scope":"workspace"},
              {"content":"用户希望所有项目统一使用中文回复","kind":"preference","importance":0.9,"scope":"global"},
              {"content":"刚才的临时输出不用保留","kind":"task","importance":0.3,"scope":"workspace"},
              {"content":"这条被丢弃","kind":"fact","importance":0.4,"scope":"drop"}
            ]}
            ```
        """.trimIndent()
        val drafts = MemoryAudit.parseRefinementResponse(reply, "c9")
        assertEquals(2, drafts.size)
        assertTrue(drafts.any { it.scope == "workspace" && it.promotedFrom == "conversation:c9" })
        assertTrue(drafts.any { it.scope == "global" && it.promotedFrom == "conversation:c9" })
        assertFalse(drafts.any { it.content.contains("临时") })
        assertFalse(drafts.any { it.content.contains("丢弃") })
    }

    @Test
    fun 自动审计解析尊重作用域字段() {
        val reply = """
            {"memories":[
              {"content":"用户喜欢简洁回答","kind":"preference","importance":0.8,"scope":"global"},
              {"content":"VPN 仓库在本地","kind":"fact","importance":0.6},
              {"content":"这次对话的实验方案","kind":"conclusion","importance":0.5,"scope":"conversation"}
            ]}
        """.trimIndent()
        val drafts = MemoryAudit.parseResponse(reply)
        assertEquals(3, drafts.size)
        assertEquals("global", drafts[0].scope)
        assertEquals("workspace", drafts[1].scope)
        assertEquals("conversation", drafts[2].scope)
    }

    private fun record(
        id: Long,
        content: String,
        vector: Double,
        scope: MemoryScope,
        scopeKey: String,
        parentWorkspaceId: String,
    ): MemoryRecord = MemoryRecord(
        id = id,
        content = content,
        vectorScore = vector,
        kind = "fact",
        importance = 0.85,
        createdAtMillis = 1_799_999_400_000L,
        accessCount = 0,
        lastAccessedMillis = 1_799_999_400_000L,
        scope = scope.wire,
        scopeKey = scopeKey,
        parentWorkspaceId = parentWorkspaceId,
    )
}