package com.riolu.vpn.core.agent.grounding

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 单条证据陈述的支撑状态 */
enum class EvidenceStatus {
    /** 有来源支撑 */
    SUPPORT,

    /** 与其他来源结论冲突 */
    CONFLICT,

    /** 仅单一来源，缺少交叉验证 */
    SINGLE_SOURCE,

    /** 来源时间过旧，可能已过期 */
    STALE,

    /** 转载、聚合或低质二手来源 */
    SECONDARY,

    /** 没有可用证据 */
    INSUFFICIENT,
}

/** 一条绑定到具体来源的证据陈述 */
data class EvidenceClaim(
    val claim: String,
    val sourceUrl: String,
    val title: String = "",
    val published: String = "",
    val snippet: String = "",
    val fetchedAtMs: Long = 0,
    val tier: AuthorityTier = AuthorityTier.GENERAL,
    val status: EvidenceStatus = EvidenceStatus.SUPPORT,
)

/** 一批证据的评估结果：是否充分、是否存在冲突与可读备注 */
data class EvidenceBundle(
    val claims: List<EvidenceClaim>,
    val conflict: Boolean,
    val sufficient: Boolean,
    val notes: List<String>,
)

/**
 * 证据充分性与冲突评估。
 *
 * 本层只做确定性状态标注，不做句级 NLI 蕴含判定；后者为后续预留。
 * 单源、过期、二手来源会被显式标记；多源冲突并列呈现，不强行统一。
 */
object EvidenceAssessor {

    const val STALE_AGE_MS = 2L * 365 * 24 * 3600 * 1000

    private val VALUE_TOKEN = Regex("""\d+(?:\.\d+)?%?|v?\d+\.\d+(?:\.\d+)?|¥\s?\d+|\$\s?\d+""")

    fun assess(claims: List<EvidenceClaim>, nowMs: Long): EvidenceBundle {
        if (claims.isEmpty()) {
            return EvidenceBundle(
                claims = emptyList(),
                conflict = false,
                sufficient = false,
                notes = listOf("没有可用证据，结论需标注为未核实"),
            )
        }

        val grouped = claims.groupBy { it.claim.trim().lowercase(Locale.ROOT) }
        val notes = mutableListOf<String>()
        var conflict = false

        val evaluated = claims.map { claim ->
            val group = grouped.getValue(claim.claim.trim().lowercase(Locale.ROOT))
            val groupConflict = groupConflict(group)
            if (groupConflict) conflict = true
            val status = statusOf(claim, group.size, groupConflict, nowMs)
            claim.copy(status = status)
        }

        val secondaryOrStale = evaluated.all {
            it.status == EvidenceStatus.SECONDARY || it.status == EvidenceStatus.STALE
        }
        val sufficient = evaluated.any { it.status == EvidenceStatus.SUPPORT || it.status == EvidenceStatus.SINGLE_SOURCE }
                && !secondaryOrStale

        if (evaluated.any { it.status == EvidenceStatus.SINGLE_SOURCE }) notes += "结论仅来自单一来源，缺少交叉验证"
        if (evaluated.any { it.status == EvidenceStatus.STALE }) notes += "部分来源时间较旧，请注意时效"
        if (evaluated.any { it.status == EvidenceStatus.SECONDARY }) notes += "部分来源为转载或聚合二手信息"
        if (conflict) notes += "不同来源存在冲突，已并列呈现，未强行统一"
        if (!sufficient) notes += "证据不足，确定性结论需保留不确定性"

        return EvidenceBundle(evaluated, conflict, sufficient, notes)
    }

    private fun statusOf(
        claim: EvidenceClaim,
        groupSize: Int,
        groupConflict: Boolean,
        nowMs: Long,
    ): EvidenceStatus {
        if (claim.tier == AuthorityTier.AGGREGATOR || claim.tier == AuthorityTier.LOW) {
            return EvidenceStatus.SECONDARY
        }
        if (isStale(claim.published, nowMs)) return EvidenceStatus.STALE
        if (groupConflict && VALUE_TOKEN.containsMatchIn(claim.snippet)) return EvidenceStatus.CONFLICT
        if (groupSize == 1) return EvidenceStatus.SINGLE_SOURCE
        return EvidenceStatus.SUPPORT
    }

    /** 同组内两条来源的关键数值/版本/价格标记不一致即视为冲突；无标记不臆断冲突 */
    private fun groupConflict(group: List<EvidenceClaim>): Boolean {
        if (group.size <= 1) return false
        val tokenSets = group.map { VALUE_TOKEN.findAll(it.snippet).map { t -> t.value }.toSet() }
            .filter { it.isNotEmpty() }
        if (tokenSets.size < 2) return false
        val first = tokenSets.first()
        return tokenSets.any { it != first }
    }

    private fun isStale(published: String, nowMs: Long): Boolean {
        val date = parseDate(published) ?: return false
        return nowMs - date.time > STALE_AGE_MS
    }

    private fun parseDate(value: String): Date? {
        val text = value.trim()
        if (text.isEmpty()) return null
        val format = when {
            text.length >= 10 && text[4] == '-' -> "yyyy-MM-dd"
            else -> return null
        }
        return runCatching {
            SimpleDateFormat(format, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(text.take(10))
        }.getOrNull()
    }
}
