package com.riolu.vpn.core.agent

import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** 向量库里一条候选记忆的元数据 */
data class MemoryRecord(
    val id: Long,
    val content: String,
    val vectorScore: Double,
    val kind: String = "fact",
    val importance: Double = 0.5,
    val createdAtMillis: Long = 0L,
    val accessCount: Int = 0,
)

/** 混合重排后的记忆结果 */
data class MemoryRankedHit(
    val record: MemoryRecord,
    val finalScore: Double,
    val lexicalScore: Double,
    val anchorScore: Double,
    val recencyFactor: Double,
)

/**
 * 记忆库的本地确定性排序与规范化。
 *
 * 只依赖文本本身，不调用额外模型：把向量相似度、关键词覆盖、关键标识命中、
 * 时间衰减（软惩罚不删除）和重要度合成一个综合分，供 PostgreSQL 记忆库检索使用。
 */
object MemoryRanking {

    val ALLOWED_KINDS = setOf("preference", "fact", "task", "conclusion", "general")

    private val preferenceCues = listOf("喜欢", "偏好", "希望", "要求", "不要", "必须", "记住", "以后", "每次", "习惯", "prefer")
    private val taskCues = listOf("待办", "下一步", "接下来", "未完成", "稍后", "继续", "还需要", "TODO", "待确认")
    private val conclusionCues = listOf("已完成", "完成了", "结论", "总结", "成功", "结果", "决定", "方案")
    private val importantCues = listOf("注意", "关键", "核心", "必须", "记住", "禁止", "重要")
    private val temporalCues = listOf("之前", "以前", "过去", "当时", "上次", "上一次", "曾经", "昨天", "去年", "历史", "原来", "旧", "last", "previous", "earlier", "ago", "yesterday", "history")

    private val englishStopWords = setOf(
        "the", "and", "to", "of", "is", "a", "in", "for", "on", "with", "that", "this", "it", "be", "are",
        "as", "at", "by", "or", "an", "from", "we", "you", "i", "me", "my", "can", "will", "not", "do", "does",
    )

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
    private val termRegex = Regex("[a-z0-9_]{2,}")

    /** 归一化记忆文本：去掉空字符并压缩空白 */
    fun normalizeContent(text: String): String =
        text.replace("\u0000", "").trim().replace(Regex("\\s+"), " ")

    /** 内容指纹：忽略大小写与空白差异，用于 store 去重 */
    fun contentHash(text: String): String {
        val normalized = normalizeContent(text).lowercase(Locale.ROOT)
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun normalizeKind(kind: String, content: String = ""): String {
        val cleaned = kind.trim().lowercase(Locale.ROOT)
        val mapped = when (cleaned) {
            "preference", "偏好", "喜好", "习惯" -> "preference"
            "task", "任务", "待办", "目标" -> "task"
            "conclusion", "结论", "决定", "方案" -> "conclusion"
            "general", "其他", "其它" -> "general"
            "fact", "事实", "info", "information" -> "fact"
            else -> cleaned
        }
        if (mapped in ALLOWED_KINDS) return mapped
        if (cleaned.isNotEmpty()) return "fact"
        val lower = content.lowercase(Locale.ROOT)
        return when {
            preferenceCues.any { lower.contains(it) } -> "preference"
            taskCues.any { lower.contains(it) } -> "task"
            conclusionCues.any { lower.contains(it) } -> "conclusion"
            else -> "fact"
        }
    }

    /** search 的 kind 过滤：空、all、any 表示不过滤 */
    fun normalizeKindFilter(kind: String): String {
        val cleaned = kind.trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty() || cleaned == "all" || cleaned == "any") return ""
        return if (cleaned in ALLOWED_KINDS) cleaned else ""
    }

    fun inferImportance(content: String, kind: String): Double {
        val lower = content.lowercase(Locale.ROOT)
        val base = when (kind) {
            "preference" -> 0.78
            "conclusion" -> 0.66
            "task" -> 0.64
            "general" -> 0.45
            else -> 0.5
        }
        val bonus = if (importantCues.any { lower.contains(it) }) 0.1 else 0.0
        return (base + bonus).coerceIn(0.1, 1.0)
    }

    fun isTemporalQuery(query: String): Boolean {
        val lower = query.lowercase(Locale.ROOT)
        return temporalCues.any { lower.contains(it) }
    }

