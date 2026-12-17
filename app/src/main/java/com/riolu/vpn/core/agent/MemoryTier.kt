package com.riolu.vpn.core.agent

import java.util.Locale

/** 持久记忆的三级作用域：全局 / 工作区 / 对话 */
enum class MemoryScope(val wire: String, val label: String) {
    GLOBAL("global", "全局"),
    WORKSPACE("workspace", "工作区"),
    CONVERSATION("conversation", "对话");

    /** 注入上下文与工具输出里的展示标签；全局记忆只作背景约束 */
    val displayLabel: String
        get() = if (this == GLOBAL) "全局（背景约束）" else label

    companion object {
        /** 全局作用域在 scope_key 列里的固定标识 */
        const val GLOBAL_KEY = "global"

        fun parseOrNull(raw: String?): MemoryScope? = when (raw?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
            "global", "全局", "container", "容器", "account", "账号" -> GLOBAL
            "workspace", "工作区", "project", "项目", "default", "默认" -> WORKSPACE
            "conversation", "对话", "session", "会话", "chat", "task" -> CONVERSATION
            else -> null
        }

        fun normalize(raw: String?, fallback: MemoryScope = WORKSPACE): MemoryScope =
            parseOrNull(raw) ?: fallback
    }
}

/** 一条记忆草稿准备写入的目标作用域与来源说明 */
data class MemoryPromotionPlan(
    val content: String,
    val scope: MemoryScope,
    val reason: String = "",
)

/**
 * 三级记忆的配额、阈值与作用域规则。
 *
 * 检索时三个作用域分池计算：对话级只取当前对话，工作区级只取当前工作区，
 * 全局级单独使用更严的相似度门槛，低匹配度不进入上下文。
 */
object MemoryTierPolicy {
    const val CONVERSATION_QUOTA = 3
    const val WORKSPACE_QUOTA = 3
    const val GLOBAL_QUOTA = 2

    const val CONVERSATION_MIN_SCORE = 0.26
    const val WORKSPACE_MIN_SCORE = 0.34
    const val GLOBAL_MIN_SCORE = 0.58
    const val GLOBAL_MIN_VECTOR = 0.66
    const val GLOBAL_MIN_LEXICAL = 0.50

    /** 跨作用域内容近似判定阈值：达到后只保留更具体的那一条 */
    const val CROSS_SCOPE_DUPLICATE_SIMILARITY = 0.88

    /** 排序优先级：对话 > 工作区 > 全局 */
    val SCOPE_ORDER = listOf(MemoryScope.CONVERSATION, MemoryScope.WORKSPACE, MemoryScope.GLOBAL)

    fun quota(scope: MemoryScope): Int = when (scope) {
        MemoryScope.CONVERSATION -> CONVERSATION_QUOTA
        MemoryScope.WORKSPACE -> WORKSPACE_QUOTA
        MemoryScope.GLOBAL -> GLOBAL_QUOTA
    }

    fun minScore(scope: MemoryScope): Double = when (scope) {
        MemoryScope.CONVERSATION -> CONVERSATION_MIN_SCORE
        MemoryScope.WORKSPACE -> WORKSPACE_MIN_SCORE
        MemoryScope.GLOBAL -> GLOBAL_MIN_SCORE
    }

    fun priority(scope: MemoryScope): Int = when (scope) {
        MemoryScope.CONVERSATION -> 3
        MemoryScope.WORKSPACE -> 2
        MemoryScope.GLOBAL -> 1
    }

    /** 每个作用域从数据库拉取的候选数，配额之外留出重排空间 */
    fun candidateLimit(scope: MemoryScope): Int = when (scope) {
        MemoryScope.CONVERSATION -> 15
        MemoryScope.WORKSPACE -> 15
        MemoryScope.GLOBAL -> 8
    }

    /** 全局记忆必须强匹配：向量、关键词或稀有标识至少一项有明显信号 */
    fun globalStrongMatch(hit: MemoryRankedHit): Boolean =
        hit.record.vectorScore >= GLOBAL_MIN_VECTOR ||
            hit.lexicalScore >= GLOBAL_MIN_LEXICAL ||
            hit.anchorScore > 0.0

    fun scopeKey(scope: MemoryScope, workspaceId: String, conversationId: String): String = when (scope) {
        MemoryScope.GLOBAL -> MemoryScope.GLOBAL_KEY
        MemoryScope.WORKSPACE -> workspaceId
        MemoryScope.CONVERSATION -> conversationId
    }

    fun parentWorkspaceId(scope: MemoryScope, workspaceId: String): String =
        if (scope == MemoryScope.CONVERSATION) workspaceId else ""

    /** workspace_id 列继续保存所属工作区；全局记忆固定写 global，便于索引与排查 */
    fun storageWorkspaceId(scope: MemoryScope, workspaceId: String): String =
        if (scope == MemoryScope.GLOBAL) MemoryScope.GLOBAL_KEY else workspaceId

