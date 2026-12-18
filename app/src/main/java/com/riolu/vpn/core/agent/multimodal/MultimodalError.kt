package com.riolu.vpn.core.agent.multimodal

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** 上游拒绝本轮请求的归类；只有明确指向图片/多模态能力缺失时才判为 [UnsupportedMedia] */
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

    /** 尺寸、格式、分辨率、参数、内容审核等请求不合规；模型本身可能支持图片，不触发 OCR 降级 */
    InvalidRequest,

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
 * 只有错误码与错误体都明确指向图像/视觉/多模态“能力缺失”时，才归为
 * [MediaErrorKind.UnsupportedMedia]。
 *
 * 各协议官方错误体结构与状态码来源：
 * - OpenAI：`{"error":{"message","type","code"}}`，400 BadRequest / 404 NotFound /
 *   422 UnprocessableEntity，见 https://platform.openai.com/docs/guides/error-codes
 * - Anthropic：`{"type":"error","error":{"type":"invalid_request_error","message"}}`，
 *   400 invalid_request_error / 404 not_found_error / 413 request_too_large，
 *   见 https://docs.anthropic.com/claude/reference/errors
 * - Gemini：`{"error":{"code","message","status"}}`，400 INVALID_ARGUMENT，
 *   见 https://ai.google.dev/gemini-api/docs/generate-content/api-errors
 *
 * 三家官方规范都没有为“模型缺少视觉能力”预留专用错误码或类型，能力判断只能结合错误
 * 消息措辞；尺寸、格式、分辨率、额度、内容审核等合规性表述即使包含图片词，也不算能力
 * 缺失。
 */
object MediaErrorClassifier {

    /** 指向图片/视觉/多模态本身的词 */
    private val MEDIA_KEYWORDS = listOf(
        "image", "images", "vision", "visual", "media", "multimodal", "picture", "photo",
        "图片", "图像", "视觉", "多模态",
    )

    /** 明确表达“该模型/供应商不具备此能力”的措辞 */
    private val CAPABILITY_PHRASES = listOf(
        "not support", "not supported", "unsupported", "cannot process", "cannot handle",
        "does not accept", "do not accept", "vision not enabled", "vision unavailable",
        "no vision", "only supported by certain models",
        "不支持图片", "不支持图像", "不支持视觉", "不支持多模态", "无法处理图片",
        "无法处理图像", "未开通视觉", "不具备视觉",
    )

    /** 合规性拒绝：模型可能支持图片，只是本次请求不合规，不得判为能力缺失 */
    private val COMPLIANCE_PHRASES = listOf(
        // 尺寸、分辨率、画幅
        "exceed", "maximum size", "max size", "size limit", "too large", "resolution",
        "dimensions", "pixels", "aspect ratio", "width", "height",
        // 格式、类型、编码
        "format", "mime", "invalid image", "file type",
        // 内容审核与安全
        "moderation", "safety", "content policy", "blocked", "flagged", "sensitive",
        "敏感", "审核", "违规", "内容安全",
        // 额度、计费
        "quota", "balance", "billing", "额度",
        // 中文尺寸/超限
        "超过", "大小不能",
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
            code in UNSUPPORTED_CODES -> {
                val text = combinedText(body)
                return when {
                    looksLikeComplianceRejection(text) ->
                        MediaErrorOutcome(
                            MediaErrorKind.InvalidRequest,
                            extractMessage(body).ifBlank { "请求参数或内容被上游拒绝" },
                        )
                    looksLikeCapabilityUnsupported(text) ->
                        MediaErrorOutcome(
                            MediaErrorKind.UnsupportedMedia,
                            extractMessage(body).ifBlank { "当前模型或供应商不支持图片内容" },
                        )
                    else ->
                        MediaErrorOutcome(
                            MediaErrorKind.Unknown,
                            extractMessage(body).ifBlank { "请求被上游拒绝" },
                        )
                }
            }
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

    /** 合规性拒绝优先于能力判断：先命中尺寸/格式/审核等措辞即排除能力缺失 */
    private fun looksLikeComplianceRejection(text: String): Boolean =
        COMPLIANCE_PHRASES.any { phrase -> text.contains(phrase) }

    /** 能力缺失需同时命中媒体词与“无能力”表述，任一缺失都不判为 UnsupportedMedia */
    private fun looksLikeCapabilityUnsupported(text: String): Boolean {
        if (text.isBlank()) return false
        val hasMedia = MEDIA_KEYWORDS.any { keyword -> text.contains(keyword) }
        val hasCapability = CAPABILITY_PHRASES.any { phrase -> text.contains(phrase) }
        return hasMedia && hasCapability
    }

    /** 合并消息、错误类型、状态与错误码，避免能力原因落在非 message 字段时被漏判 */
    private fun combinedText(body: String?): String {
        val raw = body?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val root = runCatching { org.json.JSONObject(raw) }.getOrNull()
        val error = root?.opt("error")
        val errorObj = error as? org.json.JSONObject
        val parts = listOf(
            errorObj?.optString("message").orEmpty(),
            errorObj?.optString("type").orEmpty(),
            errorObj?.optString("status").orEmpty(),
            errorObj?.optString("code").orEmpty(),
            root?.optString("message").orEmpty(),
        )
        return parts.joinToString(" ").lowercase().replace(Regex("\\s+"), " ").trim()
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
