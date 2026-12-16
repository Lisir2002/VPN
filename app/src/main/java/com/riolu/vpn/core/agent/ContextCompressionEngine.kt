package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.model.ConversationContextSummary
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/** 一次上下文压缩的计划：新摘要、覆盖范围、压缩后的历史与前后 token 估算 */
data class ContextCompressionPlan(
    val summary: String,
    val coveredIds: List<String>,
    val history: List<ChatMessage>,
    val compressedMessages: Int,
    val beforeTokens: Int,
    val afterTokens: Int,
    val triggerReason: String,
)

/**
 * 对话上下文压缩规划器。
 *
 * 预算按 32k token 上下文窗口估算：token 估算达到 20000（约 62.5%）或未压缩消息达到 60 条时自动触发；
 * 保留最近 6 条原文且最多 6000 token，把更早的消息提取为偏好、未决事项、已完成与关键事实四类结构化摘要，
 * 摘要上限 900 token、并保留上一次摘要的要点。模型也可以通过 context_compress 工具主动触发。
 */
object ContextCompressionEngine {

    /** 估算的模型上下文窗口大小 */
    const val CONTEXT_WINDOW_TOKENS = 32_000

    /** 自动压缩的 token 阈值（约窗口的 62.5%，给当前回复、工具输出预留余量） */
    const val AUTO_TRIGGER_TOKENS = 20_000

    /** 自动压缩的消息条数阈值 */
    const val AUTO_TRIGGER_MESSAGES = 60

    /** 默认保留的最近消息条数 */
    const val KEEP_RECENT_MESSAGES = 6

    /** 最近原文最多占用的 token */
    const val KEEP_RECENT_TOKENS = 6_000

    /** 摘要最大 token */
    const val SUMMARY_MAX_TOKENS = 900

    /** 至少要能压出 2 条消息才值得压缩 */
    const val MIN_COMPRESS_MESSAGES = 2

    const val MIN_COMPRESS_TOKENS = 300
    const val SUMMARY_MESSAGE_ID = "__context_summary__"

    private val preferenceCues = listOf("喜欢", "偏好", "希望", "要求", "不要", "必须", "记住", "以后", "每次", "习惯", "prefer")
    private val todoCues = listOf("待办", "下一步", "接下来", "未完成", "稍后", "继续", "还需要", "TODO", "待确认", "问题")
    private val doneCues = listOf("已完成", "完成了", "已创建", "已写入", "已安装", "已修复", "结论", "总结", "成功", "结果")
    private val importantCues = listOf("注意", "关键", "核心", "决定", "方案", "路径", "文件", "命令", "错误", "报错", "接口", "https://", "github")

