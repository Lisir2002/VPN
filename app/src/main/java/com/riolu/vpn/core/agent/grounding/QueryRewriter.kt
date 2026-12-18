package com.riolu.vpn.core.agent.grounding

import com.riolu.vpn.core.agent.WebSearchOptimizer
import java.util.Locale

/**
 * 查询清理、拆分与改写。
 *
 * 只保留对召回有意义的实体与限定词，去掉寒暄、礼貌前缀与句末语气词；
 * 复杂问题按既有规则拆成子查询，结果去重并限制数量，避免无意义放大检索量。
 */
object QueryRewriter {

    private val GREETINGS = listOf("请问", "帮我", "麻烦你", "麻烦", "请", "帮个忙", "帮一下")
    private val SEARCH_VERBS = listOf(
        "搜索一下", "搜一下", "查找", "查一下", "查询", "搜索", "找一下", "找找", "找",
        "了解一下", "看一下", "看看",
    )

    private val TRAILING_PARTICLES = Regex("[呢吗嘛啊呀？?！!。，,、\\s]+$")

    /** 清理单条查询：反复去掉寒暄与搜索动词前缀，去空白与句末语气词 */
    fun clean(question: String): String {
        var text = question.replace(Regex("\\s+"), " ").trim()
        var changed = true
        while (changed) {
            changed = false
            for (token in GREETINGS + SEARCH_VERBS) {
                if (text.startsWith(token)) {
                    text = text.removePrefix(token).trim()
                    changed = true
                }
            }
        }
        return TRAILING_PARTICLES.replace(text.ifBlank { question.trim() }, "").trim()
    }

    /**
     * 生成召回用子查询列表。原查询保留；复杂问题额外拆分，去重后截断到 [maxQueries]。
     * 拆分复用 [WebSearchOptimizer.buildQueries] 的分句与对比规则。
     */
    fun rewrite(question: String, maxQueries: Int = 3): List<String> {
        val base = clean(question)
        if (base.isEmpty()) return emptyList()
        val queries = WebSearchOptimizer.buildQueries(base, maxQueries).map { clean(it) }
        return queries.filter { it.length >= 2 }.distinct().take(maxQueries.coerceIn(1, 5))
    }

    /** 判断查询是否仍包含私有敏感信号，避免把整句私人诉求带入联网关键词 */
    fun looksPrivate(question: String): Boolean {
        val lower = question.lowercase(Locale.ROOT)
        return listOf("密码", "密钥", "token", "cookie", "身份证", "银行卡", "手机号").any { lower.contains(it) }
    }
}
