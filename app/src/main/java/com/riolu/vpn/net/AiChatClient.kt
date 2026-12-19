package com.riolu.vpn.net

import com.riolu.vpn.core.model.AiEndpoints
import com.riolu.vpn.core.model.AiProtocol
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.core.model.AiToolCall
import com.riolu.vpn.core.model.AiToolResult
import com.riolu.vpn.core.model.AiToolRound
import com.riolu.vpn.core.model.AiToolSpec
import com.riolu.vpn.core.model.AiTurn
import com.riolu.vpn.core.agent.multimodal.EncodedMedia
import com.riolu.vpn.core.agent.multimodal.ImageBudget
import com.riolu.vpn.core.agent.multimodal.ImageEncodingPolicy
import com.riolu.vpn.core.agent.multimodal.ProtocolBlocks
import com.riolu.vpn.core.agent.multimodal.SliceLedger
import com.riolu.vpn.core.agent.multimodal.ToolMediaBudget
import com.riolu.vpn.core.agent.multimodal.ToolMediaPlan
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
import java.util.UUID
import java.util.concurrent.TimeUnit

/** 一次流式对话里收到的增量：思考、正文、工具调用、结束或错误 */
sealed interface AiChatEvent {
    data class Thinking(val delta: String) : AiChatEvent
    data class Text(val delta: String) : AiChatEvent
    data class ToolCall(val call: AiToolCall) : AiChatEvent
    /** 工具调用参数仍在流式生成时推送的节流进度，用于界面实时展示正在写文件等状态 */
    data class ToolCallProgress(
        val key: String,
        val name: String,
        val argumentsLength: Int,
        val pathHint: String,
        val argumentsPreview: String,
    ) : AiChatEvent
    /** Responses 协议返回的推理条目原文，后续请求要按原结构回传 */
    data class ReasoningItem(val raw: String) : AiChatEvent
    /** Anthropic 协议返回的思考块原文，带签名时后续请求要原样回传 */
    data class ThinkingBlock(val raw: String) : AiChatEvent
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
 * 带工具的一轮会按协议把工具声明写进请求，并把模型请求的工具调用合并成完整调用：
 * OpenAI 分片在 delta.tool_calls，Anthropic 在 content_block 的 input_json_delta，
 * Response API 在 response.function_call_arguments.delta，Gemini 直接给完整参数。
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
        // 只允许 https 内部跳转，禁止被重定向降级到明文
        .followSslRedirects(false)
        .build()

    private class ChatRequestException(message: String) : Exception(message)

    fun stream(
        provider: AiProvider,
        model: String,
        history: List<ChatMessage>,
    ): Flow<AiChatEvent> = stream(provider, model, AiTurn(history = history))

