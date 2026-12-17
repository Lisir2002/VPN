package com.riolu.vpn.core.agent

import java.util.Locale

/** 搜索失败的统一归因，避免模型把空结果、限流、风控拒绝混为一谈 */
enum class SearchFailureCode {
    AUTH_REQUIRED,
    RATE_LIMITED,
    BLOCKED_BY_FILTER,
    NETWORK_ERROR,
    PARSE_ERROR,
    EMPTY_RESULT,
    UNKNOWN,
}

object SearchFailureClassifier {

    /** 根据多条通道的错误信息综合判断最可能的失败原因 */
    fun classify(signals: List<String>): SearchFailureCode {
        val text = signals.joinToString("\n").lowercase(Locale.ROOT)
        if (text.isBlank()) return SearchFailureCode.UNKNOWN
        return when {
            containsAny(
                text,
                "rate limit",
                "secondary rate",
                "too many requests",
                "abuse detection",
                "api limit",
                "http 429",
                "429",
                "限流",
                "请求过于频繁",
            ) -> SearchFailureCode.RATE_LIMITED

            containsAny(
                text,
                "bad credentials",
                "requires authentication",
                "authentication required",
                "not authenticated",
                "http 401",
                "401",
                "未授权",
                "需要登录",
            ) -> SearchFailureCode.AUTH_REQUIRED

            containsAny(
                text,
                "high risk",
                "considered high risk",
                "content_filter",
                "content filter",
                "rejected because",
                "request was rejected",
                "access denied",
                "blocked by",
                "forbidden",
                "http 403",
                "captcha",
                "风控",
                "访问被拒绝",
            ) -> SearchFailureCode.BLOCKED_BY_FILTER

            containsAny(
                text,
                "timeout",
                "timed out",
                "connection",
                "connect",
                "resolve",
                "unknownhost",
                "network",
                "ssl",
                "http 5",
                "http 50",
                "http 502",
                "http 503",
                "http 504",
                "超时",
                "连接失败",
            ) -> SearchFailureCode.NETWORK_ERROR

            containsAny(
                text,
                "解析",
                "parse",
                "没有返回内嵌",
                "缺少",
                "不是有效 json",
                "结构异常",
                "invalid json",
            ) -> SearchFailureCode.PARSE_ERROR

            containsAny(text, "没有找到", "no results", "empty result", "0 条", "未找到") ->
                SearchFailureCode.EMPTY_RESULT

            else -> SearchFailureCode.UNKNOWN
        }
    }

    /** 仅网络瞬时故障和 429 值得自动重试；风控、鉴权、解析错误重试只会浪费额度 */
    fun isRetryable(message: String?): Boolean {
        if (message.isNullOrBlank()) return true
        val lower = message.lowercase(Locale.ROOT)
        if (containsAny(lower, "high risk", "content_filter", "rejected because", "http 401", "http 403", "http 404")) {
            return false
        }
        val code = classify(listOf(message))
        return code == SearchFailureCode.NETWORK_ERROR || lower.contains("429") || lower.contains("rate limit")
    }

    fun describe(code: SearchFailureCode): String = when (code) {
        SearchFailureCode.AUTH_REQUIRED ->
            "上游要求登录或凭据，公开搜索通道暂不可用；可改用 engine=bing 并带 site=github.com。"
        SearchFailureCode.RATE_LIMITED ->
            "触发了上游访问频率限制，请稍后重试；本次没有重复消耗额度。"
        SearchFailureCode.BLOCKED_BY_FILTER ->
            "请求被上游安全策略拒绝，不代表仓库不存在；可稍后换更具体的关键词重试，或改用 engine=bing 并带 site=github.com。"
        SearchFailureCode.NETWORK_ERROR ->
            "网络连接失败或超时，稍后重试可能恢复。"
        SearchFailureCode.PARSE_ERROR ->
            "上游页面结构异常或解析失败，可换关键词重试，或改用 engine=bing 并带 site=github.com。"
        SearchFailureCode.EMPTY_RESULT ->
            "GitHub 确实没有返回匹配仓库，请换更具体或更短的关键词。"
        SearchFailureCode.UNKNOWN ->
            "未识别的上游错误，可稍后重试，或改用 engine=bing 并带 site=github.com。"
    }

    private fun containsAny(text: String, vararg needles: String): Boolean =
        needles.any { text.contains(it) }
}
