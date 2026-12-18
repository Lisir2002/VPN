package com.riolu.vpn.core.agent.grounding

import com.riolu.vpn.core.agent.WebSearchHit
import com.riolu.vpn.core.agent.WebSearchOptimizer
import java.net.URI
import java.util.Locale

/** 来源权威级别，用于排序加权与证据状态标注 */
enum class AuthorityTier {
    /** 官方文档/开发者站：docs、developer、help、learn 子域或官方文档路径 */
    OFFICIAL_DOC,

    /** 源码仓库：GitHub/GitLab/Gitee 等 */
    REPOSITORY,

    /** 政府、教育、非营利与国际机构域 */
    INSTITUTION,

    /** 普通公开网页 */
    GENERAL,

    /** 转载、聚合、问答社区与内容农场 */
    AGGREGATOR,

    /** 低质/占位/SEO 站 */
    LOW,
}

/** 带权威级别与加权分的排序结果 */
data class RankedHit(
    val hit: WebSearchHit,
    val tier: AuthorityTier,
    val score: Double,
)

/**
 * 来源分级与权威重排。
 *
 * 只使用可单测的域名/路径信号，不计算外链权重；规范化 URL 去重后，
 * 官方文档、源码仓库与机构来源优先，聚合转载与低质站降权。
 */
object SourceRank {

    private val REPOSITORY_DOMAINS = setOf(
        "github.com", "gitlab.com", "gitee.com", "bitbucket.org", "sr.ht", "sourcehut.org",
    )

    private val INSTITUTION_SUFFIXES = listOf(
        ".gov", ".gov.cn", ".edu", ".edu.cn", ".org", ".int", "who.int", "un.org", "acm.org",
    )

    private val AGGREGATOR_DOMAINS = setOf(
        "csdn.net", "jianshu.com", "cnblogs.com", "zhihu.com", "baidu.com", "so.com",
        "sogou.com", "51cto.com", "weixin.qq.com", "toutiao.com",
    )

    private val DOC_SUBDOMAINS = listOf("docs.", "developer.", "help.", "learn.", "developer.")

    /** 按 URL 判定权威级别 */
    fun tierOf(url: String): AuthorityTier {
        val host = runCatching { URI(url.trim()).host }.getOrNull()?.lowercase(Locale.ROOT).orEmpty()
        if (host.isEmpty()) return AuthorityTier.GENERAL
        val domain = host.removePrefix("www.")
        when {
            domain in REPOSITORY_DOMAINS -> return AuthorityTier.REPOSITORY
            DOC_SUBDOMAINS.any { host.startsWith(it) } -> return AuthorityTier.OFFICIAL_DOC
            INSTITUTION_SUFFIXES.any { domain == it.removePrefix(".") || domain.endsWith(it) } -> return AuthorityTier.INSTITUTION
            AGGREGATOR_DOMAINS.any { domain == it || domain.endsWith(".$it") } -> return AuthorityTier.AGGREGATOR
            else -> return AuthorityTier.GENERAL
        }
    }

    /**
     * 跨来源融合重排：规范化 URL 去重，叠加权威级别权重与词法相关性分。
     */
    fun rank(query: String, hits: List<WebSearchHit>, limit: Int): List<RankedHit> {
        if (limit <= 0 || hits.isEmpty()) return emptyList()
        val byUrl = linkedMapOf<String, WebSearchHit>()
        for (hit in hits) {
            val key = WebSearchOptimizer.canonicalUrl(hit.url)
            byUrl.putIfAbsent(key, hit)
        }
        val terms = WebSearchOptimizer.queryTerms(query)
        val ranked = byUrl.values.map { hit ->
            val tier = tierOf(hit.url)
            val score = hit.score + tierWeight(tier) + lexicalScore(terms, hit)
            RankedHit(hit, tier, score)
        }.sortedWith(compareByDescending<RankedHit> { it.score }.thenByDescending { it.hit.title.length })
        return ranked.take(limit)
    }

    private fun tierWeight(tier: AuthorityTier): Double = when (tier) {
        AuthorityTier.OFFICIAL_DOC -> 0.30
        AuthorityTier.INSTITUTION -> 0.25
        AuthorityTier.REPOSITORY -> 0.20
        AuthorityTier.GENERAL -> 0.0
        AuthorityTier.AGGREGATOR -> -0.15
        AuthorityTier.LOW -> -0.30
    }

    private fun lexicalScore(terms: Set<String>, hit: WebSearchHit): Double {
        if (terms.isEmpty()) return 0.0
        val title = hit.title.lowercase(Locale.ROOT)
        val body = (hit.snippet + " " + hit.url).lowercase(Locale.ROOT)
        var titleHits = 0
        var bodyHits = 0
        for (term in terms) {
            if (title.contains(term)) titleHits++
            if (body.contains(term)) bodyHits++
        }
        return (titleHits * 2.0 + bodyHits * 0.6) / (terms.size * 2.6)
    }
}