    /**
     * 一轮带工具的对话。
     *
     * 工具调用在各协议里都是分片到达的，这里先合并成完整调用，
     * 在流结束前一次性交给上层执行，避免上层处理到半截的参数。
     */
    fun stream(
        provider: AiProvider,
        model: String,
        turn: AiTurn,
    ): Flow<AiChatEvent> = callbackFlow {
        val request = try {
            buildRequest(provider, model, turn)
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
                    val calls = ToolCallCollector { progress ->
                        trySend(
                            AiChatEvent.ToolCallProgress(
                                key = progress.key,
                                name = progress.name,
                                argumentsLength = progress.argumentsLength,
                                pathHint = progress.pathHint,
                                argumentsPreview = progress.argumentsPreview,
                            ),
                        )
                    }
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
                                    calls = calls,
                                    emit = { event -> emit(event) },
                                )
                            } else {
                                consumeStream(provider, source, calls) { event -> emit(event) }
                            }
                        }
                        calls.drain().forEach { emit(AiChatEvent.ToolCall(it)) }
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
        turn: AiTurn,
    ): Request {
        val url: String
        val body: JSONObject
        when (provider.protocol) {
            AiProtocol.OpenAi -> {
                url = AiEndpoints.endpoint(provider, model)
                body = if (provider.responseApi) {
                    buildResponsesBody(model, turn)
                } else {
                    buildOpenAiBody(model, turn)
                }
            }

            AiProtocol.Anthropic -> {
                url = AiEndpoints.endpoint(provider, model)
                body = buildAnthropicBody(model, turn)
            }

            AiProtocol.Gemini -> {
                if (provider.interactionsApi) {
                    throw ChatRequestException("当前供应商开启了 Interactions API，首版对话还不支持这个接口，请在 AI 供应商设置里关闭后再试")
                }
                url = geminiStreamUrl(provider, model)
                body = buildGeminiBody(model, turn)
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

    /** 按附件编号取出本轮已编码图片；消息库只存引用，编码结果由上层解析后放入 turn.media */
    private fun imagesFor(turn: AiTurn, message: ChatMessage): List<EncodedMedia> {
        if (turn.media.isEmpty()) return emptyList()
        val ids = message.attachments.map { it.id }.toSet()
        return turn.media.filter { it.id in ids }
    }

    /** 一次请求里的图片计划：历史附件与工具结果共用单轮上限，工具新切片优先占用预算 */
    private data class TurnImagePlan(
        val historyByMessage: Map<String, List<EncodedMedia>>,
        val tool: ToolMediaPlan,
    ) {
        fun forMessage(message: ChatMessage): List<EncodedMedia> = historyByMessage[message.id].orEmpty()

        /** 同一轮工具结果里随请求发送的图片；同一张切片重复出现时只附一次 */
        fun forRound(round: AiToolRound): List<EncodedMedia> =
            round.results.flatMap { tool.keptFor(it.callId) }.distinctBy { it.id }
    }

    private fun planTurnImages(turn: AiTurn): TurnImagePlan {
        val tool = ToolMediaBudget.plan(turn.toolRounds())
        var room = (ImageBudget.MAX_IMAGES_PER_TURN - tool.keptByResult.values.sumOf { it.size }).coerceAtLeast(0)
        val history = linkedMapOf<String, List<EncodedMedia>>()
        for (message in turn.history.asReversed()) {
            if (room <= 0) break
            val messageImages = imagesFor(turn, message)
            if (messageImages.isEmpty()) continue
            val accepted = messageImages.take(room)
            if (accepted.isNotEmpty()) {
                history[message.id] = accepted
                room -= accepted.size
            }
        }
        return TurnImagePlan(history, tool)
    }

    /** 工具结果文本；图片因单轮预算被省略时在文本尾部列出具体缺失块，不让模型误以为已经看过 */
    private fun resultOutput(result: AiToolResult?, plan: ToolMediaPlan): String {
        val base = result?.output ?: "工具没有返回结果"
        if (result == null) return base
        val images = result.media.filter { it.sendableAsImage }
        if (images.isEmpty()) return base
        val keptIds = plan.keptFor(result.callId).map { it.id }.toSet()
        val dropped = images.filter { it.id !in keptIds }
        if (dropped.isEmpty()) return base
        val labels = droppedLabel(dropped)
        return base +
            "\n（本次请求图片上限 " + ImageBudget.MAX_IMAGES_PER_TURN + " 张（含历史附件），此结果另有 " + dropped.size +
            " 张图像未附带在当前上下文：" + labels + "；未附图片当前不可见，请重新调用 image_slice 按对应块重取" +
            "（cursor=起始块序号-1，limit≤" + ImageBudget.MAX_IMAGES_PER_TURN + "）后再阅读。）"
    }

    /** 切片在回执与图注中的简短标签，例如“第 3/23 块”；非切片退回 id */
    private fun sliceLabel(image: EncodedMedia): String =
        if (image.sliceIndex > 0 && image.totalBlocks > 0) "第 ${image.sliceIndex}/${image.totalBlocks} 块" else image.id

    /** 被省略图片的紧凑标签：同一切分计划的切片压缩成块区间，其他图片列出 id */
    private fun droppedLabel(dropped: List<EncodedMedia>): String {
        val slices = dropped.filter { it.sliceIndex > 0 && it.totalBlocks > 0 }
        if (slices.size != dropped.size || slices.isEmpty()) {
            return dropped.joinToString("、") { sliceLabel(it) }
        }
        return slices.groupBy { Triple(it.sourceAttachmentId, it.planTag, it.totalBlocks) }
            .entries.joinToString("；") { (key, items) ->
                val (source, tag, total) = key
                val prefix = if (source.isBlank() && tag.isBlank()) "" else
                    "附件 ${source.ifBlank { "未知" }} 计划 ${tag.ifBlank { "未标记" }} "
                prefix + "第 ${SliceLedger.ranges(items.map { it.sliceIndex })} 块（共 $total 块）"
            }
    }

    /**
     * 本次请求的切片上下文清单：列出当前真正附带图像块的切片、已返回但滑出上下文的切片与尚未返回的块。
     * 只有清单中“当前请求可见”的块才是模型此刻能看到的图像；台账由工具存储提供，不依赖固定图片尺寸。
     */
    private fun sliceContextManifest(turn: AiTurn, plan: ToolMediaPlan): String {
        val all = turn.toolRounds().flatMap { it.results }.flatMap { it.media }
            .filter { it.sendableAsImage && it.sliceIndex > 0 && it.totalBlocks > 0 }
            .distinctBy { it.id }
        if (all.isEmpty()) return ""
        val keptIds = plan.keptByResult.values.flatten().map { it.id }.toSet()
        val lines = mutableListOf<String>()
        lines += "切片上下文清单（本次请求）："
        all.groupBy { Triple(it.sourceAttachmentId, it.planTag, it.totalBlocks) }.forEach { (key, items) ->
            val (sourceId, tag, total) = key
            val coverage = SliceLedger.coverage(total, items.map { it.sliceIndex })
            val itemIds = items.map { it.id }.toSet()
            val visible = all.filter { it.id in keptIds && it.id in itemIds }
            val hidden = items.filter { it.id !in keptIds }
            lines += "- 附件 ${sourceId.ifBlank { "未知" }} 计划 ${tag.ifBlank { "未标记" }}（共 $total 块）：" +
                "当前请求可见 ${blockRangesLabel(visible.map { it.sliceIndex })}（${visible.size} 张）；" +
                "已返回但已滑出上下文 ${blockRangesLabel(hidden.map { it.sliceIndex })}（${hidden.size} 张）；" +
                "尚未返回 ${blockRangesLabel(coverage.missing)}"
        }
        lines += "只有“当前请求可见”的切片图像此刻能被你看到；已滑出上下文或尚未返回的块必须按 cursor=首块序号-1 " +
            "重新调用 image_slice 取回后再阅读，回答前用 attachment_inspect 核对切片台账缺口。"
        return lines.joinToString("\n")
    }

    /** 块号区间标签，例如“第 1-4、9-12 块”；没有块时返回“无” */
    private fun blockRangesLabel(indices: List<Int>): String =
        if (indices.isEmpty()) "无" else "第 ${SliceLedger.ranges(indices)} 块"

    /** 附在工具图片前的说明，让模型直接读图并知道每张图的源图坐标、缩放比例与所在块；附带本次请求切片上下文清单 */
    private fun toolMediaCaption(images: List<EncodedMedia>, manifest: String = ""): String = buildString {
        append("以下图像是工具本轮返回的图片内容，已直接作为多模态输入附上。请直接查看这些图像作答，不要再到容器里寻找 OCR 或重复切图：\n")
        images.forEach { image ->
            append("- [")
            append(image.id)
            append("] ")
            append(image.originalName)
            if (image.sliceIndex > 0 && image.totalBlocks > 0) {
                append(" · 第 ")
                append(image.sliceIndex)
                append('/')
                append(image.totalBlocks)
                append(" 块")
            }
            val mapping = image.mapping
            if (mapping != null) {
                append(" · 原图坐标 (")
                append(mapping.sourceX)
                append(", ")
                append(mapping.sourceY)
                append(") ")
                append(mapping.sourceRegionWidth)
                append('x')
                append(mapping.sourceRegionHeight)
                append(" → 输出 ")
                append(image.width)
                append('x')
                append(image.height)
                append(" · scale ")
                append(ImageEncodingPolicy.formatScale(mapping.scale))
                if (mapping.sourceWidth > 0 && mapping.sourceHeight > 0) {
                    append(" · 原图 ")
                    append(mapping.sourceWidth)
                    append('x')
                    append(mapping.sourceHeight)
                }
                append(" · 映射 ")
                append(mapping.formula())
            } else if (image.width > 0 && image.height > 0) {
                append(" · ")
                append(image.width)
                append('x')
                append(image.height)
            }
            append('\n')
        }
        if (manifest.isNotBlank()) {
            append(manifest)
            append('\n')
        }
    }

    /**
     * 历史消息附带长图首屏预览时补充说明，明确这是部分预览而不是完整原图，
     * 并给出覆盖的原图范围、输出尺寸、缩放比例与分页续取入口。
     */
    private fun historyText(rawText: String, images: List<EncodedMedia>): String {
        val text = rawText.trim()
        val partial = images.filter { it.mapping?.partial == true }
        if (partial.isEmpty()) return text
        val caption = buildString {
            append("长图首屏预览说明（部分预览，不是完整原图）：")
            partial.forEach { image ->
                val mapping = image.mapping ?: return@forEach
                append("\n- [")
                append(image.id)
                append("] ")
                append(image.originalName)
                append(" · 原图 ")
                append(mapping.sourceWidth)
                append('x')
                append(mapping.sourceHeight)
                append("，预览覆盖原图 (")
                append(mapping.sourceX)
                append(", ")
                append(mapping.sourceY)
                append(") ")
                append(mapping.sourceRegionWidth)
                append('x')
                append(mapping.sourceRegionHeight)
                append(" → 输出 ")
                append(image.width)
                append('x')
                append(image.height)
                append("，scale=")
                append(ImageEncodingPolicy.formatScale(mapping.scale))
            }
            append("\n其余部分请调用 image_slice 分页续取（首轮 cursor=0，后续把返回的 next_cursor 原样传入），或先 attachment_inspect 查看推荐块数与总块数；坐标均为原图像素。")
        }
        return if (text.isEmpty()) caption else text + "\n\n" + caption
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

    /** 模型给的参数是字符串，解析失败时按空对象处理 */
    private fun parseArguments(raw: String): JSONObject =
        runCatching { JSONObject(raw) }.getOrElse { JSONObject() }

    internal fun buildOpenAiBody(model: String, turn: AiTurn): JSONObject {
        val messages = JSONArray()
        val turnImages = planTurnImages(turn)
        val system = turn.systemPrompt.trim()
        if (system.isNotEmpty()) {
            messages.put(JSONObject().put("role", "system").put("content", system))
        }
        turn.history.forEach { message ->
            val images = turnImages.forMessage(message)
            val text = historyText(message.text, images)
            if (text.isEmpty() && images.isEmpty()) return@forEach
            messages.put(
                JSONObject().apply {
                    put("role", if (message.role == ChatRole.User) "user" else "assistant")
                    put("content", ProtocolBlocks.openAiChat(text, images))
                },
            )
        }
        turn.toolRounds().forEach { round ->
            val text = round.text.trim()
            if (round.calls.isNotEmpty()) {
                messages.put(
                    JSONObject().apply {
                        put("role", "assistant")
                        put("content", text)
                        if (round.thinking.isNotBlank() || isMimoModel(model)) {
                            put("reasoning_content", round.thinking)
                        }
                        put(
                            "tool_calls",
                            JSONArray().apply {
                                round.calls.forEach { call ->
                                    put(
                                        JSONObject().apply {
                                            put("id", call.id)
                                            put("type", "function")
                                            put(
                                                "function",
                                                JSONObject().apply {
                                                    put("name", call.name)
                                                    put("arguments", call.arguments.ifBlank { "{}" })
                                                },
                                            )
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
                round.calls.forEach { call ->
                    val result = round.results.firstOrNull { it.callId == call.id }
                    messages.put(
                        JSONObject().apply {
                            put("role", "tool")
                            put("tool_call_id", call.id)
                            put("content", resultOutput(result, turnImages.tool))
                        },
                    )
                }
                // OpenAI Chat 的 tool 消息只能放文本；工具返回的图片紧跟在全部工具结果之后，用 user 内容块送入视觉上下文
                val images = turnImages.forRound(round)
                if (images.isNotEmpty()) {
                    messages.put(
                        JSONObject().apply {
                            put("role", "user")
                            put("content", ProtocolBlocks.openAiChat(toolMediaCaption(images, sliceContextManifest(turn, turnImages.tool)), images))
                        },
                    )
                }
            } else if (text.isNotEmpty()) {
                messages.put(
                    JSONObject().apply {
                        put("role", "assistant")
                        put("content", text)
                    },
                )
            }
        }
        return JSONObject().apply {
            put("model", model)
            put("stream", true)
            put("messages", messages)
            if (turn.tools.isNotEmpty()) {
                put(
                    "tools",
                    JSONArray().apply {
                        turn.tools.forEach { spec ->
                            put(
                                JSONObject().apply {
                                    put("type", "function")
                                    put(
                                        "function",
                                        JSONObject().apply {
                                            put("name", spec.name)
                                            put("description", spec.description)
                                            put("parameters", spec.parameters)
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
            }
            if (isOpenAiReasoningModel(model)) put("reasoning_effort", "high")
        }
    }

    internal fun buildResponsesBody(model: String, turn: AiTurn): JSONObject {
        val input = JSONArray()
        val turnImages = planTurnImages(turn)
        turn.history.forEach { message ->
            val images = turnImages.forMessage(message)
            val text = historyText(message.text, images)
            if (text.isEmpty() && images.isEmpty()) return@forEach
            val isUser = message.role == ChatRole.User
            // 助手历史只回传文本条目；图像属于用户输入，不进助手块
            val blocks = if (isUser) {
                ProtocolBlocks.responses(text, images)
            } else {
                JSONArray().put(JSONObject().put("type", "output_text").put("text", text))
            }
            input.put(
                JSONObject().apply {
                    put("type", "message")
                    put("role", if (isUser) "user" else "assistant")
                    put("content", blocks)
                },
            )
        }
        turn.toolRounds().forEach { round ->
            val text = round.text.trim()
            val parsedReasoningItems = mutableListOf<JSONObject>()
            val rawReasoningArray = round.reasoningItemsJson.trim().takeIf { it.isNotEmpty() }?.let { raw ->
                runCatching { JSONArray(raw) }.getOrNull()
            }
            if (rawReasoningArray != null) {
                for (i in 0 until rawReasoningArray.length()) {
                    val item = rawReasoningArray.optJSONObject(i) ?: continue
                    if (item.optString("type") == "reasoning") parsedReasoningItems += item
                }
            }
            if (parsedReasoningItems.isEmpty()) {
                val rawReasoning = round.reasoningItemJson.trim()
                val parsedReasoning = if (rawReasoning.isNotEmpty()) {
                    runCatching { JSONObject(rawReasoning) }.getOrNull()
                } else {
                    null
                }
                if (parsedReasoning != null && parsedReasoning.optString("type") == "reasoning") {
                    parsedReasoningItems += parsedReasoning
                }
            }
            parsedReasoningItems.forEach { input.put(it) }
            if (parsedReasoningItems.isEmpty() && round.thinking.isNotBlank() && isMimoModel(model)) {
                input.put(
                    JSONObject().apply {
                        put("type", "reasoning")
                        put("summary", JSONArray())
                        put(
                            "content",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("type", "reasoning_text")
                                    put("text", round.thinking)
                                },
                            ),
                        )
                    },
                )
            }
            if (text.isNotEmpty()) {
                input.put(
                    JSONObject().apply {
                        put("type", "message")
                        put("role", "assistant")
                        put(
                            "content",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("type", "output_text")
                                    put("text", text)
                                },
                            ),
                        )
                    },
                )
            }
            round.calls.forEach { call ->
                val raw = if (call.rawItemJson.isNotBlank()) {
                    runCatching { JSONObject(call.rawItemJson) }.getOrNull()
                } else {
                    null
                }
                if (raw != null && raw.optString("type") == "function_call") {
                    // 只保留 Responses 规范字段，避免上游严格过滤未知字段时报错
                    val item = JSONObject().apply {
                        put("type", "function_call")
                        if (raw.optString("id").isNotEmpty()) put("id", raw.optString("id"))
                        put("call_id", call.id)
                        put("name", raw.optString("name").ifBlank { call.name })
                        put("arguments", raw.optString("arguments").ifBlank { call.arguments.ifBlank { "{}" } })
                        if (raw.optString("status").isNotEmpty()) put("status", raw.optString("status"))
                    }
                    input.put(item)
                } else {
                    input.put(
                        JSONObject().apply {
                            put("type", "function_call")
                            put("call_id", call.id)
                            put("name", call.name)
                            put("arguments", call.arguments.ifBlank { "{}" })
                        },
                    )
                }
            }
            round.calls.forEach { call ->
                val result = round.results.firstOrNull { it.callId == call.id }
                input.put(
                    JSONObject().apply {
                        put("type", "function_call_output")
                        put("call_id", call.id)
                        put("output", resultOutput(result, turnImages.tool))
                    },
                )
            }
            // Responses 兼容端点对 function_call_output 数组形态支持不一，统一在工具结果之后追加带 input_image 的用户消息
            val images = turnImages.forRound(round)
            if (images.isNotEmpty()) {
                input.put(
                    JSONObject().apply {
                        put("type", "message")
                        put("role", "user")
                        put("content", ProtocolBlocks.responses(toolMediaCaption(images, sliceContextManifest(turn, turnImages.tool)), images))
                    },
                )
            }
        }
        return JSONObject().apply {
            put("model", model)
            put("stream", true)
            val system = turn.systemPrompt.trim()
            if (system.isNotEmpty()) put("instructions", system)
            put("input", input)
            if (turn.tools.isNotEmpty()) {
                put(
                    "tools",
                    JSONArray().apply {
                        turn.tools.forEach { spec ->
                            put(
                                JSONObject().apply {
                                    put("type", "function")
                                    put("name", spec.name)
                                    put("description", spec.description)
                                    put("parameters", spec.parameters)
                                },
                            )
                        }
                    },
                )
            }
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

    internal fun buildAnthropicBody(model: String, turn: AiTurn): JSONObject {
        val messages = JSONArray()
        val turnImages = planTurnImages(turn)
        val history = turn.history
        if (history.isNotEmpty() && history.first().role == ChatRole.Assistant) {
            messages.put(
                JSONObject().apply {
                    put("role", "user")
                    put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "继续")))
                },
            )
        }
        history.forEach { message ->
            val images = turnImages.forMessage(message)
            val text = historyText(message.text, images)
            if (text.isEmpty() && images.isEmpty()) return@forEach
            messages.put(
                JSONObject().apply {
                    put("role", if (message.role == ChatRole.User) "user" else "assistant")
                    put("content", ProtocolBlocks.anthropic(text, images))
                },
            )
        }
        turn.toolRounds().forEach { round ->
            val text = round.text.trim()
            if (round.calls.isNotEmpty()) {
                messages.put(
                    JSONObject().apply {
                        put("role", "assistant")
                        put(
                            "content",
                            JSONArray().apply {
                                val rawBlocks = if (round.thinkingBlocksJson.isNotBlank()) {
                                    runCatching { JSONArray(round.thinkingBlocksJson) }.getOrNull()
                                } else {
                                    null
                                }
                                if (rawBlocks != null) {
                                    for (i in 0 until rawBlocks.length()) {
                                        val block = rawBlocks.optJSONObject(i) ?: continue
                                        if (block.optString("type") == "thinking") put(block)
                                    }
                                }
                                if (text.isNotEmpty()) {
                                    put(
                                        JSONObject().apply {
                                            put("type", "text")
                                            put("text", text)
                                        },
                                    )
                                }
                                round.calls.forEach { call ->
                                    put(
                                        JSONObject().apply {
                                            put("type", "tool_use")
                                            put("id", call.id)
                                            put("name", call.name)
                                            put("input", parseArguments(call.arguments))
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
                messages.put(
                    JSONObject().apply {
                        put("role", "user")
                        put(
                            "content",
                            JSONArray().apply {
                                round.calls.forEach { call ->
                                    val result = round.results.firstOrNull { it.callId == call.id }
                                    val output = resultOutput(result, turnImages.tool)
                                    val images = result?.let { turnImages.tool.keptFor(it.callId) }.orEmpty()
                                    put(
                                        JSONObject().apply {
                                            put("type", "tool_result")
                                            put("tool_use_id", call.id)
                                            if (images.isNotEmpty()) {
                                                // Anthropic 的 tool_result 支持图文内容块，切片直接作为工具结果的一部分送入视觉上下文
                                                put(
                                                    "content",
                                                    ProtocolBlocks.anthropic(output + "\n" + toolMediaCaption(images, sliceContextManifest(turn, turnImages.tool)), images),
                                                )
                                            } else {
                                                put("content", output)
                                            }
                                            if (result?.isError == true) put("is_error", true)
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            } else if (text.isNotEmpty()) {
                messages.put(
                    JSONObject().apply {
                        put("role", "assistant")
                        put("content", text)
                    },
                )
            }
        }
        return JSONObject().apply {
            put("model", model)
            val system = turn.systemPrompt.trim()
            if (system.isNotEmpty()) put("system", system)
            put("max_tokens", 16384)
            put("stream", true)
            put("messages", messages)
            if (turn.tools.isNotEmpty()) {
                put(
                    "tools",
                    JSONArray().apply {
                        turn.tools.forEach { spec ->
                            put(
                                JSONObject().apply {
                                    put("name", spec.name)
                                    put("description", spec.description)
                                    put("input_schema", spec.parameters)
                                },
                            )
                        }
                    },
                )
            }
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

    internal fun buildGeminiBody(model: String, turn: AiTurn): JSONObject {
        val contents = JSONArray()
        val turnImages = planTurnImages(turn)
        turn.history.forEach { message ->
            val images = turnImages.forMessage(message)
            val text = historyText(message.text, images)
            if (text.isEmpty() && images.isEmpty()) return@forEach
            contents.put(
                JSONObject().apply {
                    put("role", if (message.role == ChatRole.User) "user" else "model")
                    put("parts", ProtocolBlocks.gemini(text, images))
                },
            )
        }
        turn.toolRounds().forEach { round ->
            val text = round.text.trim()
            if (round.calls.isNotEmpty()) {
                contents.put(
                    JSONObject().apply {
                        put("role", "model")
                        put(
                            "parts",
                            JSONArray().apply {
                                if (text.isNotEmpty()) put(JSONObject().put("text", text))
                                round.calls.forEach { call ->
                                    put(
                                        JSONObject().apply {
                                            put(
                                                "functionCall",
                                                JSONObject().apply {
                                                    put("name", call.name)
                                                    put("args", parseArguments(call.arguments))
                                                },
                                            )
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
                contents.put(
                    JSONObject().apply {
                        put("role", "user")
                        put(
                            "parts",
                            JSONArray().apply {
                                round.calls.forEach { call ->
                                    val result = round.results.firstOrNull { it.callId == call.id }
                                    put(
                                        JSONObject().apply {
                                            put(
                                                "functionResponse",
                                                JSONObject().apply {
                                                    put("name", call.name)
                                                    put("response", JSONObject().put("result", resultOutput(result, turnImages.tool)))
                                                },
                                            )
                                        },
                                    )
                                }
                                // Gemini 要求同一批工具结果收在同一个 user 轮，图片追加在全部 functionResponse 之后
                                val images = turnImages.forRound(round)
                                if (images.isNotEmpty()) {
                                    val imageParts = ProtocolBlocks.gemini(toolMediaCaption(images, sliceContextManifest(turn, turnImages.tool)), images)
                                    for (i in 0 until imageParts.length()) put(imageParts.getJSONObject(i))
                                }
                            },
                        )
                    },
                )
            } else if (text.isNotEmpty()) {
                contents.put(
                    JSONObject().apply {
                        put("role", "model")
                        put("parts", JSONArray().put(JSONObject().put("text", text)))
                    },
                )
            }
        }
        return JSONObject().apply {
            put("contents", contents)
            val system = turn.systemPrompt.trim()
            if (system.isNotEmpty()) {
                put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", system)),
                    ),
                )
            }
            if (turn.tools.isNotEmpty()) {
                put(
                    "tools",
                    JSONArray().put(
                        JSONObject().put(
                            "functionDeclarations",
                            JSONArray().apply {
                                turn.tools.forEach { spec ->
                                    put(
                                        JSONObject().apply {
                                            put("name", spec.name)
                                            put("description", spec.description)
                                            put("parameters", spec.parameters)
                                        },
                                    )
                                }
                            },
                        ),
                    ),
                )
            }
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
        calls: ToolCallCollector,
        emit: (AiChatEvent) -> Unit,
    ) {
        val responseApi = provider.protocol == AiProtocol.OpenAi && provider.responseApi
        val anthropicBlocks = mutableMapOf<Int, JSONObject>()
        readSse(source) { event, payload ->
            handleSse(provider.protocol, responseApi, event, payload, calls, emit, anthropicBlocks)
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
        calls: ToolCallCollector,
        emit: (AiChatEvent) -> Unit,
        anthropicBlocks: MutableMap<Int, JSONObject> = mutableMapOf(),
    ): Boolean {
        if (payload.trim() == "[DONE]") return true
        val root = runCatching { JSONObject(payload) }.getOrNull() ?: return false
        return when (protocol) {
            AiProtocol.OpenAi ->
                if (responseApi) {
                    handleResponsesEvent(event, root, calls, emit)
                } else {
                    handleOpenAiChunk(root, calls, emit)
                }

            AiProtocol.Anthropic -> handleAnthropicEvent(event, root, calls, emit, anthropicBlocks)
            AiProtocol.Gemini -> handleGeminiChunk(root, calls, emit)
        }
    }

    private fun handleOpenAiChunk(
        root: JSONObject,
        calls: ToolCallCollector,
        emit: (AiChatEvent) -> Unit,
    ): Boolean {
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
            readOpenAiToolCalls(delta, calls)
        }
        val finish = if (choice.isNull("finish_reason")) "" else choice.optString("finish_reason")
        return finish.isNotBlank() && finish != "null"
    }

    /** OpenAI 的工具调用分片：序号定位同一次调用，函数名与参数分别累加 */
    private fun readOpenAiToolCalls(delta: JSONObject, calls: ToolCallCollector) {
        val items = delta.optJSONArray("tool_calls") ?: return
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val key = "idx" + item.optInt("index", index)
            val id = item.optString("id")
            if (id.isNotEmpty()) calls.open(key, id)
            val function = item.optJSONObject("function") ?: continue
            val name = function.optString("name")
            if (name.isNotEmpty()) calls.appendName(key, name)
            val arguments = function.optString("arguments")
            if (arguments.isNotEmpty()) calls.appendArgs(key, arguments)
        }
    }

    private fun handleResponsesEvent(
        event: String?,
        root: JSONObject,
        calls: ToolCallCollector,
        emit: (AiChatEvent) -> Unit,
    ): Boolean {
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

            "response.output_item.added" -> {
                val item = root.optJSONObject("item") ?: return false
                when (item.optString("type")) {
                    "function_call" -> {
                        val key = item.optString("id")
                        val callId = item.optString("call_id")
                        if (key.isNotEmpty()) calls.open(key, callId.ifBlank { key })
                        val name = item.optString("name")
                        if (name.isNotEmpty()) calls.appendName(key, name)
                    }

                    "reasoning" -> emit(AiChatEvent.ReasoningItem(item.toString()))
                }
            }

            "response.function_call_arguments.delta" -> {
                val id = root.optString("item_id")
                val delta = root.optString("delta")
                if (id.isNotEmpty() && delta.isNotEmpty()) calls.appendArgs(id, delta)
            }

            "response.function_call_arguments.done" -> {
                val id = root.optString("item_id")
                val name = root.optString("name")
                val arguments = root.optString("arguments")
                if (id.isNotEmpty()) {
                    if (name.isNotEmpty()) calls.appendName(id, name)
                    if (arguments.isNotEmpty()) calls.setArgs(id, arguments)
                }
            }

            "response.output_item.done" -> {
                val item = root.optJSONObject("item") ?: return false
                when (item.optString("type")) {
                    "reasoning" -> emit(AiChatEvent.ReasoningItem(item.toString()))
                    "function_call" -> {
                        val key = item.optString("id")
                        val callId = item.optString("call_id")
                        if (key.isNotEmpty()) {
                            // 完成事件没有 call_id 时保留此前已记录的调用 ID，不能退回条目 ID
                            if (callId.isNotEmpty()) calls.open(key, callId)
                            else calls.ensure(key)
                            val name = item.optString("name")
                            if (name.isNotEmpty()) calls.appendName(key, name)
                            val arguments = item.optString("arguments")
                            if (arguments.isNotEmpty()) calls.setArgs(key, arguments)
                        }
                    }
                }
            }

            "response.completed" -> {
                val output = root.optJSONObject("response")?.optJSONArray("output")
                if (output != null) {
                    val emittedIds = mutableSetOf<String>()
                    var emittedFunctionCall = false
                    for (i in 0 until output.length()) {
                        val item = output.optJSONObject(i) ?: continue
                        when (item.optString("type")) {
                            "reasoning" -> emit(AiChatEvent.ReasoningItem(item.toString()))
                            "function_call" -> {
                                val key = item.optString("id")
                                val name = item.optString("name")
                                if (name.isEmpty()) continue
                                val callId = item.optString("call_id").ifBlank { key }
                                if (callId.isEmpty() || !emittedIds.add(callId)) continue
                                emittedFunctionCall = true
                                emit(
                                    AiChatEvent.ToolCall(
                                        AiToolCall(
                                            id = callId,
                                            name = name,
                                            arguments = item.optString("arguments"),
                                            rawItemJson = item.toString(),
                                        ),
                                    ),
                                )
                            }
                        }
                    }
                    if (emittedFunctionCall) calls.clear()
                }
                return true
            }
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

    private fun handleAnthropicEvent(
        event: String?,
        root: JSONObject,
        calls: ToolCallCollector,
        emit: (AiChatEvent) -> Unit,
        blocks: MutableMap<Int, JSONObject>,
    ): Boolean {
        val type = root.optString("type").ifBlank { event.orEmpty() }
        when (type) {
            "content_block_delta" -> {
                val delta = root.optJSONObject("delta") ?: return false
                val index = root.optInt("index", 0)
                when (delta.optString("type")) {
                    "thinking_delta" -> {
                        val text = delta.optString("thinking")
                        if (text.isNotEmpty()) {
                            val block = blocks[index]
                            if (block != null) block.put("thinking", block.optString("thinking") + text)
                            emit(AiChatEvent.Thinking(text))
                        }
                    }

                    "signature_delta" -> {
                        val signature = delta.optString("signature")
                        if (signature.isNotEmpty()) {
                            val block = blocks[index]
                            if (block != null) block.put("signature", block.optString("signature") + signature)
                        }
                    }

                    "text_delta" -> {
                        val text = delta.optString("text")
                        if (text.isNotEmpty()) emit(AiChatEvent.Text(text))
                    }

                    "input_json_delta" -> {
                        val key = "idx" + index
                        val partial = delta.optString("partial_json")
                        if (partial.isNotEmpty()) calls.appendArgs(key, partial)
                    }
                }
            }

            "content_block_start" -> {
                val block = root.optJSONObject("content_block") ?: return false
                val index = root.optInt("index", 0)
                when (block.optString("type")) {
                    "thinking" -> {
                        blocks[index] = JSONObject().apply {
                            put("type", "thinking")
                            put("thinking", block.optString("thinking"))
                            if (block.optString("signature").isNotEmpty()) {
                                put("signature", block.optString("signature"))
                            }
                        }
                    }

                    "tool_use" -> {
                        val key = "idx" + index
                        val id = block.optString("id")
                        if (id.isNotEmpty()) calls.open(key, id)
                        val name = block.optString("name")
                        if (name.isNotEmpty()) calls.appendName(key, name)
                    }
                }
            }

            "content_block_stop" -> {
                val index = root.optInt("index", 0)
                blocks.remove(index)?.let { block -> emit(AiChatEvent.ThinkingBlock(block.toString())) }
                val key = "idx" + index
                val call = calls.take(key)
                if (call != null) emit(AiChatEvent.ToolCall(call))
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

    private fun handleGeminiChunk(
        root: JSONObject,
        calls: ToolCallCollector,
        emit: (AiChatEvent) -> Unit,
    ): Boolean {
        root.optJSONObject("error")?.let { error ->
            emit(AiChatEvent.Error(error.optString("message").trim().ifBlank { "上游返回错误" }))
            return true
        }
        val candidate = root.optJSONArray("candidates")?.optJSONObject(0)
        val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
        if (parts != null) {
            for (index in 0 until parts.length()) {
                val part = parts.optJSONObject(index) ?: continue
                val call = part.optJSONObject("functionCall")
                if (call != null) {
                    // Gemini 直接给完整参数，不需要分片合并
                    val name = call.optString("name")
                    val key = "gem" + index + "-" + name
                    calls.open(key, key)
                    calls.appendName(key, name)
                    val args = call.optJSONObject("args")
                    if (args != null) calls.setArgs(key, args.toString())
                    val built = calls.take(key)
                    if (built != null) emit(AiChatEvent.ToolCall(built))
                    continue
                }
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

    /** 上游没有按流式返回时，把整段 JSON 当成一次增量读取 */
    private fun consumeJson(
        provider: AiProvider,
        responseApi: Boolean,
        body: String,
        calls: ToolCallCollector,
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
                                emit(AiChatEvent.ReasoningItem(item.toString()))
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

                            "function_call" -> {
                                val id = item.optString("call_id").ifBlank { item.optString("id") }
                                val name = item.optString("name")
                                val arguments = item.optString("arguments")
                                if (id.isNotEmpty() && name.isNotEmpty()) {
                                    emit(
                                        AiChatEvent.ToolCall(
                                            AiToolCall(
                                                id = id,
                                                name = name,
                                                arguments = arguments,
                                                rawItemJson = item.toString(),
                                            ),
                                        ),
                                    )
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
                    readOpenAiToolCalls(message, calls)
                }
            }

            AiProtocol.Anthropic -> {
                val content = root.optJSONArray("content")
                if (content != null) {
                    for (i in 0 until content.length()) {
                        val block = content.optJSONObject(i) ?: continue
                        when (block.optString("type")) {
                            "thinking" -> {
                                emit(AiChatEvent.ThinkingBlock(block.toString()))
                                val text = block.optString("thinking")
                                if (text.isNotEmpty()) emit(AiChatEvent.Thinking(text))
                            }

                            "text" -> {
                                val text = block.optString("text")
                                if (text.isNotEmpty()) emit(AiChatEvent.Text(text))
                            }

                            "tool_use" -> {
                                val id = block.optString("id")
                                val name = block.optString("name")
                                if (id.isNotEmpty()) calls.open(id, id)
                                if (name.isNotEmpty()) calls.appendName(id, name)
                                val input = block.optJSONObject("input")
                                if (input != null) calls.setArgs(id, input.toString())
                                val call = calls.take(id)
                                if (call != null) emit(AiChatEvent.ToolCall(call))
                            }
                        }
                    }
                }
            }

            AiProtocol.Gemini -> handleGeminiChunk(root, calls, emit)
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

    private fun isMimoModel(model: String): Boolean =
        model.lowercase().substringAfterLast('/').startsWith("mimo")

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

    // —— 工具调用合并 ——

    /**
     * 合并一轮里模型请求的工具调用。
     *
     * 各协议的分片方式不同：OpenAI 按序号给片段，Anthropic 按内容块给增量 JSON，
     * Response API 按条目 id 给增量，Gemini 直接给完整参数。
     * 这里统一按 key 累积，最后一次性取出。
     */
    data class ToolProgress(
        val key: String,
        val name: String,
        val argumentsLength: Int,
        val pathHint: String,
        val argumentsPreview: String,
    )

    private class ToolCallCollector(
        private val onProgress: ((ToolProgress) -> Unit)? = null,
    ) {

        private val order = mutableListOf<String>()
        private val items = mutableMapOf<String, MutableCall>()

        private fun builder(key: String): MutableCall =
            items.getOrPut(key) {
                order += key
                MutableCall()
            }

        fun ensure(key: String) {
            builder(key)
        }

        fun open(key: String, id: String) {
            val item = builder(key)
            // 已经拿到真实调用 ID 后，不再被条目 ID 或后续缺失字段覆盖
            if (id.isNotEmpty() && (item.id.isEmpty() || item.id == key)) item.id = id
        }

        fun clear() {
            order.clear()
            items.clear()
        }

        fun appendName(key: String, name: String) {
            val item = builder(key)
            if (item.name.isEmpty()) {
                item.name = name
                emitProgress(key, force = true)
            }
        }

        fun appendArgs(key: String, delta: String) {
            val item = builder(key)
            item.args.append(delta)
            emitProgress(key, force = false)
        }

        fun setArgs(key: String, args: String) {
            val item = builder(key)
            item.args = StringBuilder(args)
            emitProgress(key, force = true)
        }

        /** 按时间与字符增量节流，避免大段文件内容流式输出时刷爆界面刷新 */
        private fun emitProgress(key: String, force: Boolean) {
            val callback = onProgress ?: return
            val item = items[key] ?: return
            if (item.name.isEmpty()) return
            val now = System.currentTimeMillis()
            val length = item.args.length
            // 补齐参数时一旦路径已经出现就立刻刷新，让界面尽早显示文件名
            val pathHint = extractPathHint(item.args)
            val pathChanged = pathHint.isNotEmpty() && pathHint != item.lastPathHint
            if (!force && !pathChanged) {
                if (now - item.lastEmitAt < PROGRESS_INTERVAL_MS && length - item.lastEmitLength < PROGRESS_STEP_CHARS) {
                    return
                }
            }
            item.lastEmitAt = now
            item.lastEmitLength = length
            item.lastPathHint = pathHint
            callback(
                ToolProgress(
                    key = key,
                    name = item.name,
                    argumentsLength = length,
                    pathHint = pathHint,
                    argumentsPreview = item.args.substring(0, minOf(item.args.length, PROGRESS_PREVIEW_CHARS)),
                ),
            )
        }

        private fun extractPathHint(args: StringBuilder): String {
            if (args.isEmpty()) return ""
            val head = args.substring(0, minOf(args.length, 4096))
            val match = PATH_PATTERN.find(head) ?: return ""
            return match.groupValues[1]
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .take(200)
        }

        /** 取出并移除某个 key 上的调用 */
        fun take(key: String): AiToolCall? {
            val call = build(key) ?: return null
            order.remove(key)
            items.remove(key)
            return call
        }

        /** 把还没取走的调用按出现顺序交出去 */
        fun drain(): List<AiToolCall> = order.mapNotNull { build(it) }

        private fun build(key: String): AiToolCall? {
            val item = items[key] ?: return null
            if (item.name.isEmpty()) return null
            return AiToolCall(
                id = item.id.ifEmpty { "call_" + UUID.randomUUID().toString().replace("-", "").take(16) },
                name = item.name,
                arguments = item.args.toString(),
            )
        }

        private class MutableCall {
            var id: String = ""
            var name: String = ""
            var args: StringBuilder = StringBuilder()
            var lastEmitAt: Long = 0L
            var lastEmitLength: Int = 0
            var lastPathHint: String = ""
        }

        companion object {
            private const val PROGRESS_INTERVAL_MS = 140L
            private const val PROGRESS_STEP_CHARS = 120
            private const val PROGRESS_PREVIEW_CHARS = 200
            private val PATH_PATTERN = Regex("\"path\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)(?:\"|$)")
        }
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
