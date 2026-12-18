package com.riolu.vpn.core.agent.multimodal

import org.json.JSONArray
import org.json.JSONObject

/**
 * 把正文与已编码图片翻译成各上游协议的内容块。
 *
 * 各协议形态按官方规范落地：
 * - OpenAI Chat Completions：content 为数组，text 块与 image_url 块并列；
 * - OpenAI Responses：input_text / input_image 条目；
 * - Anthropic：text 块与 image 块，image 走 base64 source，仅接受 jpeg/png/gif/webp；
 * - Gemini：parts 数组，text 与 inlineData 并列。
 *
 * 这里只拼装中立的 JSON，不做网络请求；编码器与预算由调用方在更上层完成。
 */
object ProtocolBlocks {

    /** OpenAI Chat Completions 消息 content 数组 */
    fun openAiChat(text: String, images: List<EncodedMedia>): JSONArray = JSONArray().apply {
        if (text.isNotBlank()) {
            put(JSONObject().put("type", "text").put("text", text))
        }
        images.forEach { image ->
            put(
                JSONObject().apply {
                    put("type", "image_url")
                    put(
                        "image_url",
                        JSONObject()
                            .put("url", image.dataUrl())
                            .put("detail", "auto"),
                    )
                },
            )
        }
    }

    /** OpenAI Responses 消息 content 条目数组 */
    fun responses(text: String, images: List<EncodedMedia>): JSONArray = JSONArray().apply {
        if (text.isNotBlank()) {
            put(JSONObject().put("type", "input_text").put("text", text))
        }
        images.forEach { image ->
            put(
                JSONObject().apply {
                    put("type", "input_image")
                    put("image_url", image.dataUrl())
                },
            )
        }
    }

    /** Anthropic 消息 content 数组；不被接受的图片格式跳过，避免上游拒绝整段请求 */
    fun anthropic(text: String, images: List<EncodedMedia>): JSONArray = JSONArray().apply {
        if (text.isNotBlank()) {
            put(JSONObject().put("type", "text").put("text", text))
        }
        images.filter { MediaClassifier.anthropicSupportedMime(it.mimeType) }.forEach { image ->
            put(
                JSONObject().apply {
                    put("type", "image")
                    put(
                        "source",
                        JSONObject()
                            .put("type", "base64")
                            .put("media_type", image.mimeType)
                            .put("data", image.base64),
                    )
                },
            )
        }
    }

    /** Gemini 消息 parts 数组 */
    fun gemini(text: String, images: List<EncodedMedia>): JSONArray = JSONArray().apply {
        if (text.isNotBlank()) {
            put(JSONObject().put("text", text))
        }
        images.forEach { image ->
            put(
                JSONObject().apply {
                    put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", image.mimeType)
                            .put("data", image.base64),
                    )
                },
            )
        }
    }
}