    /** 关键词集合：中文按二元组，英文按单词与数字标识 */
    fun termSet(text: String): Set<String> {
        val lower = text.lowercase(Locale.ROOT)
        val terms = LinkedHashSet<String>()
        val cjkRun = StringBuilder()
        fun flushCjk() {
            if (cjkRun.isEmpty()) return
            val run = cjkRun.toString()
            if (run.length == 1) {
                terms += run
            } else {
                for (i in 0 until run.length - 1) terms += run.substring(i, i + 2)
            }
            cjkRun.setLength(0)
        }
        lower.forEach { ch ->
            if (ch.code in 0x4E00..0x9FFF) {
                cjkRun.append(ch)
            } else {
                flushCjk()
            }
        }
        flushCjk()
        termRegex.findAll(lower).forEach { match ->
            val word = match.value
            if (word.length >= 2 && word !in englishStopWords && !word.all { it.isDigit() && word.length > 4 }) {
                terms += word
            }
        }
        return terms
    }

    /** 关键标识：链接、路径、版本号、函数名、短哈希、文件名等需要原样保留的片段 */
    fun extractAnchors(text: String): Set<String> {
        return anchorRegex.findAll(text)
            .map { it.value.trim().trim('`').trimEnd('，', '。', '；', ')', '）', ']', ']') }
            .filter { it.length >= 3 }
            .map { it.lowercase(Locale.ROOT) }
            .toSet()
    }

    fun lexicalScore(query: String, content: String): Double {
        val queryTerms = termSet(query)
        if (queryTerms.isEmpty()) return 0.0
        val contentLower = content.lowercase(Locale.ROOT)
        val matched = queryTerms.count { contentLower.contains(it) }
        return (matched.toDouble() / queryTerms.size).coerceIn(0.0, 1.0)
    }

    fun anchorScore(query: String, content: String): Double {
        val queryAnchors = extractAnchors(query)
        if (queryAnchors.isEmpty()) return 0.0
        val contentAnchors = extractAnchors(content)
        val contentLower = content.lowercase(Locale.ROOT)
        val matched = queryAnchors.count { anchor ->
            anchor in contentAnchors || contentLower.contains(anchor)
        }
        return (matched.toDouble() / queryAnchors.size).coerceIn(0.0, 1.0)
    }

    /** 时间衰减系数：新记忆最多 1.5，30 天后约 0.9，低于 0.3 封底；询问历史时不惩罚旧记忆 */
    fun recencyFactor(createdAtMillis: Long, nowMillis: Long, temporalQuery: Boolean): Double {
        if (temporalQuery) return 1.0
        if (createdAtMillis <= 0L || nowMillis <= createdAtMillis) return 1.5
        val ageDays = (nowMillis - createdAtMillis).toDouble() / 86_400_000.0
        return (0.3 + 1.2 * 0.5.pow(ageDays / 30.0)).coerceIn(0.3, 1.5)
    }

    fun rank(
        query: String,
        candidates: List<MemoryRecord>,
        limit: Int,
        nowMillis: Long = System.currentTimeMillis(),
        minScore: Double = 0.0,
    ): List<MemoryRankedHit> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()
        val temporal = isTemporalQuery(query)
        val floor = minScore.coerceIn(0.0, 1.0)
        return candidates.map { record ->
            val vector = record.vectorScore.coerceIn(0.0, 1.0)
            val lexical = lexicalScore(query, record.content)
            val anchor = anchorScore(query, record.content)
            val recency = recencyFactor(record.createdAtMillis, nowMillis, temporal)
            val importanceBoost = 0.95 + 0.1 * record.importance.coerceIn(0.0, 1.0)
            val reinforcement = 1.0 + min(0.05, ln(1.0 + max(0, record.accessCount).toDouble()) * 0.01)
            val fused = (vector * 0.60 + lexical * 0.22 + anchor * 0.18) * recency * importanceBoost * reinforcement
            MemoryRankedHit(
                record = record,
                finalScore = fused.coerceAtMost(1.5),
                lexicalScore = lexical,
                anchorScore = anchor,
                recencyFactor = recency,
            )
        }.filter { it.finalScore >= floor }
            .sortedWith(
                compareByDescending<MemoryRankedHit> { it.finalScore }
                    .thenByDescending { it.record.vectorScore }
                    .thenByDescending { it.record.createdAtMillis },
            )
            .take(limit)
    }
}
