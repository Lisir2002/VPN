package com.riolu.vpn.core.agent.multimodal

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** 上游拒绝本轮请求的归类；只有明确指向图片/多模态不支持时才判为 [UnsupportedMedia] */
enum class MediaErrorKind {
    /** 供应商或模型明确不支持图片/多模态内容，可触发降级选择 */
    UnsupportedMedia,

    /** 鉴权失败：密钥无效、过期或无权限，不能按不支持图片处理 */
    AuthDenied,

    /** 限流或额度不足 */
    RateLimited,

    /** 上游 5xx 服务异常 */
    ServerError,

    /** 网络层失败：超时、解析失败、连接中断 */
    NetworkError,

    /** 其余 4xx 或无法归类的错误，不臆断为图片不支持 */
    Unknown,
}

/** 错误归类结果，附带可展示的简短原因 */
data class MediaErrorOutcome(
    val kind: MediaErrorKind,
    val reason: String,
)

/**
 * 上游错误分类。
 *
 * 判定原则：网络错误、超时、鉴权、限流、5xx 一律不得误判为“不支持图片”；
 * 只有错误码与错误体都明确指向图像/视觉/多模态不支持时，才归为 [MediaErrorKind.UnsupportedMedia]。
 */
object MediaErrorClassifier {

    private val MEDIA_KEYWORDS = listOf(
        "image", "images", "vision", "visual", "media", "multimodal", "picture", "photo",
        "图片", "图像", "视觉", "不支持图片", "非图片",
    )

    private val UNSUPPORTED_CODES = setOf(400, 404, 415, 422)

    fun classify(httpCode: Int?, body: String?, networkReason: Throwable?): MediaErrorOutcome {
        if (networkReason != null) return networkOutcome(networkReason)

        val code = httpCode ?: 0
        when {
            code == 401 || code == 403 ->
                return MediaErrorOutcome(MediaErrorKind.AuthDenied, "密钥无效或没有权限")
            code == 429 ->
                return MediaErrorOutcome(MediaErrorKind.RateLimited, "请求过于频繁或额度不足")
            code in 500..599 ->
                return MediaErrorOutcome(MediaErrorKind.ServerError, "上游服务异常")
            code in UNSUPPORTED_CODES && looksLikeMediaUnsupported(body) ->
                return MediaErrorOutcome(
                    MediaErrorKind.UnsupportedMedia,
                    extractMessage(body).ifBlank { "当前模型或供应商不支持图片内容" },
                )
            code in 400..499 ->
                return MediaErrorOutcome(MediaErrorKind.Unknown, extractMessage(body).ifBlank { "请求参数被上游拒绝" })
            else ->
                return MediaErrorOutcome(MediaErrorKind.Unknown, "上游返回错误")
        }
    }

    private fun networkOutcome(error: Throwable): MediaErrorOutcome = when (error) {
        is SocketTimeoutException -> MediaErrorOutcome(MediaErrorKind.NetworkError, "连接或响应超时")
        is UnknownHostException -> MediaErrorOutcome(MediaErrorKind.NetworkError, "域名解析失败")
        is IOException -> MediaErrorOutcome(MediaErrorKind.NetworkError, "网络请求失败")
        else -> MediaErrorOutcome(MediaErrorKind.NetworkError, error.message ?: "网络连接失败")
    }

    private fun looksLikeMediaUnsupported(body: String?): Boolean {
        val text = extractMessage(body).lowercase()
        if (text.isBlank()) return false
        return MEDIA_KEYWORDS.any { keyword -> text.contains(keyword) }
    }

    /** 从常见错误体里取可读消息；解析失败时回退去掉标签的原始片段 */
    private fun extractMessage(body: String?): String {
        val raw = body?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val root = runCatching { org.json.JSONObject(raw) }.getOrNull()
        val error = root?.opt("error")
        val message = when (error) {
            is org.json.JSONObject -> error.optString("message").trim().ifBlank { error.optString("status").trim() }
            is String -> error.trim()
            else -> root?.optString("message")?.trim().orEmpty()
        }
        return message.replace(Regex("\\s+"), " ").take(200)
    }
}