    /** 粗略估算文本 token：中文按字计，英文与符号按约 3.5 字符一个 token */
    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        var cjk = 0
        var other = 0
        text.forEach { ch ->
            when {
                ch.code in 0x2E80..0x9FFF || ch.code in 0xF900..0xFAFF || ch.code in 0xFF00..0xFFEF -> cjk++
                ch.isWhitespace() -> other += 1
                else -> other++
            }
        }
        return cjk + (other + 3) / 4
    }

    fun estimateHistoryTokens(history: List<ChatMessage>): Int =
        history.sumOf { estimateTokens(it.text) + 6 }

    /** 把已保存的摘要与未覆盖的消息拼成发给模型的上下文 */
    fun applySummary(history: List<ChatMessage>, summary: ConversationContextSummary?): List<ChatMessage> {
        if (summary == null || summary.text.isBlank()) return history
        val covered = summary.coveredIds.toHashSet()
        val kept = history.filterNot { it.id in covered || it.id == SUMMARY_MESSAGE_ID }
        val summaryMessage = ChatMessage(
            id = SUMMARY_MESSAGE_ID,
            role = ChatRole.User,
            createdAt = summary.updatedAt,
            text = summary.asContextText(),
        )
        return listOf(summaryMessage) + kept
    }

    /**
     * 规划一次压缩。
     *
     * [force] 为 false 时只有达到自动阈值才返回计划；为 true 时即使未到阈值也按 [keepRecent] 压缩。
     * 没有可压缩的更早消息时返回 null。
     */
    fun plan(
        history: List<ChatMessage>,
        existing: ConversationContextSummary?,
        focus: String = "",
        keepRecent: Int? = null,
        force: Boolean = false,
    ): ContextCompressionPlan? {
        val covered = existing?.coveredIds?.toHashSet().orEmpty()
        val uncovered = history.filterNot { it.id in covered || it.id == SUMMARY_MESSAGE_ID }
        val effectiveBefore = applySummary(history, existing)
        val beforeTokens = estimateHistoryTokens(effectiveBefore)
        val triggerReason = when {
            force -> "主动调用压缩工具"
            beforeTokens >= AUTO_TRIGGER_TOKENS ->
                "上下文估算达到 " + beforeTokens + " token（阈值 " + AUTO_TRIGGER_TOKENS + "）"

            uncovered.size >= AUTO_TRIGGER_MESSAGES ->
                "未压缩消息达到 " + uncovered.size + " 条（阈值 " + AUTO_TRIGGER_MESSAGES + "）"

            else -> return null
        }
        // 至少压缩 2 条更早消息，同时始终保留最近 2 条原文
        if (uncovered.size < MIN_COMPRESS_MESSAGES + 2) return null

        val requestedKeep = (keepRecent ?: KEEP_RECENT_MESSAGES).coerceIn(2, 20)
        var keepCount = min(requestedKeep, uncovered.size - MIN_COMPRESS_MESSAGES)
        // 最近原文超过 token 预算时从更早处继续裁掉，至少保留最近 2 条
        while (keepCount > 2 && estimateHistoryTokens(uncovered.takeLast(keepCount)) > KEEP_RECENT_TOKENS) {
            keepCount--
        }
        val compressCount = uncovered.size - keepCount
        if (compressCount < MIN_COMPRESS_MESSAGES) return null

        val compressible = uncovered.take(compressCount)
        val compressibleTokens = estimateHistoryTokens(compressible)
        if (!force && compressibleTokens < MIN_COMPRESS_TOKENS) return null
        val remaining = uncovered.drop(compressCount)

        val summaryBudget = max(120, min(SUMMARY_MAX_TOKENS, compressibleTokens / 4))
        val summary = buildSummary(compressible, existing?.text.orEmpty(), focus.trim(), summaryBudget)
        if (summary.isBlank()) return null

        val coveredIds = LinkedHashSet<String>()
        existing?.coveredIds?.forEach { coveredIds += it }
        compressible.forEach { coveredIds += it.id }
        val updated = ConversationContextSummary(
            text = summary,
            coveredIds = coveredIds.toList(),
            updatedAt = System.currentTimeMillis(),
            originalTokens = beforeTokens,
            compressedTokens = estimateTokens(summary),
        )
        val newHistory = applySummary(remaining, updated)
        val afterTokens = estimateHistoryTokens(newHistory)
        return ContextCompressionPlan(
            summary = summary,
            coveredIds = coveredIds.toList(),
            history = newHistory,
            compressedMessages = compressible.size,
            beforeTokens = beforeTokens,
            afterTokens = afterTokens,
            triggerReason = triggerReason,
        )
    }

    private data class Candidate(
        val text: String,
        val section: String,
        val score: Double,
        val order: Int,
    )

    private fun buildSummary(
        messages: List<ChatMessage>,
        priorSummary: String,
        focus: String,
        maxTokens: Int,
    ): String {
        val focusTokens = focus.lowercase()
            .split(Regex("[\\s,，。；;]+"))
            .filter { it.length >= 2 }
        val candidates = mutableListOf<Candidate>()
        var order = 0
        messages.forEachIndexed { index, message ->
            val roleWeight = if (message.role == ChatRole.User) 0.6 else 0.2
            val recency = if (messages.isEmpty()) 0.0 else index.toDouble() / messages.size * 1.6
            splitSentences(message.text).forEach { sentence ->
                val cleaned = sentence.replace(Regex("\\s+"), " ").trim().take(240)
                if (cleaned.length < 4) return@forEach
                val lower = cleaned.lowercase()
                var score = 1.0 + recency + roleWeight
                score += cueScore(lower, preferenceCues) * 1.4
                score += cueScore(lower, todoCues) * 1.2
                score += cueScore(lower, doneCues) * 0.7
                score += cueScore(lower, importantCues) * 0.8
                if (focusTokens.isNotEmpty()) {
                    val matched = focusTokens.count { lower.contains(it) }
                    score += matched * 2.0
                }
                val section = when {
                    containsAny(lower, preferenceCues) -> SECTION_PREFERENCE
                    containsAny(lower, todoCues) -> SECTION_TODO
                    containsAny(lower, doneCues) -> SECTION_DONE
                    else -> SECTION_FACT
                }
                candidates += Candidate(cleaned, section, score, order++)
            }
        }
        // 去重：相同开头只保留分数最高的一条
        val deduped = candidates
            .sortedByDescending { it.score }
            .distinctBy { it.text.take(28) }
            .toMutableList()

        if (priorSummary.isNotBlank()) {
            priorSummary.lines()
                .map { it.trim().removePrefix("•").trim() }
                .filter { it.length >= 4 && !it.startsWith("[") && !it.startsWith("【") }
                .take(6)
                .forEachIndexed { index, line ->
                    deduped += Candidate(line.take(200), SECTION_PRIOR, 4.2 - index * 0.2, -100 + index)
                }
        }

        var selected = deduped.sortedByDescending { it.score }.take(28)
        var rendered = renderSummary(selected, focus, priorSummary.isNotBlank())
        while (estimateTokens(rendered) > maxTokens && selected.size > 1) {
            val worst = selected.minByOrNull { it.score } ?: break
            selected = selected.filterNot { it === worst }
            rendered = renderSummary(selected, focus, priorSummary.isNotBlank())
        }
        return rendered
    }

    private fun renderSummary(candidates: List<Candidate>, focus: String, hasPrior: Boolean): String {
        val sections = listOf(
            SECTION_PREFERENCE,
            SECTION_TODO,
            SECTION_DONE,
            SECTION_FACT,
            SECTION_PRIOR,
        )
        val builder = StringBuilder("【更早对话摘要】")
        if (focus.isNotBlank()) {
            builder.append("\n关注重点：").append(focus.take(80))
        }
        sections.forEach { section ->
            val rows = candidates.filter { it.section == section }.sortedBy { it.order }
            if (rows.isNotEmpty()) {
                builder.append("\n[").append(section).append("]\n")
                builder.append(rows.joinToString("\n") { "• " + it.text })
            }
        }
        if (builder.length <= "【更早对话摘要】".length) {
            // 没有可分类内容时保留源消息的关键片段
            val fallback = candidates.firstOrNull()?.text.orEmpty()
            if (fallback.isNotEmpty()) builder.append("\n• ").append(fallback)
        }
        return if (hasPrior || builder.length > "【更早对话摘要】".length) builder.toString() else ""
    }

    private fun splitSentences(text: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        text.forEach { ch ->
            current.append(ch)
            if (ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '；' || ch == ';' || ch == '\n') {
                val piece = current.toString().trim()
                if (piece.isNotEmpty()) result += piece
                current.setLength(0)
            }
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) result += tail
        return result
    }

    private fun cueScore(text: String, cues: List<String>): Int = cues.count { text.contains(it.lowercase()) }

    private fun containsAny(text: String, cues: List<String>): Boolean = cues.any { text.contains(it.lowercase()) }

    private const val SECTION_PREFERENCE = "用户偏好与要求"
    private const val SECTION_TODO = "未决问题与下一步"
    private const val SECTION_DONE = "已完成事项与产出"
    private const val SECTION_FACT = "重要事实与结论"
    private const val SECTION_PRIOR = "既有背景摘要"
}
