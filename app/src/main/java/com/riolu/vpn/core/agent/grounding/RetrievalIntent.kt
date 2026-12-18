package com.riolu.vpn.core.agent.grounding

import java.util.Locale

/** 本轮证据来源是否足以直接作答，决定是否需要联网检索 */
enum class RetrievalNeed {
    /** 本地证据或推理即可作答，不需要联网 */
    NONE,

    /** 答案只在本轮附件、代码、记忆或工作区文件中，优先本地证据 */
    LOCAL,

    /** 需要联网核实外部事实、版本、价格、政策或实体信息 */
    ONLINE,

    /** 已有初步结论，但关键数字/日期/版本不确定，需要再检索验证 */
    VERIFY,
}

/** 查询类型，用于选择检索通道与补搜方向 */
enum class QueryKind {
    /** 时效事实：最新动态、当前状态、近期变化 */
    FRESH_FACT,

    /** 版本、价格、政策、条款、API 行为类实体断言 */
    VERSION_PRICE_POLICY,

    /** 外部实体：公司、产品、人物、机构、开源项目 */
    EXTERNAL_ENTITY,

    /** 指向本轮附件、代码、记忆或工作区文件的本地问题 */
    LOCAL_EVIDENCE,

    /** 纯推理、创作、改写、翻译等不依赖外部事实的问题 */
    REASONING_CREATION,

    /** 无法明确归类 */
    UNKNOWN,
}

/** 本轮可使用的本地证据快照，由调用方在请求路径上收集 */
data class LocalEvidence(
    val hasAttachments: Boolean = false,
    val hasMemoryHits: Boolean = false,
    val hasWorkspaceFiles: Boolean = false,
) {
    val available: Boolean get() = hasAttachments || hasMemoryHits || hasWorkspaceFiles
}

/** 检索规划结果：需要度、类型、子查询、命中的硬触发信号与可读理由 */
data class RetrievalPlan(
    val need: RetrievalNeed,
    val kind: QueryKind,
    val subQueries: List<String>,
    val hardTriggers: List<String>,
    val reason: String,
)

/**
 * 查询路由与检索规划。
 *
 * 规则为确定性纯函数，可单测；模型在循环中给出的不确定性作为软触发由调用方
 * 记录到 [RetrievalPlan.reason]，不替代这里的硬规则。本地证据足够时优先本地，
 * 不主动把私有文件内容外发联网。
 */
object RetrievalPlanner {

    private val TIME_TRIGGERS = listOf(
        "今天", "现在", "当前", "最新", "最近", "近期", "目前", "截至", "最新版",
        "latest", "current", "recent", "today", "now",
    )

    private val VERSION_PRICE_TRIGGERS = listOf(
        "版本", "version", "release", "changelog", "价格", "多少钱", "费用", "收费",
        "price", "cost", "政策", "条款", "官方文档", "api 状态", "状态码",
    )

    private val VERSION_NUMBER = Regex("(?i)\\bv?\\d+\\.\\d+(?:\\.\\d+)?\\b")

    private val LOCAL_REFERENCE = listOf(
        "附件", "文件", "代码", "记忆", "这个项目", "我的文件", "工作区", "源码", "脚本",
    )

    private val CREATION_MARKERS = listOf(
        "写一首", "写一篇", "创作", "仿写", "润色", "翻译", "总结一下我的", "帮我想", "起名",
    )

    fun plan(question: String, local: LocalEvidence = LocalEvidence()): RetrievalPlan {
        val text = question.trim()
        if (text.isEmpty()) {
            return RetrievalPlan(RetrievalNeed.NONE, QueryKind.UNKNOWN, emptyList(), emptyList(), "问题为空，无需检索")
        }
        val lower = text.lowercase(Locale.ROOT)
        val triggers = matchedTriggers(lower)

        val referencesLocal = LOCAL_REFERENCE.any { lower.contains(it) }
        if (local.available && referencesLocal) {
            val subQueries = QueryRewriter.rewrite(text)
            return RetrievalPlan(
                need = RetrievalNeed.LOCAL,
                kind = QueryKind.LOCAL_EVIDENCE,
                subQueries = subQueries,
                hardTriggers = triggers,
                reason = "问题指向本轮附件、代码或记忆等本地证据，先使用本地材料",
            )
        }

        val isCreation = CREATION_MARKERS.any { lower.contains(it) }
        if (isCreation && triggers.isEmpty()) {
            return RetrievalPlan(
                need = RetrievalNeed.NONE,
                kind = QueryKind.REASONING_CREATION,
                subQueries = emptyList(),
                hardTriggers = emptyList(),
                reason = "创作或推理类问题，不依赖外部事实",
            )
        }

        val kind = when {
            VERSION_NUMBER.containsMatchIn(lower) || VERSION_PRICE_TRIGGERS.any { lower.contains(it) } ->
                QueryKind.VERSION_PRICE_POLICY
            TIME_TRIGGERS.any { lower.contains(it) } -> QueryKind.FRESH_FACT
            else -> QueryKind.EXTERNAL_ENTITY
        }

        val subQueries = QueryRewriter.rewrite(text)
        val need = if (triggers.isEmpty()) RetrievalNeed.ONLINE else RetrievalNeed.VERIFY
        val reason = when (kind) {
            QueryKind.VERSION_PRICE_POLICY -> "涉及版本、价格、政策或 API 行为，需要对照官方来源核实"
            QueryKind.FRESH_FACT -> "涉及当前时效信息，需要检索近期来源"
            else -> "外部实体问题，需要检索公开资料"
        }
        return RetrievalPlan(need = need, kind = kind, subQueries = subQueries, hardTriggers = triggers, reason = reason)
    }

    private fun matchedTriggers(lower: String): List<String> {
        val hits = mutableListOf<String>()
        if (TIME_TRIGGERS.any { lower.contains(it) }) hits += "time"
        if (VERSION_NUMBER.containsMatchIn(lower) || VERSION_PRICE_TRIGGERS.any { lower.contains(it) }) {
            hits += "version_price_policy"
        }
        return hits
    }
}
