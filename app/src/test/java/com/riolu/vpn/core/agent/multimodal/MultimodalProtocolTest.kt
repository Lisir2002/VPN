package com.riolu.vpn.core.agent.multimodal

import com.riolu.vpn.core.agent.AttachmentStatus
import com.riolu.vpn.core.agent.AttachmentType
import com.riolu.vpn.core.model.AiToolCall
import com.riolu.vpn.core.model.AiToolResult
import com.riolu.vpn.core.model.AiToolRound
import com.riolu.vpn.core.model.ChatAttachment
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatRole
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class MultimodalProtocolTest {

    // —— 协议内容块 ——

    @Test
    fun `OpenAI Chat 块同时含文本与 image_url`() {
        val blocks = ProtocolBlocks.openAiChat("看图", listOf(media("img-1")))
        val text = blocks.getJSONObject(0)
        val image = blocks.getJSONObject(1)
        assertEquals("text", text.getString("type"))
        assertEquals("看图", text.getString("text"))
        assertEquals("image_url", image.getString("type"))
        val imageUrl = image.getJSONObject("image_url")
        assertEquals("data:image/jpeg;base64,QUJD", imageUrl.getString("url"))
        assertEquals("auto", imageUrl.getString("detail"))
    }

    @Test
    fun `Responses 块含 input_text 与 input_image`() {
        val blocks = ProtocolBlocks.responses("看", listOf(media("img-2")))
        assertEquals("input_text", blocks.getJSONObject(0).getString("type"))
        val image = blocks.getJSONObject(1)
        assertEquals("input_image", image.getString("type"))
        assertEquals("data:image/jpeg;base64,QUJD", image.getString("image_url"))
    }

    @Test
    fun `Anthropic 块用 base64 source 且剔除不支持格式`() {
        val blocks = ProtocolBlocks.anthropic(
            "图",
            listOf(media("img-3", "image/png"), media("img-4", "image/bmp")),
        )
        assertEquals("text", blocks.getJSONObject(0).getString("type"))
        val image = blocks.getJSONObject(1)
        assertEquals("image", image.getString("type"))
        val source = image.getJSONObject("source")
        assertEquals("base64", source.getString("type"))
        assertEquals("image/png", source.getString("media_type"))
        assertEquals("QUJD", source.getString("data"))
        assertFalse(blocks.toString().contains("image/bmp"))
    }

    @Test
    fun `Gemini 块含 text 与 inlineData`() {
        val blocks = ProtocolBlocks.gemini("图", listOf(media("img-5")))
        assertEquals("图", blocks.getJSONObject(0).getString("text"))
        val inline = blocks.getJSONObject(1).getJSONObject("inlineData")
        assertEquals("image/jpeg", inline.getString("mimeType"))
        assertEquals("QUJD", inline.getString("data"))
    }

    @Test
    fun `四协议都为 JPEG 图片生成图像内容块`() {
        val images = listOf(media("img-9"))
        assertEquals(1, countByType(ProtocolBlocks.openAiChat("图", images), "image_url"))
        assertEquals(1, countByType(ProtocolBlocks.responses("图", images), "input_image"))
        assertEquals(1, countByType(ProtocolBlocks.anthropic("图", images), "image"))
        assertEquals(1, countByKey(ProtocolBlocks.gemini("图", images), "inlineData"))
    }

    @Test
    fun `概览与切片分层媒体在四协议都生成图像块`() {
        val overview = media("ov-1").copy(tier = MediaTier.OVERVIEW)
        val slice = media("sl-1").copy(tier = MediaTier.SLICE)
        val images = listOf(overview, slice)
        assertEquals(2, countByType(ProtocolBlocks.openAiChat("图", images), "image_url"))
        assertEquals(2, countByType(ProtocolBlocks.responses("图", images), "input_image"))
        assertEquals(2, countByType(ProtocolBlocks.anthropic("图", images), "image"))
        assertEquals(2, countByKey(ProtocolBlocks.gemini("图", images), "inlineData"))
        assertEquals(MediaTier.OVERVIEW, overview.tier)
        assertEquals(MediaTier.SLICE, slice.tier)
    }

    @Test
    fun `附件在当前会话查不到记录时不进入图片保留计划`() {
        val history = listOf(message("one", listOf(attachment("missing-1"))))
        val plan = ImageBudget.plan(history) { null }
        assertTrue(plan.keptByMessage.isEmpty())
    }

    private fun countByType(blocks: JSONArray, type: String): Int {
        var count = 0
        for (i in 0 until blocks.length()) {
            if (blocks.getJSONObject(i).optString("type") == type) count++
        }
        return count
    }

    private fun countByKey(blocks: JSONArray, key: String): Int {
        var count = 0
        for (i in 0 until blocks.length()) {
            if (blocks.getJSONObject(i).has(key)) count++
        }
        return count
    }

    // —— 历史图片预算 ——

    @Test
    fun `最近两个用户轮保留原图更早轮退化为引用`() {
        val history = listOf(
            message("old", listOf(attachment("old-1"))),
            message("mid", listOf(attachment("mid-1"))),
            message("new", listOf(attachment("new-1"))),
        )
        val plan = ImageBudget.plan(history) { encoded[it.id] }
        assertEquals(setOf("mid", "new"), plan.keptByMessage.keys)
        assertEquals(setOf("old"), plan.degradedNotes.keys)
        assertTrue(plan.degradedNotes.getValue("old").contains("old-1"))
    }

    @Test
    fun `单轮图片数量上限被截断`() {
        val many = (1..9).map { attachment("img-$it") }
        val history = listOf(message("one", many))
        val plan = ImageBudget.plan(history) { encoded[it.id] }
        assertEquals(ImageBudget.MAX_IMAGES_PER_TURN, plan.keptByMessage.getValue("one").size)
    }

    @Test
    fun `非图像附件不进入图片保留计划`() {
        val history = listOf(
            message("doc", listOf(attachment("doc-1", mainType = AttachmentType.TEXT))),
        )
        val plan = ImageBudget.plan(history) { encoded[it.id] }
        assertTrue(plan.keptByMessage.isEmpty())
    }

    // —— 工具结果图片预算 ——

    @Test
    fun `工具结果图片按最新优先并复用单轮上限`() {
        val oldRound = AiToolRound(
            calls = listOf(AiToolCall("c1", "code_execute", "{}")),
            results = listOf(
                AiToolResult("c1", "code_execute", "旧切片", media = listOf(media("old-s1"))),
            ),
        )
        val newRound = AiToolRound(
            calls = listOf(AiToolCall("c2", "code_execute", "{}")),
            results = listOf(
                AiToolResult(
                    "c2",
                    "code_execute",
                    "新切片",
                    media = (1..9).map { media("new-s$it") },
                ),
            ),
        )
        val plan = ToolMediaBudget.plan(listOf(oldRound, newRound))
        assertEquals(ImageBudget.MAX_IMAGES_PER_TURN, plan.keptFor("c2").size)
        assertTrue(plan.keptFor("c1").isEmpty())
        assertEquals(1, plan.omittedFor("c2"))
        assertEquals(1, plan.omittedFor("c1"))
    }

    // —— 错误分类 ——

    @Test
    fun `鉴权失败不判为图片不支持`() {
        assertEquals(MediaErrorKind.AuthDenied, classify(401).kind)
        assertEquals(MediaErrorKind.AuthDenied, classify(403).kind)
    }

    @Test
    fun `限流与服务异常分别归类`() {
        assertEquals(MediaErrorKind.RateLimited, classify(429).kind)
        assertEquals(MediaErrorKind.ServerError, classify(502).kind)
    }

    @Test
    fun `错误体明确指向图片且能力缺失时才判为不支持`() {
        val unsupported = classify(400, "{\"error\":{\"message\":\"this model does not support image input\"}}")
        assertEquals(MediaErrorKind.UnsupportedMedia, unsupported.kind)
        val generic = classify(400, "{\"error\":{\"message\":\"invalid parameter value\"}}")
        assertEquals(MediaErrorKind.Unknown, generic.kind)
    }

    // —— 合规性拒绝不得误判为模型不支持 ——

    @Test
    fun `图片超大小限制归为请求不合规而非能力缺失`() {
        val english = classify(400, "{\"error\":{\"message\":\"image exceeds maximum size 5MB\"}}")
        assertEquals(MediaErrorKind.InvalidRequest, english.kind)
        val chinese = classify(400, "{\"error\":{\"message\":\"图片大小不能超过 10MB\"}}")
        assertEquals(MediaErrorKind.InvalidRequest, chinese.kind)
    }

    @Test
    fun `图片格式非法归为请求不合规而非能力缺失`() {
        val english = classify(400, "{\"error\":{\"message\":\"invalid image format\"}}")
        assertEquals(MediaErrorKind.InvalidRequest, english.kind)
        val notSupportedFormat = classify(400, "{\"error\":{\"message\":\"the uploaded image format is not supported\"}}")
        assertEquals(MediaErrorKind.InvalidRequest, notSupportedFormat.kind)
    }

    @Test
    fun `内容审核拦截归为请求不合规而非能力缺失`() {
        val body = "{\"error\":{\"message\":\"This content was blocked by the safety policy: sensitive image\"}}"
        assertEquals(MediaErrorKind.InvalidRequest, classify(400, body).kind)
    }

    // —— 各协议明确能力缺失的真实错误形态 ——

    @Test
    fun `OpenAI 形态明确不支持图片判为能力缺失`() {
        // 来源：OpenAI 错误体结构 https://platform.openai.com/docs/guides/error-codes；
        // 消息形态参考公开报错 “Model '...' does not support image inputs. Try again with a vision model.”
        val body = "{\"error\":{\"type\":\"invalid_request_error\",\"message\":\"Model 'gpt-x' does not support image inputs. Try again with a vision model.\"}}"
        assertEquals(MediaErrorKind.UnsupportedMedia, classify(400, body).kind)
    }

    @Test
    fun `中文明确不支持图片输入判为能力缺失`() {
        val body = "{\"error\":{\"message\":\"当前模型不支持图片输入\"}}"
        assertEquals(MediaErrorKind.UnsupportedMedia, classify(400, body).kind)
    }

    @Test
    fun `Anthropic 形态明确不支持图片判为能力缺失`() {
        // 来源：https://docs.anthropic.com/claude/reference/errors，错误体为
        // {"type":"error","error":{"type":"invalid_request_error","message":"..."}}
        val body = "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"This model does not support images\"}}"
        assertEquals(MediaErrorKind.UnsupportedMedia, classify(400, body).kind)
    }

    @Test
    fun `Gemini 形态明确不支持图片判为能力缺失`() {
        // 来源：https://ai.google.dev/gemini-api/docs/generate-content/api-errors，错误体为
        // {"error":{"code":400,"status":"INVALID_ARGUMENT","message":"..."}}
        val body = "{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"message\":\"This model does not support images\"}}"
        assertEquals(MediaErrorKind.UnsupportedMedia, classify(400, body).kind)
    }

    @Test
    fun `网络异常归为网络错误`() {
        val outcome = MediaErrorClassifier.classify(null, null, SocketTimeoutException("timeout"))
        assertEquals(MediaErrorKind.NetworkError, outcome.kind)
    }

    // —— 降级授权策略 ——

    @Test
    fun `始终允许才可自动降级并持久化`() {
        assertTrue(MediaConsentPolicy.mayAutoFallback(MediaConsentDecision.AllowAlways))
        assertTrue(MediaConsentPolicy.persistForSupplier(MediaConsentDecision.AllowAlways))
        assertFalse(MediaConsentPolicy.mayAutoFallback(MediaConsentDecision.AllowOnce))
        assertFalse(MediaConsentPolicy.persistForSupplier(MediaConsentDecision.AllowOnce))
        assertFalse(MediaConsentPolicy.persistForSupplier(MediaConsentDecision.Deny))
    }

    // —— 夹具 ——

    private val encoded: Map<String, EncodedMedia> = listOf(
        "old-1", "mid-1", "new-1", "doc-1",
        *((1..9).map { "img-$it" }.toTypedArray()),
    ).associateWith { media(it) }

    private fun media(id: String, mime: String = "image/jpeg") = EncodedMedia(
        id = id,
        originalName = "$id.jpg",
        mimeType = mime,
        base64 = "QUJD",
        kind = MediaKind.IMAGE,
    )

    private fun attachment(id: String, mainType: String = AttachmentType.IMAGE) = ChatAttachment(
        id = id,
        originalName = "$id.bin",
        mainType = mainType,
        mime = "image/jpeg",
        size = 1000L,
        status = AttachmentStatus.UNDERSTANDABLE,
    )

    private fun message(id: String, attachments: List<ChatAttachment>) = ChatMessage(
        id = id,
        role = ChatRole.User,
        text = "消息 $id",
        attachments = attachments,
    )

    private fun classify(code: Int?, body: String? = "{\"error\":{\"message\":\"x\"}}") =
        MediaErrorClassifier.classify(code, body, null)
}
