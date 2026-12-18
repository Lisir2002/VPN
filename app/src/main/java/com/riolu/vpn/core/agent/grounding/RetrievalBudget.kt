package com.riolu.vpn.core.agent.grounding

/**
 * 检索停止预算。
 *
 * 覆盖补搜轮次、耗时、结果条数与上下文字符数；任一上限到达即停止，
 * 由上层收敛为“证据不足/未能核实”的表达，不进入无限补搜循环。
 */
data class RetrievalBudget(
    val maxRounds: Int = DEFAULT_MAX_ROUNDS,
    val maxElapsedMs: Long = DEFAULT_MAX_ELAPSED_MS,
    val maxResults: Int = DEFAULT_MAX_RESULTS,
    val maxContextChars: Int = DEFAULT_MAX_CONTEXT_CHARS,
    val rounds: Int = 0,
    val elapsedMs: Long = 0,
    val results: Int = 0,
    val contextChars: Int = 0,
) {
    /** 哪一项预算先耗尽；未耗尽返回 null */
    val stopReason: String? = when {
        rounds >= maxRounds -> "达到补搜轮次上限"
        elapsedMs >= maxElapsedMs -> "达到检索耗时上限"
        results >= maxResults -> "达到结果条数上限"
        contextChars >= maxContextChars -> "达到上下文长度上限"
        else -> null
    }

    val exhausted: Boolean get() = stopReason != null

    /** 记录完成一轮补搜后的预算快照 */
    fun record(rounds: Int, elapsedMs: Long, results: Int, contextChars: Int): RetrievalBudget =
        copy(
            rounds = rounds,
            elapsedMs = elapsedMs,
            results = results,
            contextChars = contextChars,
        )

    companion object {
        const val DEFAULT_MAX_ROUNDS = 3
        const val DEFAULT_MAX_ELAPSED_MS = 60_000L
        const val DEFAULT_MAX_RESULTS = 10
        const val DEFAULT_MAX_CONTEXT_CHARS = 12_000
    }
}
