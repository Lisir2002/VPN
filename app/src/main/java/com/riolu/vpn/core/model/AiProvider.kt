package com.riolu.vpn.core.model

/**
 * AI 供应商的上游协议格式。
 *
 * 三家协议的默认地址与路径约定不同：
 * - OpenAI：Base URL 通常到 /v1 为止，普通聊天走 /chat/completions，
 *   开启 Response API 后改走 /responses；鉴权用 Authorization: Bearer。
 * - Anthropic：Base URL 到域名根，走 /v1/messages；鉴权用 x-api-key，
 *   并固定携带 anthropic-version 请求头。
 * - Gemini：Base URL 到域名根，普通生成走 /v1beta/models/{model}:generateContent，
 *   开启 Interactions API 后改走 /v1beta/interactions；鉴权用 x-goog-api-key。
 */
enum class AiProtocol(val label: String, val defaultBaseUrl: String) {
    OpenAi("OpenAI", "https://api.openai.com/v1"),
    Anthropic("Anthropic", "https://api.anthropic.com"),
    Gemini("Gemini", "https://generativelanguage.googleapis.com"),
}

/** 自定义请求头：名称不区分大小写，同名时完全覆盖该协议的默认头 */
data class HeaderEntry(
    val name: String,
    val value: String,
)

/** 从接口拉取到的一个模型：id 用于请求，displayName 只用于展示 */
data class AiModel(
    val id: String,
    val displayName: String = "",
)

/**
 * 一个 AI 供应商的接入配置。
 *
 * apiKey 与 headers 属于敏感信息，落盘走加密存储，不进普通偏好文件；
 * 其余开关与路径设置只是接入参数，随列表一起保存。
 */
data class AiProvider(
    val id: String,
    val name: String,
    val apiKey: String = "",
    val baseUrl: String = "",
    val headers: List<HeaderEntry> = emptyList(),
    val protocol: AiProtocol = AiProtocol.OpenAi,
    val enabled: Boolean = true,
    /** 0 表示不限制；正整数表示同时处理的 AI 请求上限，超出后排队等待 */
    val maxConcurrency: Int = 0,
    /** Base URL 即完整请求地址，不自动拼接默认路径 */
    val fullUrl: Boolean = false,
    /** OpenAI：改用新版 Responses API（/responses） */
    val responseApi: Boolean = false,
    /** Anthropic：为 system、工具与消息前缀打显式缓存断点（cache_control） */
    val cacheBreakpoints: Boolean = true,
    /** Gemini：改用新版 Interactions API（/v1beta/interactions） */
    val interactionsApi: Boolean = false,
    /** 最近一次拉取到的可用模型列表 */
    val models: List<AiModel> = emptyList(),
    /** 默认模型 id，空表示还没选 */
    val defaultModel: String = "",
) {
    /** 实际生效的 Base URL：留空时回落到该协议的默认地址 */
    val effectiveBaseUrl: String
        get() = baseUrl.trim().trimEnd('/').ifBlank { protocol.defaultBaseUrl.trimEnd('/') }
}

/**
 * 按供应商配置推导实际请求地址与默认请求头。
 *
 * 聊天、模型列表等后续调用统一从这里取地址与头，不各自拼路径：
 * 开启「完整 URL」时 Base URL 原样使用，否则按协议拼上默认路径；
 * 自定义请求头与默认头同名（忽略大小写）时整条替换，不做追加。
 */
object AiEndpoints {

    /** Anthropic Messages API 固定版本头，缺了会被服务端拒绝 */
    const val ANTHROPIC_VERSION = "2023-06-01"

    /** Gemini 普通生成地址里的模型占位符，调用方拿到具体模型后再替换 */
    const val MODEL_PLACEHOLDER = "{model}"

    /** 实际请求地址；model 为空时 Gemini 普通生成保留占位符 */
    fun endpoint(provider: AiProvider, model: String? = null): String {
        val base = provider.effectiveBaseUrl
        if (provider.fullUrl) return base
        return base + when (provider.protocol) {
            AiProtocol.OpenAi ->
                if (provider.responseApi) "/responses" else "/chat/completions"

            AiProtocol.Anthropic -> "/v1/messages"

            AiProtocol.Gemini ->
                if (provider.interactionsApi) {
                    "/v1beta/interactions"
                } else {
                    val name = model?.trim().orEmpty().ifBlank { MODEL_PLACEHOLDER }
                    "/v1beta/models/$name:generateContent"
                }
        }
    }

    /**
     * 拉取模型列表的地址。
     *
     * 普通模式按协议拼默认列表路径：OpenAI 拼 /models、Anthropic 拼 /v1/models、
     * Gemini 拼 /v1beta/models；开启「完整 URL」时从完整地址里去掉操作段再拼回来，
     * 例如 /chat/completions 或 /responses 去掉后接 /models，/v1/messages 去掉后接 /models。
     */
    fun modelsEndpoint(provider: AiProvider): String {
        val base = provider.effectiveBaseUrl
        if (!provider.fullUrl) {
            return base + when (provider.protocol) {
                AiProtocol.OpenAi -> "/models"
                AiProtocol.Anthropic -> "/v1/models"
                AiProtocol.Gemini -> "/v1beta/models"
            }
        }
        return when (provider.protocol) {
            AiProtocol.OpenAi -> {
                val root = base.removeSuffix("/chat/completions").removeSuffix("/responses").trimEnd('/')
                "$root/models"
            }

            AiProtocol.Anthropic -> {
                val root = base.removeSuffix("/messages").trimEnd('/')
                val last = root.substringAfterLast('/')
                if (last.matches(Regex("""v\d+(beta\d*)?"""))) "$root/models" else "$root/v1/models"
            }

            AiProtocol.Gemini -> {
                val trimmed = base.trimEnd('/')
                when {
                    trimmed.endsWith("/v1beta/interactions") ->
                        trimmed.removeSuffix("/interactions") + "/models"

                    trimmed.contains(":generateContent") -> {
                        val parent = trimmed.substringBefore(":generateContent").substringBeforeLast('/')
                        if (parent.endsWith("/models")) parent else "$parent/models"
                    }

                    else -> "$trimmed/models"
                }
            }
        }
    }

    /**
     * 该供应商的请求头（不含 Content-Type，由网络层统一设置）。
     * API Key 为空时不写鉴权头，方便接不需要密钥的本地网关。
     */
    fun defaultHeaders(provider: AiProvider): Map<String, String> {
        val key = provider.apiKey.trim()
        val merged = linkedMapOf<String, String>()
        when (provider.protocol) {
            AiProtocol.OpenAi -> if (key.isNotEmpty()) merged["Authorization"] = "Bearer $key"
            AiProtocol.Anthropic -> {
                if (key.isNotEmpty()) merged["x-api-key"] = key
                merged["anthropic-version"] = ANTHROPIC_VERSION
            }

            AiProtocol.Gemini -> if (key.isNotEmpty()) merged["x-goog-api-key"] = key
        }
        provider.headers.forEach { entry ->
            val name = entry.name.trim()
            if (name.isEmpty()) return@forEach
            // 同名头先摘掉默认值再写入，保证自定义值完全覆盖而不是叠加成两条
            val existing = merged.keys.firstOrNull { it.equals(name, ignoreCase = true) }
            if (existing != null) merged.remove(existing)
            merged[name] = entry.value
        }
        return merged
    }
}
