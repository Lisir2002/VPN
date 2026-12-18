package com.riolu.vpn.core.agent.grounding

import java.util.Locale

/**
 * 网页抓取失败归类的纯判定。
 *
 * 登录墙/付费墙、JS 渲染、超时、超大页面、非文本、编码损坏、HTTP 错误分别归类；
 * 失败页与验证页不得当作正文。归类只依据状态码与错误消息中的确定性信号。
 */
object FetchErrorClassifier {

    fun classify(status: Int?, message: String?, bodyHint: String? = null): FetchError {
        val text = listOf(message.orEmpty(), bodyHint.orEmpty()).joinToString(" ").lowercase(Locale.ROOT)
        return when {
            containsAny(text, "timeout", "timed out", "超时", "连接超时") -> FetchError.TIMEOUT
            containsAny(text, "超大", "体积过大", "too large", "oversized", "max-filesize") -> FetchError.OVERSIZED
            containsAny(text, "binary", "二进制", "非文本", "image", "archive", "压缩包") -> FetchError.NON_TEXT
            containsAny(text, "编码", "charset", "decode", "解码", "corrupt") -> FetchError.ENCODING_CORRUPT
            containsAny(text, "login", "sign in", "登录", "付费", "paywall", "subscription", "订阅") -> FetchError.LOGIN_PAYWALL
            containsAny(text, "401", "unauthorized", "未授权") -> FetchError.LOGIN_PAYWALL
            containsAny(text, "403", "forbidden", "blocked", "风控", "访问被拒绝", "captcha", "验证") -> FetchError.BLOCKED
            status != null && status in 400..599 -> FetchError.HTTP_ERROR
            else -> FetchError.UNKNOWN
        }
    }

    /** 静态正文过短且脚本占比高，提示页面可能依赖 JS 动态渲染 */
    fun looksLikeJsRender(html: String, readableText: String): Boolean {
        if (readableText.length >= 200) return false
        val scriptCount = Regex("<script\\b", RegexOption.IGNORE_CASE).findAll(html).count()
        return scriptCount >= 3 && readableText.length < 80
    }

    /** 人读错误说明，供工具结果直接展示 */
    fun describe(error: FetchError): String = when (error) {
        FetchError.LOGIN_PAYWALL -> "目标页面需要登录或付费才能查看，公开抓取无法取得正文"
        FetchError.JS_RENDER -> "页面由脚本动态渲染，静态 HTML 中没有可读正文"
        FetchError.TIMEOUT -> "连接或响应超时，可稍后重试"
        FetchError.OVERSIZED -> "页面体积超过抓取上限"
        FetchError.NON_TEXT -> "目标不是可读文本网页，应走文件下载与文档提取链路"
        FetchError.ENCODING_CORRUPT -> "页面编码损坏或无法解码"
        FetchError.HTTP_ERROR -> "上游返回 HTTP 错误状态码"
        FetchError.BLOCKED -> "请求被站点访问策略或风控拦截"
        FetchError.UNKNOWN -> "抓取失败，原因未能归类"
    }

    private fun containsAny(text: String, vararg needles: String): Boolean =
        needles.any { text.contains(it) }
}
