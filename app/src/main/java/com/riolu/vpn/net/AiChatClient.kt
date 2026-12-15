package com.riolu.vpn.net

import com.riolu.vpn.core.model.AiEndpoints
import com.riolu.vpn.core.model.AiProtocol
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** 一次流式对话里收到的增量：思考、正文、结束或错误 */
sealed interface AiChatEvent {
    data class Thinking(val delta: String) : AiChatEvent
    data class Text(val delta: String) : AiChatEvent
    data object Done : AiChatEvent
    data class Error(val message: String) : AiChatEvent
}

/**
 * 流式对话客户端。
 *
 * 地址与请求头统一从 [AiEndpoints] 推导，按上游协议解析 SSE：
 * - OpenAI 兼容接口读 choices[0].delta 里的 content 与 reasoning_content / reasoning，
 *   开启 Response API 时读 response.output_text.delta 与推理摘要增量；
 * - Anthropic 读 content_block_delta 里的 thinking_delta 与 text_delta；
 * - Gemini 走 streamGenerateContent?alt=sse，按 part.thought 区分思考与正文。
 *
 * 思考通常来自模型自身能力：OpenAI 推理模型带 reasoning_effort，
 * Anthropic 与 Gemini 开启对应的思考参数，模型不支持时不带这些字段，避免直接 400。
 * 取消收集会同时取消底层请求，用户点停止能立刻断开连接。
 */
object AiChatClient {

    private const val TAG = "AiChat"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    /** 流式响应两次数据之间允许的最长空闲时间，超时按读取失败处理 */
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private class ChatRequestException(message: String) : Exception(message)

