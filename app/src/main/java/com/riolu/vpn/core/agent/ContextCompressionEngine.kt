package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.AiToolRound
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
 * 保留最近 6 条原文且最多 6000 token，把更早的消息与工具往返提取为带关键标识的结构化摘要，
 * 原文始终保留在对话记录里，摘要只覆盖本轮真正压缩的消息，避免不可逆的信息丢失。
 * 模型也可以通过 context_compress 工具主动触发。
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

    /** 单条消息参与摘要评分的最大片段数，避免超长工具输出拖慢压缩 */
    private const val MAX_PIECES_PER_MESSAGE = 18
    private const val MAX_LINES_PER_MESSAGE = 24
    private const val MAX_SENTENCE_CHARS = 220

    private val preferenceCues = listOf("喜欢", "偏好", "希望", "要求", "不要", "必须", "记住", "以后", "每次", "习惯", "prefer")
    private val todoCues = listOf("待办", "下一步", "接下来", "未完成", "稍后", "继续", "还需要", "TODO", "待确认")
    private val problemCues = listOf(
        "失败", "报错", "错误", "异常", "问题", "无法", "未找到", "超时", "error", "exception",
        "failed", "fatal", "traceback", "permission denied", "timeout",
    )
    private val doneCues = listOf("已完成", "完成了", "已创建", "已写入", "已安装", "已修复", "结论", "总结", "成功", "结果", "通过")
    private val importantCues = listOf("注意", "关键", "核心", "决定", "方案", "路径", "文件", "命令", "接口", "https://", "github")

    private val ansiRegex = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    private val controlRegex = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")
    private val anchorRegex = Regex(
        "https?://[^\\s，。；\"'<>）]+" +
            "|(?:~|\\.{1,2})?/[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)+" +
            "|[A-Za-z]:\\\\[^\\s，。；]+" +
            "|`[^`\\n]{2,80}`" +
            "|\\bv?\\d+\\.\\d+(?:\\.\\d+){0,2}\\b" +
            "|\\b[A-Za-z][A-Za-z0-9]*(?:_[A-Za-z0-9]+)+\\b" +
            "|\\b[0-9a-f]{7,40}\\b" +
            "|\\b[\\w-]+\\.(?:kt|java|py|md|json|xml|apk|sh|conf)\\b",
    )

    /** 粗略估算文本 token：中文按字计，英文与符号按约 4 字符一个 token */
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
        history.sumOf { estimateTokens(it.text) + 5 }

    /**
     * 把模型尚未写入历史的工具往返整理成可压缩的文本消息。
     *
     * 每次调用用新的 id 前缀，避免折叠后的消息被旧摘要的 coveredIds 误判为已覆盖；
     * 超长工具输出会保留关键错误行与首尾内容，控制单条消息的体积。
     */
    fun flattenToolRounds(
        rounds: List<AiToolRound>,
        idPrefix: String = UUID.randomUUID().toString(),
    ): List<ChatMessage> {
        if (rounds.isEmpty()) return emptyList()
        val result = mutableListOf<ChatMessage>()
        rounds.forEachIndexed { index, round ->
            val builder = StringBuilder()
            if (round.text.isNotBlank()) {
                builder.append("助手说明：").append(round.text.trim()).append('\n')
            }
            val resultByCall = round.results.associateBy { it.callId }
            val matched = mutableSetOf<String>()
            round.calls.forEach { call ->
                val callResult = resultByCall[call.id]
                if (callResult != null) matched += callResult.callId
                builder.append("调用工具 ").append(call.name)
                builder.append(" 参数：").append(call.arguments.trim().take(400)).append('\n')
                if (callResult != null) {
                    builder.append("工具结果（")
                    builder.append(if (callResult.isError) "失败" else "完成")
                    builder.append("）：")
                    builder.append(compactToolOutput(callResult.output)).append('\n')
                } else {
                    builder.append("工具结果：未返回\n")
                }
            }
            round.results.forEach { toolResult ->
                if (toolResult.callId !in matched && toolResult.callId !in round.calls.map { it.id }) {
                    builder.append("工具 ").append(toolResult.name).append(" 结果（")
                    builder.append(if (toolResult.isError) "失败" else "完成").append("）：")
                    builder.append(compactToolOutput(toolResult.output)).append('\n')
                }
            }
            val text = builder.toString().trim()
            if (text.isNotEmpty()) {
                result += ChatMessage(
                    id = "__tool_" + idPrefix + "_" + index + "__",
                    role = ChatRole.Assistant,
                    createdAt = 0L,
                    text = text,
                )
            }
        }
        return result
    }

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
        val anchorCounts = LinkedHashMap<String, Int>()
        var order = 0
        messages.forEachIndexed { index, message ->
            val roleWeight = if (message.role == ChatRole.User) 0.6 else 0.2
            val recency = if (messages.isEmpty()) 0.0 else index.toDouble() / messages.size * 1.6
            extractPieces(message.text, focusTokens).forEach { sentence ->
                val cleaned = sentence.replace(Regex("\\s+"), " ").trim().take(MAX_SENTENCE_CHARS)
                if (cleaned.length < 4) return@forEach
                val lower = cleaned.lowercase()
                extractAnchors(cleaned).forEach { anchor ->
                    anchorCounts[anchor] = (anchorCounts[anchor] ?: 0) + 1
                }
                var score = 1.0 + recency + roleWeight
                score += cueScore(lower, preferenceCues) * 1.4
                score += cueScore(lower, todoCues) * 1.2
                score += cueScore(lower, doneCues) * 0.7
                score += cueScore(lower, importantCues) * 0.8
                score += cueScore(lower, problemCues) * 1.1
                val anchors = extractAnchors(cleaned)
                score += min(2.4, anchors.size * 0.65)
                if (lower.startsWith("退出码 ") || lower.startsWith("工具结果") || lower.contains("调用工具 ")) {
                    score += 0.25
                }
                if (focusTokens.isNotEmpty()) {
                    val matched = focusTokens.count { lower.contains(it) }
                    score += matched * 2.2
                }
                val section = when {
                    containsAny(lower, preferenceCues) -> SECTION_PREFERENCE
                    containsAny(lower, problemCues) || containsAny(lower, todoCues) -> SECTION_TODO
                    containsAny(lower, doneCues) -> SECTION_DONE
                    else -> SECTION_FACT
                }
                candidates += Candidate(cleaned, section, score, order++)
            }
        }

        if (priorSummary.isNotBlank()) {
            priorSummary.lines()
                .map { it.trim().removePrefix("•").trim() }
                .filter { it.length >= 4 && !it.startsWith("[") && !it.startsWith("【") && !it.startsWith("关注重点") }
                .take(8)
                .forEachIndexed { index, line ->
                    candidates += Candidate(
                        text = line.take(200),
                        section = SECTION_PRIOR,
                        score = 4.4 - index * 0.15,
                        order = 1500 + index,
                    )
                }
        }
        if (anchorCounts.isNotEmpty()) {
            val anchors = anchorCounts.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
                .take(10)
                .joinToString(" · ")
            if (anchors.length >= 4) {
                candidates += Candidate(
                    text = anchors.take(260),
                    section = SECTION_ANCHOR,
                    score = 3.6 + min(1.0, anchorCounts.size * 0.1),
                    order = 2000,
                )
            }
        }

        // 去重：按得分优先保留，去掉归一化后相同、互相包含或前 28 字相同的重复片段
        val deduped = mutableListOf<Candidate>()
        for (candidate in candidates.sortedByDescending { it.score }) {
            if (deduped.none { isNearDuplicate(candidate.text, it.text) }) {
                deduped += candidate
            }
        }

        // 按分区配额选取，避免单一类别（尤其是冗长的工具输出）占满全部摘要预算
        val sectionCaps = mapOf(
            SECTION_PREFERENCE to 6,
            SECTION_TODO to 6,
            SECTION_DONE to 5,
            SECTION_FACT to 7,
            SECTION_PRIOR to 6,
            SECTION_ANCHOR to 1,
        )
        val perSection = mutableMapOf<String, Int>()
        val selected = mutableListOf<Candidate>()
        for (candidate in deduped.sortedByDescending { it.score }) {
            val used = perSection[candidate.section] ?: 0
            if (used >= (sectionCaps[candidate.section] ?: 6)) continue
            selected += candidate
            perSection[candidate.section] = used + 1
            if (selected.size >= 30) break
        }
        if (selected.isEmpty()) return ""

        var rendered = renderSummary(selected, focus)
        while (estimateTokens(rendered) > maxTokens && selected.size > 1) {
            // 先裁本轮新增的普通片段，尽量保住既有摘要和关键标识这两个高保真锚点
            val regular = selected.filter { it.section != SECTION_PRIOR && it.section != SECTION_ANCHOR }
            val worst = if (regular.isNotEmpty()) {
                regular.minByOrNull { it.score }
            } else {
                selected.filter { it.section != SECTION_PRIOR }.minByOrNull { it.score }
                    ?: selected.minByOrNull { it.score }
            } ?: break
            selected.remove(worst)
            rendered = renderSummary(selected, focus)
        }
        if (estimateTokens(rendered) > maxTokens && selected.size == 1) {
            val only = selected.first()
            var cut = only.text.length
            while (cut > 16 && estimateTokens(rendered) > maxTokens) {
                cut = max(8, cut - max(8, cut / 6))
                selected[0] = only.copy(text = only.text.take(cut).trimEnd())
                rendered = renderSummary(selected, focus)
            }
        }
        return rendered
    }

    private fun renderSummary(candidates: List<Candidate>, focus: String): String {
        val sections = listOf(
            SECTION_PREFERENCE,
            SECTION_TODO,
            SECTION_DONE,
            SECTION_FACT,
            SECTION_ANCHOR,
            SECTION_PRIOR,
        )
        val builder = StringBuilder("【更早对话摘要】")
        if (focus.isNotBlank()) {
            builder.append("\n关注重点：").append(focus.take(80))
        }
        var hasRows = false
        sections.forEach { section ->
            val rows = candidates.filter { it.section == section }.sortedBy { it.order }
            if (rows.isNotEmpty()) {
                hasRows = true
                builder.append("\n[").append(section).append("]\n")
                builder.append(rows.joinToString("\n") { "• " + it.text })
            }
        }
        return if (hasRows) builder.toString() else ""
    }

    /** 清理终端控制符，按行筛选高价值内容后再切成句子 */
    private fun extractPieces(raw: String, focusTokens: List<String>): List<String> {
        val text = cleanTerminalText(raw)
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val chosenLines = if (lines.size <= MAX_LINES_PER_MESSAGE) {
            lines.withIndex().toList()
        } else {
            lines.withIndex()
                .sortedByDescending { lineSalience(it.value, focusTokens) }
                .take(MAX_LINES_PER_MESSAGE)
                .sortedBy { it.index }
        }
        val pieces = mutableListOf<String>()
        for ((_, line) in chosenLines) {
            if (isNoiseLine(line)) continue
            splitLineSentences(line).forEach { piece ->
                if (pieces.size < MAX_PIECES_PER_MESSAGE) pieces += piece
            }
            if (pieces.size >= MAX_PIECES_PER_MESSAGE) break
        }
        return pieces
    }

    private fun lineSalience(line: String, focusTokens: List<String>): Double {
        val lower = line.lowercase()
        var score = 0.0
        score += cueScore(lower, preferenceCues) * 1.5
        score += cueScore(lower, todoCues) * 1.3
        score += cueScore(lower, doneCues) * 0.8
        score += cueScore(lower, problemCues) * 1.4
        score += cueScore(lower, importantCues) * 0.8
        score += min(2.0, extractAnchors(line).size * 0.7)
        score += focusTokens.count { lower.contains(it) } * 2.0
        score += min(0.8, line.length / 300.0)
        return score
    }

    private fun isNoiseLine(line: String): Boolean {
        if (line == "```" || line.all { !it.isLetterOrDigit() && it !in "中文" }) return true
        if (line.length > 260 && line.count { it.isWhitespace() } < 4 &&
            extractAnchors(line).isEmpty() && !containsAny(line.lowercase(), problemCues)
        ) return true
        return false
    }

    private fun splitLineSentences(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        line.forEach { ch ->
            current.append(ch)
            if (ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?' || ch == '；' || ch == ';') {
                val piece = current.toString().trim()
                if (piece.isNotEmpty()) result += piece
                current.setLength(0)
            }
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) result += tail
        return result
    }

    fun cleanTerminalText(text: String): String = text
        .replace(ansiRegex, "")
        .replace(controlRegex, " ")
        .replace("\r\n", "\n")
        .replace('\r', '\n')

    private fun compactToolOutput(raw: String): String {
        val text = cleanTerminalText(raw)
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n{2,}"), "\n")
            .trim()
        if (text.length <= 2800) return text
        val lines = text.split('\n')
        val important = lines.filter { line ->
            val lower = line.lowercase()
            containsAny(lower, problemCues) || containsAny(lower, importantCues) || extractAnchors(line).isNotEmpty()
        }.distinct().take(6).joinToString("\n").take(800)
        val head = text.take(1300)
        val tail = text.takeLast(700)
        val builder = StringBuilder(head)
        if (important.isNotBlank()) builder.append("\n…（关键行）\n").append(important)
        builder.append("\n…（已压缩长输出）…\n").append(tail)
        return builder.toString()
    }

    private fun extractAnchors(text: String): List<String> {
        return anchorRegex.findAll(text)
            .map { match ->
                match.value.trim().trim('`').trimEnd('，', '。', '；', ')', '）', ']', ']')
            }
            .filter { it.length >= 3 }
            .distinct()
            .take(12)
            .toList()
    }

    private fun normalizationKey(text: String): String =
        text.lowercase().replace(Regex("[\\s，。；,.;:!?！？、·•\\[\\]()（）\"'“”‘’`]+"), "")

    private fun isNearDuplicate(a: String, b: String): Boolean {
        val na = normalizationKey(a)
        val nb = normalizationKey(b)
        if (na.isEmpty() || nb.isEmpty()) return false
        if (na == nb) return true
        if (min(na.length, nb.length) >= 14 && (na.contains(nb) || nb.contains(na))) return true
        return na.length >= 28 && nb.length >= 28 && na.take(28) == nb.take(28)
    }

    private fun cueScore(text: String, cues: List<String>): Int = cues.count { text.contains(it.lowercase()) }

    private fun containsAny(text: String, cues: List<String>): Boolean = cues.any { text.contains(it.lowercase()) }

    private const val SECTION_PREFERENCE = "用户偏好与要求"
    private const val SECTION_TODO = "未决问题与下一步"
    private const val SECTION_DONE = "已完成事项与产出"
    private const val SECTION_FACT = "重要事实与结论"
    private const val SECTION_ANCHOR = "关键标识"
    private const val SECTION_PRIOR = "既有背景摘要"
}
