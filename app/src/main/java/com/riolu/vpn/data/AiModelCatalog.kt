package com.riolu.vpn.data

import com.riolu.vpn.core.model.AiEndpoints
import com.riolu.vpn.core.model.AiModel
import com.riolu.vpn.core.model.AiProtocol
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * 通过当前供应商配置拉取可用模型列表。
 *
 * 地址与请求头都从 [AiEndpoints] 推导，支持三家协议的分页参数：
 * OpenAI 一次返回全部；Anthropic 用 limit / after_id 翻页；
 * Gemini 用 pageSize / pageToken 翻页，并按 supportedGenerationMethods 过滤掉不能生成内容的模型。
 */
object AiModelCatalog {

    private const val TAG = "AiModels"
    private const val PAGE_LIMIT = 1000
    private const val MAX_PAGES = 5

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        // 只允许 https 内部跳转，禁止被重定向降级到明文
        .followSslRedirects(false)
        .build()

    /** 一页响应：模型列表与下一页游标（没有下一页时为空） */
    internal data class ModelPage(
        val models: List<AiModel>,
        val nextToken: String? = null,
    )

    /** 拉取模型列表：翻页合并、按 id 去重；失败时返回一句能看懂的原因 */
    suspend fun fetch(provider: AiProvider): Result<List<AiModel>> = withContext(Dispatchers.IO) {
        val merged = linkedMapOf<String, AiModel>()
        var token: String? = null
        var pages = 0
        try {
            while (pages < MAX_PAGES) {
                val page = parsePage(provider.protocol, requestPage(provider, token))
                pages++
                page.models.forEach { merged.putIfAbsent(it.id, it) }
                val next = page.nextToken?.takeIf { it.isNotBlank() && it != token }
                if (next == null) break
                token = next
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            val reason = readableReason(error, provider)
            RioluLogger.w(TAG, "拉取模型失败：${provider.name}（${provider.protocol.label}），$reason")
            return@withContext Result.failure(IOException(reason))
        }
        val list = merged.values.toList()
        if (list.isEmpty()) {
            val reason = "接口没有返回可用模型，检查上游格式、Base URL 与「完整 URL」开关"
            RioluLogger.w(TAG, "拉取模型为空：${provider.name}（${provider.protocol.label}）")
            return@withContext Result.failure(IOException(reason))
        }
        RioluLogger.i(TAG, "拉取到 ${list.size} 个模型：${provider.name}（${provider.protocol.label}）")
        Result.success(list)
    }

    private fun requestPage(provider: AiProvider, token: String?): String {
        val url = pageUrl(provider, token)
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "RioluVPN")
            .get()
        AiEndpoints.defaultHeaders(provider).forEach { (name, value) ->
            builder.header(name, value)
        }
        client.newCall(builder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException(httpError(response.code, body))
            }
            return body
        }
    }

    /** 按协议拼分页参数；token 为空时不带翻页字段 */
    internal fun pageUrl(provider: AiProvider, token: String?): String {
        val base = AiEndpoints.modelsEndpoint(provider)
        val sep = if (base.contains('?')) "&" else "?"
        val encoded = token?.let { URLEncoder.encode(it, "UTF-8") }
        return when (provider.protocol) {
            AiProtocol.OpenAi -> base
            AiProtocol.Anthropic -> buildString {
                append(base)
                append(sep)
                append("limit=").append(PAGE_LIMIT)
                if (encoded != null) append("&after_id=").append(encoded)
            }
            AiProtocol.Gemini -> buildString {
                append(base)
                append(sep)
                append("pageSize=").append(PAGE_LIMIT)
                if (encoded != null) append("&pageToken=").append(encoded)
            }
        }
    }

    /** 解析一页响应；字段缺失或非 JSON 时返回空页而不是抛异常 */
    internal fun parsePage(protocol: AiProtocol, body: String): ModelPage {
        val trimmed = body.trim()
        if (trimmed.startsWith("[")) {
            val array = runCatching { JSONArray(trimmed) }.getOrNull()
            if (array != null) return ModelPage(parseOpenAi(array))
        }
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return ModelPage(emptyList())
        return when (protocol) {
            AiProtocol.OpenAi -> {
                val items = root.optJSONArray("data") ?: root.optJSONArray("models")
                ModelPage(parseOpenAi(items))
            }
            AiProtocol.Anthropic -> {
                val hasMore = root.optBoolean("has_more", false)
                val next = if (hasMore) root.optString("last_id").takeIf { it.isNotBlank() } else null
                ModelPage(parseAnthropic(root.optJSONArray("data")), next)
            }
            AiProtocol.Gemini -> {
                val next = root.optString("nextPageToken").takeIf { it.isNotBlank() }
                ModelPage(parseGemini(root.optJSONArray("models")), next)
            }
        }
    }

    private fun parseOpenAi(items: JSONArray?): List<AiModel> {
        if (items == null) return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").trim().ifBlank { item.optString("name").trim() }
            if (id.isEmpty()) return@mapNotNull null
            val display = item.optString("display_name").trim().ifBlank {
                item.optString("displayName").trim()
            }
            AiModel(id = id, displayName = display)
        }
    }

    private fun parseAnthropic(items: JSONArray?): List<AiModel> {
        if (items == null) return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").trim()
            if (id.isEmpty()) return@mapNotNull null
            val display = item.optString("display_name").trim().ifBlank {
                item.optString("displayName").trim()
            }
            AiModel(id = id, displayName = display)
        }
    }

    private fun parseGemini(items: JSONArray?): List<AiModel> {
        if (items == null) return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            // 列表接口返回的 name 带 models/ 前缀，实际请求只用冒号前的模型名
            val id = item.optString("name").trim().removePrefix("models/")
            if (id.isEmpty()) return@mapNotNull null
            val methods = item.optJSONArray("supportedGenerationMethods")
            if (methods != null && methods.length() > 0) {
                val supported = (0 until methods.length()).any {
                    val method = methods.optString(it)
                    method == "generateContent" || method.startsWith("interactions")
                }
                if (!supported) return@mapNotNull null
            }
            AiModel(id = id, displayName = item.optString("displayName").trim())
        }
    }

    /** 从错误响应里挑出服务端给的原因，拼成一句能看懂的提示 */
    private fun httpError(code: Int, body: String): String {
        val parsed = runCatching { JSONObject(body) }.getOrNull()
        val detail = parsed?.optJSONObject("error")?.optString("message")?.trim().orEmpty()
            .ifBlank { parsed?.optString("message")?.trim().orEmpty() }
            .ifBlank { body.trim().take(120) }
            .replace(Regex("\\s+"), " ")
        val fallback = when (code) {
            401, 403 -> "密钥无效或没有权限"
            404 -> "接口不存在，检查 Base URL 与上游格式"
            429 -> "请求过于频繁或额度不足"
            in 500..599 -> "上游服务异常"
            else -> "接口返回错误"
        }
        return if (detail.isEmpty() || detail.startsWith("<")) {
            "拉取失败（HTTP $code）：$fallback"
        } else {
            "拉取失败（HTTP $code）：$detail"
        }
    }

    private fun readableReason(error: Throwable, provider: AiProvider): String = when (error) {
        is SocketTimeoutException -> "连接超时，检查网络、Base URL 或代理"
        is UnknownHostException -> "域名解析失败：${provider.effectiveBaseUrl}"
        is IOException -> error.message?.takeIf { it.isNotBlank() } ?: "网络请求失败"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "拉取模型失败"
    }
}