    fun stream(
        provider: AiProvider,
        model: String,
        history: List<ChatMessage>,
    ): Flow<AiChatEvent> = callbackFlow {
        val request = try {
            buildRequest(provider, model, history)
        } catch (error: Throwable) {
            trySend(AiChatEvent.Error(error.message ?: "无法构建请求"))
            close()
            return@callbackFlow
        }
        val call = client.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!call.isCanceled()) {
                    RioluLogger.w(TAG, "对话请求失败：${provider.name}（${provider.protocol.label}），${e.javaClass.simpleName}")
                    trySend(AiChatEvent.Error(readableReason(e, provider)))
                }
                close()
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    var errorSent = false
                    fun emit(event: AiChatEvent) {
                        if (event is AiChatEvent.Error) errorSent = true
                        trySend(event)
                    }
                    try {
                        if (!resp.isSuccessful) {
                            val body = resp.body?.string().orEmpty()
                            emit(AiChatEvent.Error(httpError(resp.code, body)))
                        } else {
                            val source = resp.body?.source()
                            val contentType = resp.header("Content-Type").orEmpty()
                            if (source == null) {
                                emit(AiChatEvent.Error("上游没有返回内容"))
                            } else if (contentType.contains("application/json", ignoreCase = true)) {
                                consumeJson(
                                    provider = provider,
                                    responseApi = provider.responseApi && provider.protocol == AiProtocol.OpenAi,
                                    body = source.readUtf8(),
                                    emit = { event -> emit(event) },
                                )
                            } else {
                                consumeStream(provider, source) { event -> emit(event) }
                            }
                        }
                        if (!errorSent) emit(AiChatEvent.Done)
                    } catch (error: Throwable) {
                        RioluLogger.w(TAG, "读取对话响应失败：${provider.name}（${provider.protocol.label}），${error.javaClass.simpleName}")
                        emit(AiChatEvent.Error(readableReason(error, provider)))
                    } finally {
                        close()
                    }
                }
            }
        })
        awaitClose { call.cancel() }
    }

    // —— 请求构建 ——

    private fun buildRequest(
        provider: AiProvider,
        model: String,
        history: List<ChatMessage>,
    ): Request {
        val url: String
        val body: JSONObject
        when (provider.protocol) {
            AiProtocol.OpenAi -> {
                url = AiEndpoints.endpoint(provider, model)
                body = if (provider.responseApi) {
                    buildResponsesBody(model, history)
                } else {
                    buildOpenAiBody(model, history)
                }
            }

            AiProtocol.Anthropic -> {
                url = AiEndpoints.endpoint(provider, model)
                body = buildAnthropicBody(model, history)
            }

            AiProtocol.Gemini -> {
                if (provider.interactionsApi) {
                    throw ChatRequestException("当前供应商开启了 Interactions API，首版对话还不支持这个接口，请在 AI 供应商设置里关闭后再试")
                }
                url = geminiStreamUrl(provider, model)
                body = buildGeminiBody(model, history)
            }
        }
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("User-Agent", "RioluVPN")
            .post(body.toString().toRequestBody(JSON_MEDIA))
        AiEndpoints.defaultHeaders(provider).forEach { (name, value) -> builder.header(name, value) }
        return builder.build()
    }

    /** 把历史消息合并成角色交替的文本对：同角色相邻的消息并成一条，空消息丢掉 */
    private fun mergeHistory(history: List<ChatMessage>): List<Pair<ChatRole, String>> {
        val merged = mutableListOf<Pair<ChatRole, String>>()
        history.forEach { message ->
            val text = message.text.trim()
            if (text.isEmpty()) return@forEach
            val last = merged.lastOrNull()
            if (last != null && last.first == message.role) {
                merged[merged.lastIndex] = message.role to (last.second + "\n\n" + text)
            } else {
                merged += message.role to text
            }
        }
        return merged
    }

    private fun buildOpenAiBody(model: String, history: List<ChatMessage>): JSONObject {
        val messages = JSONArray()
        history.forEach { message ->
            val text = message.text.trim()
            if (text.isEmpty()) return@forEach
            messages.put(
                JSONObject().apply {
                    put("role", if (message.role == ChatRole.User) "user" else "assistant")
                    put("content", text)
                },
            )
        }
        return JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("messages", messages)
            if (isOpenAiReasoningModel(model)) put("reasoning_effort", "high")
        }
    }

    private fun buildResponsesBody(model: String, history: List<ChatMessage>): JSONObject {
        val input = JSONArray()
        history.forEach { message ->
            val text = message.text.trim()
            if (text.isEmpty()) return@forEach
            val isUser = message.role == ChatRole.User
            input.put(
                JSONObject().apply {
                    put("role", if (isUser) "user" else "assistant")
                    put(
                        "content",
                        JSONArray().put(
                            JSONObject().apply {
                                put("type", if (isUser) "input_text" else "output_text")
                                put("text", text)
                            },
                        ),
                    )
                },
            )
        }
        return JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("input", input)
            if (isOpenAiReasoningModel(model)) {
                put(
                    "reasoning",
                    JSONObject().apply {
                        put("effort", "high")
                        put("summary", "auto")
                    },
                )
            }
        }
    }

    private fun buildAnthropicBody(model: String, history: List<ChatMessage>): JSONObject {
        val merged = mergeHistory(history).toMutableList()
        if (merged.isNotEmpty() && merged.first().first == ChatRole.Assistant) {
            merged.add(0, ChatRole.User to "继续")
        }
        val messages = JSONArray()
        merged.forEach { (role, text) ->
            messages.put(
                JSONObject().apply {
                    put("role", if (role == ChatRole.User) "user" else "assistant")
                    put("content", text)
                },
            )
        }
        return JSONObject().apply {
            put("model", model)
            put("max_tokens", 4096)
            put("stream", true)
            put("messages", messages)
            if (supportsAnthropicThinking(model)) {
                put(
                    "thinking",
                    JSONObject().apply {
                        put("type", "enabled")
                        put("budget_tokens", 2048)
                    },
                )
            }
        }
    }

    private fun buildGeminiBody(model: String, history: List<ChatMessage>): JSONObject {
        val contents = JSONArray()
        mergeHistory(history).forEach { (role, text) ->
            contents.put(
                JSONObject().apply {
                    put("role", if (role == ChatRole.User) "user" else "model")
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                },
            )
        }
        return JSONObject().apply {
            put("contents", contents)
            if (supportsGeminiThinking(model)) {
                put(
                    "generationConfig",
                    JSONObject().apply {
                        put(
                            "thinkingConfig",
                            JSONObject().apply { put("includeThoughts", true) },
                        )
                    },
                )
            }
        }
    }

    private fun geminiStreamUrl(provider: AiProvider, model: String): String {
        val endpoint = AiEndpoints.endpoint(provider, model)
        val stream = if (endpoint.contains(":generateContent")) {
            endpoint.replace(":generateContent", ":streamGenerateContent")
        } else {
            endpoint
        }
        if (stream.contains("alt=")) return stream
        return stream + if (stream.contains('?')) "&alt=sse" else "?alt=sse"
    }

    // —— 响应解析 ——

    private fun consumeStream(
        provider: AiProvider,
        source: BufferedSource,
        emit: (AiChatEvent) -> Unit,
    ) {
        val responseApi = provider.protocol == AiProtocol.OpenAi && provider.responseApi
        readSse(source) { event, payload ->
            handleSse(provider.protocol, responseApi, event, payload, emit)
        }
    }

    /** 依次读 SSE 事件；回调返回 true 表示读到终止事件，可以提前停下 */
    private fun readSse(source: BufferedSource, onEvent: (String?, String) -> Boolean) {
        var event: String? = null
        val data = StringBuilder()
        while (true) {
            val line = source.readUtf8Line() ?: break
            if (line.isEmpty()) {
                if (data.isNotEmpty()) {
                    val stop = onEvent(event, data.toString())
                    data.setLength(0)
                    event = null
                    if (stop) return
                } else {
                    event = null
                }
                continue
            }
            when {
                line.startsWith(":") -> Unit
                line.startsWith("event:") -> event = line.substring(6).trim()
                line.startsWith("data:") -> {
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(line.substring(5).trimStart())
                }
            }
        }
        if (data.isNotEmpty()) onEvent(event, data.toString())
    }

    private fun handleSse(
        protocol: AiProtocol,
        responseApi: Boolean,
        event: String?,
        payload: String,
        emit: (AiChatEvent) -> Unit,
    ): Boolean {
        if (payload.trim() == "[DONE]") return true
        val root = runCatching { JSONObject(payload) }.getOrNull() ?: return false
        return when (protocol) {
            AiProtocol.OpenAi ->
                if (responseApi) handleResponsesEvent(event, root, emit) else handleOpenAiChunk(root, emit)

            AiProtocol.Anthropic -> handleAnthropicEvent(event, root, emit)
            AiProtocol.Gemini -> handleGeminiChunk(root, emit)
        }
    }

    private fun handleOpenAiChunk(root: JSONObject, emit: (AiChatEvent) -> Unit): Boolean {
        root.optJSONObject("error")?.let { error ->
            emit(AiChatEvent.Error(error.optString("message").trim().ifBlank { "上游返回错误" }))
            return true
        }
        val choices = root.optJSONArray("choices") ?: return false
        val choice = choices.optJSONObject(0) ?: return false
        val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message")
        if (delta != null) {
            val reasoning = deltaReasoning(delta)
            if (reasoning.isNotEmpty()) emit(AiChatEvent.Thinking(reasoning))
            val text = deltaContent(delta)
            if (text.isNotEmpty()) emit(AiChatEvent.Text(text))
        }
        val finish = if (choice.isNull("finish_reason")) "" else choice.optString("finish_reason")
        return finish.isNotBlank() && finish != "null"
    }

    private fun handleResponsesEvent(event: String?, root: JSONObject, emit: (AiChatEvent) -> Unit): Boolean {
        val type = root.optString("type").ifBlank { event.orEmpty() }
        when (type) {
            "response.output_text.delta" -> {
                val delta = root.optString("delta")
                if (delta.isNotEmpty()) emit(AiChatEvent.Text(delta))
            }

            "response.reasoning_summary_text.delta",
            "response.reasoning_text.delta",
            "response.reasoning.delta",
            -> {
                val delta = root.optString("delta")
                if (delta.isNotEmpty()) emit(AiChatEvent.Thinking(delta))
            }

            "response.completed" -> return true
            "response.failed", "response.incomplete", "error" -> {
                val message = root.optJSONObject("response")
                    ?.optJSONObject("error")
                    ?.optString("message")
                    ?.trim()
                    .orEmpty()
                    .ifBlank { root.optJSONObject("error")?.optString("message")?.trim().orEmpty() }
                    .ifBlank { root.optString("message").trim() }
                    .ifBlank { root.optString("delta").trim() }
                    .ifBlank { "上游返回错误" }
                emit(AiChatEvent.Error(message))
                return true
            }
        }
        return false
    }

    private fun handleAnthropicEvent(event: String?, root: JSONObject, emit: (AiChatEvent) -> Unit): Boolean {
        val type = root.optString("type").ifBlank { event.orEmpty() }
        when (type) {
            "content_block_delta" -> {
                val delta = root.optJSONObject("delta") ?: return false
                when (delta.optString("type")) {
                    "thinking_delta" -> {
                        val text = delta.optString("thinking")
                        if (text.isNotEmpty()) emit(AiChatEvent.Thinking(text))
                    }

                    "text_delta" -> {
                        val text = delta.optString("text")
                        if (text.isNotEmpty()) emit(AiChatEvent.Text(text))
                    }
                }
            }

            "content_block_start" -> {
                val block = root.optJSONObject("content_block") ?: return false
                when (block.optString("type")) {
                    "thinking" -> {
                        val text = block.optString("thinking")
                        if (text.isNotEmpty()) emit(AiChatEvent.Thinking(text))
                    }

                    "text" -> {
                        val text = block.optString("text")
                        if (text.isNotEmpty()) emit(AiChatEvent.Text(text))
                    }
                }
            }

            "error" -> {
                val message = root.optJSONObject("error")?.optString("message")?.trim().orEmpty()
                    .ifBlank { "上游返回错误" }
                emit(AiChatEvent.Error(message))
                return true
            }

            "message_stop" -> return true
        }
        return false
    }

    private fun handleGeminiChunk(root: JSONObject, emit: (AiChatEvent) -> Unit): Boolean {
        root.optJSONObject("error")?.let { error ->
            emit(AiChatEvent.Error(error.optString("message").trim().ifBlank { "上游返回错误" }))
            return true
        }
        val candidate = root.optJSONArray("candidates")?.optJSONObject(0)
        val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
        if (parts != null) {
            for (index in 0 until parts.length()) {
                val part = parts.optJSONObject(index) ?: continue
                val text = part.optString("text")
                if (text.isEmpty()) continue
                if (part.optBoolean("thought", false)) {
                    emit(AiChatEvent.Thinking(text))
                } else {
                    emit(AiChatEvent.Text(text))
                }
            }
        }
        val finish = if (candidate == null || candidate.isNull("finishReason")) "" else candidate.optString("finishReason")
        return finish.isNotBlank() && finish != "null"
    }

    /** 上游没有按流式返回时，把整段 JSON 当成一次增量  读取 */
    private fun consumeJson(
        provider: AiProvider,
        responseApi: Boolean,
        body: String,
        emit: (AiChatEvent) -> Unit,
    ) {
        val root = runCatching { JSONObject(body) }.getOrNull()
        if (root == null) {
            emit(AiChatEvent.Error("上游返回了无法解析的内容"))
            return
        }
        root.optJSONObject("error")?.let { error ->
            emit(AiChatEvent.Error(error.optString("message").trim().ifBlank { "上游返回错误" }))
            return
        }
        when (provider.protocol) {
            AiProtocol.OpenAi -> if (responseApi) {
                val output = root.optJSONArray("output")
                if (output != null) {
                    for (i in 0 until output.length()) {
                        val item = output.optJSONObject(i) ?: continue
                        when (item.optString("type")) {
                            "reasoning" -> {
                                val summary = item.optJSONArray("summary")
                                if (summary != null) {
                                    for (j in 0 until summary.length()) {
                                        val text = summary.optJSONObject(j)?.optString("text").orEmpty()
                                        if (text.isNotEmpty()) emit(AiChatEvent.Thinking(text))
                                    }
                                }
                                val content = item.optJSONArray("content")
                                if (content != null) {
                                    for (j in 0 until content.length()) {
                                        val text = content.optJSONObject(j)?.optString("text").orEmpty()
                                        if (text.isNotEmpty()) emit(AiChatEvent.Thinking(text))
                                    }
                                }
                            }

                            "message" -> {
                                val content = item.optJSONArray("content")
                                if (content != null) {
                                    for (j in 0 until content.length()) {
                                        val text = content.optJSONObject(j)?.optString("text").orEmpty()
                                        if (text.isNotEmpty()) emit(AiChatEvent.Text(text))
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                val message = root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                if (message != null) {
                    val reasoning = deltaReasoning(message)
                    if (reasoning.isNotEmpty()) emit(AiChatEvent.Thinking(reasoning))
                    val text = deltaContent(message)
                    if (text.isNotEmpty()) emit(AiChatEvent.Text(text))
                }
            }

            AiProtocol.Anthropic -> {
                val content = root.optJSONArray("content")
                if (content != null) {
                    for (i in 0 until content.length()) {
                        val block = content.optJSONObject(i) ?: continue
                        when (block.optString("type")) {
                            "thinking" -> {
                                val text = block.optString("thinking")
                                if (text.isNotEmpty()) emit(AiChatEvent.Thinking(text))
                            }

                            "text" -> {
                                val text = block.optString("text")
                                if (text.isNotEmpty()) emit(AiChatEvent.Text(text))
                            }
                        }
                    }
                }
            }

            AiProtocol.Gemini -> handleGeminiChunk(root, emit)
        }
    }

    private fun deltaReasoning(delta: JSONObject): String {
        for (key in arrayOf("reasoning_content", "reasoning", "thinking")) {
            val value = delta.opt(key) ?: continue
            if (value is String && value.isNotEmpty()) return value
            if (value is JSONObject) {
                val text = value.optString("text")
                if (text.isNotEmpty()) return text
            }
        }
        return ""
    }

    private fun deltaContent(delta: JSONObject): String {
        val content = delta.opt("content") ?: return ""
        if (content is String) return content
        if (content is JSONArray) {
            val builder = StringBuilder()
            for (i in 0 until content.length()) {
                val part = content.optJSONObject(i) ?: continue
                val text = part.optString("text")
                if (text.isNotEmpty()) builder.append(text)
            }
            return builder.toString()
        }
        return ""
    }

    // —— 模型能力判断 ——

    private fun isOpenAiReasoningModel(model: String): Boolean {
        val name = model.lowercase().substringAfterLast('/')
        return name.startsWith("o1") ||
            name.startsWith("o3") ||
            name.startsWith("o4") ||
            name.startsWith("gpt-5")
    }

    private fun supportsAnthropicThinking(model: String): Boolean {
        val name = model.lowercase()
        if (name.contains("claude-3-7")) return true
        if (name.contains("claude-3.7")) return true
        if (Regex("claude-(sonnet|opus|haiku)-(4|5|6|7|8|9)").containsMatchIn(name)) return true
        return name.contains("claude-4") || name.contains("claude-5")
    }

    private fun supportsGeminiThinking(model: String): Boolean {
        val name = model.lowercase()
        return name.contains("2.5") || name.contains("gemini-3") || name.contains("thinking")
    }

    // —— 错误说明 ——

    private fun httpError(code: Int, body: String): String {
        val detail = extractError(body)
        val fallback = when (code) {
            400 -> "请求参数被上游拒绝"
            401, 403 -> "密钥无效或没有权限"
            404 -> "接口不存在，检查 Base URL 与上游格式"
            429 -> "请求过于频繁或额度不足"
            in 500..599 -> "上游服务异常"
            else -> "接口返回错误"
        }
        return if (detail.isNullOrBlank() || detail.startsWith("<")) {
            "请求失败（HTTP " + code + "）：" + fallback
        } else {
            "请求失败（HTTP " + code + "）：" + detail
        }
    }

    private fun extractError(body: String): String? {
        val root = runCatching { JSONObject(body) }.getOrNull()
        val error = root?.opt("error")
        val detail = when (error) {
            is JSONObject -> error.optString("message").trim().ifBlank { error.optString("status").trim() }
            is String -> error.trim()
            else -> root?.optString("message")?.trim().orEmpty()
        }
        return detail.replace(Regex("\\s+"), " ").take(200).takeIf { it.isNotBlank() }
    }

    private fun readableReason(error: Throwable, provider: AiProvider): String = when (error) {
        is SocketTimeoutException -> "连接或响应超时，检查网络、Base URL 或代理"
        is UnknownHostException -> "域名解析失败：" + provider.effectiveBaseUrl
        is IOException -> error.message?.takeIf { it.isNotBlank() } ?: "网络请求失败"
        else -> error.message?.takeIf { it.isNotBlank() } ?: "请求失败，请稍后重试"
    }
}