    /** 当前会话上下文是否只能看见这条记忆 */
    fun accepts(
        record: MemoryRecord,
        scope: MemoryScope,
        workspaceId: String,
        conversationId: String,
    ): Boolean {
        val key = record.scopeKey
        val parent = record.parentWorkspaceId
        return when (scope) {
            MemoryScope.GLOBAL -> key.isEmpty() || key == MemoryScope.GLOBAL_KEY
            MemoryScope.WORKSPACE -> (key.isEmpty() || key == workspaceId) && parent.isEmpty()
            MemoryScope.CONVERSATION ->
                conversationId.isNotEmpty() && key == conversationId && (parent.isEmpty() || parent == workspaceId)
        }
    }
}

/**
 * 对话结束/删除前的记忆提炼规则。
 *
 * 稳定偏好与跨项目约定提升到全局级（进入待审批队列），项目事实与决定提升到工作区级，
 * 临时引用、猜测与一次性细节不提升，随对话一起清除。
 */
object MemoryRefinement {
    const val MAX_PROMOTIONS = 8

    private val transientCues = listOf(
        "临时", "刚才", "刚刚", "这次", "本次", "本轮", "当前对话", "这轮", "待确认", "待定",
        "下一步", "稍后", "猜测", "可能", "也许", "或许", "大概", "不确定", "试试", "暂时",
        "今天", "昨天", "引用", "链接", "这个文件", "上面提到",
    )
    private val globalCues = listOf(
        "用户偏好", "用户喜欢", "用户习惯", "用户希望", "用户要求", "以后", "每次", "始终", "一律",
        "所有项目", "跨项目", "跨工作区", "全局", "长期偏好", "长期约定", "账号", "回复风格", "交付习惯", "默认",
    )

    fun isTransient(content: String): Boolean {
        val lower = content.lowercase(Locale.ROOT)
        return transientCues.any { lower.contains(it) }
    }

    fun hasGlobalCue(content: String): Boolean {
        val lower = content.lowercase(Locale.ROOT)
        return globalCues.any { lower.contains(it) }
    }

    /**
     * 决定一条对话记忆的提升目标。
     *
     * 显式指定工作区或全局时尊重模型判断；未指定时按稳定偏好线索推断，
     * 拿不准默认工作区。显式对话级或临时/猜测内容返回 null 表示不提升。
     */
    fun targetScope(content: String, explicit: String? = null): MemoryScope? {
        if (isTransient(content)) return null
        val parsed = MemoryScope.parseOrNull(explicit)
        if (parsed == MemoryScope.CONVERSATION) return null
        if (parsed != null) return parsed
        return if (hasGlobalCue(content)) MemoryScope.GLOBAL else MemoryScope.WORKSPACE
    }

    /** 本地规则提炼：模型不可用时按稳定线索提升，并保留来源对话与记忆编号 */
    fun refine(records: List<MemoryRecord>, conversationId: String): List<MemoryDraft> {
        val drafts = mutableListOf<MemoryDraft>()
        val seen = mutableSetOf<String>()
        for (record in records) {
            if (drafts.size >= MAX_PROMOTIONS) break
            val content = MemoryRanking.normalizeContent(record.content).take(MemoryAudit.MAX_CONTENT_CHARS).trim()
            if (content.length < MemoryAudit.MIN_CONTENT_CHARS || MemoryAudit.isSensitive(content)) continue
            val scope = targetScope(content) ?: continue
            val hash = MemoryRanking.contentHash(content)
            if (!seen.add(hash)) continue
            drafts += MemoryDraft(
                content = content,
                kind = MemoryRanking.normalizeKind(record.kind, content),
                importance = record.importance.coerceIn(0.1, 1.0),
                scope = scope.wire,
                promotedFrom = "conversation:$conversationId#${record.id}",
            )
        }
        return drafts
    }

    /** 清洗模型审计给出的提升草稿：过滤临时内容、限制目标级别并补来源 */
    fun refineDrafts(drafts: List<MemoryDraft>, conversationId: String): List<MemoryDraft> {
        val result = mutableListOf<MemoryDraft>()
        val seen = mutableSetOf<String>()
        for (draft in drafts) {
            if (result.size >= MAX_PROMOTIONS) break
            val content = MemoryRanking.normalizeContent(draft.content).take(MemoryAudit.MAX_CONTENT_CHARS).trim()
            if (content.length < MemoryAudit.MIN_CONTENT_CHARS || MemoryAudit.isSensitive(content)) continue
            val scope = targetScope(content, draft.scope) ?: continue
            val hash = MemoryRanking.contentHash(content)
            if (!seen.add(hash)) continue
            result += draft.copy(
                content = content,
                kind = MemoryRanking.normalizeKind(draft.kind, content),
                importance = draft.importance.coerceIn(0.1, 1.0),
                scope = scope.wire,
                promotedFrom = draft.promotedFrom.ifBlank { "conversation:$conversationId" },
            )
        }
        return result
    }
}