package com.riolu.vpn.data

import com.riolu.vpn.core.model.ChatApproval
import com.riolu.vpn.core.model.ChatAttachment
import com.riolu.vpn.core.model.ChatBlock
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatOp
import com.riolu.vpn.core.model.ChatOpKind
import com.riolu.vpn.core.model.ChatOpState
import com.riolu.vpn.core.model.ChatReply
import com.riolu.vpn.core.model.ChatReplyKind
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.model.ChatThinking
import com.riolu.vpn.core.agent.normalizeLegacyCancellationMessage
import org.json.JSONArray
import org.json.JSONObject

/**
 * 聊天消息的本地存储格式：JSON 数组，一条记录对应一条消息。
 *
 * 助手消息里的过程节点按顺序写进 blocks：成对单元（思考 + 回复）与操作子组分别带类型标签。
 * 解析时坏记录整条跳过、坏节点跳过，保证存储损坏时不至于让聊天页打不开。
 */
internal object ChatCodec {

    fun encode(messages: List<ChatMessage>): String {
        val array = JSONArray()
        messages.forEach { message ->
            array.put(
                JSONObject().apply {
                    put("id", message.id)
                    put("role", message.role.name.lowercase())
                    put("createdAt", message.createdAt)
                    put("text", message.text)
                    put("model", message.model)
                    put("processMs", message.processMs)
                    put("stopped", message.stopped)
                    put("attachments", JSONArray().apply {
                        message.attachments.forEach { attachment ->
                            put(
                                JSONObject().apply {
                                    put("id", attachment.id)
                                    put("originalName", attachment.originalName)
                                    put("mainType", attachment.mainType)
                                    put("mime", attachment.mime)
                                    put("size", attachment.size)
                                    put("status", attachment.status)
                                },
                            )
                        }
                    })
                    put("blocks", JSONArray().apply {
                        message.blocks.forEach { block ->
                            when (block) {
                                is ChatBlock.Segment -> put(
                                    JSONObject().apply {
                                        put("type", "segment")
                                        put("id", block.id)
                                        block.thinking?.let { thinking ->
                                            put("thinking", JSONObject().apply {
                                                put("text", thinking.text)
                                                put("durationMs", thinking.durationMs)
                                            })
                                        }
                                        block.reply?.let { reply ->
                                            put("reply", JSONObject().apply {
                                                put("text", reply.text)
                                                put("kind", reply.kind.name.lowercase())
                                            })
                                        }
                                    },
                                )

                                is ChatBlock.Operations -> put(
                                    JSONObject().apply {
                                        put("type", "operations")
                                        put("id", block.id)
                                        put("durationMs", block.durationMs)
                                        put("items", JSONArray().apply {
                                            block.items.forEach { item ->
                                                put(JSONObject().apply {
                                                    put("id", item.id)
                                                    put("kind", item.kind.name.lowercase())
                                                    put("name", item.name)
                                                    put("detail", item.detail)
                                                    put("state", item.state.name.lowercase())
                                                    put("args", item.args)
                                                    put("output", item.output)
                                                    if (item.progress.isNotBlank()) put("progress", item.progress)
                                                    if (item.progressPercent != null) put("progressPercent", item.progressPercent)
                                                    if (item.exitCode != null) put("exitCode", item.exitCode)
                                                    put("durationMs", item.durationMs)
                                                    item.approval?.let { approval -> put("approval", approval.name.lowercase()) }
                                                })
                                            }
                                        })
                                    },
                                )
                            }
                        }
                    })
                },
            )
        }
        return array.toString()
    }

    fun decode(raw: String?): List<ChatMessage> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val id = obj.optString("id").trim()
                if (id.isEmpty()) return@mapNotNull null
                val role = when (obj.optString("role").lowercase()) {
                    "assistant" -> ChatRole.Assistant
                    else -> ChatRole.User
                }
                ChatMessage(
                    id = id,
                    role = role,
                    createdAt = obj.optLong("createdAt", 0L),
                    text = obj.optString("text"),
                    model = obj.optString("model"),
                    processMs = obj.optLong("processMs", 0L),
                    stopped = obj.optBoolean("stopped", false),
                    attachments = decodeAttachments(obj.optJSONArray("attachments")),
                    blocks = decodeBlocks(obj.optJSONArray("blocks")),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun decodeAttachments(items: JSONArray?): List<ChatAttachment> {
        if (items == null) return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val obj = items.optJSONObject(index) ?: return@mapNotNull null
            val id = obj.optString("id").trim()
            if (id.isEmpty()) return@mapNotNull null
            ChatAttachment(
                id = id,
                originalName = obj.optString("originalName"),
                mainType = obj.optString("mainType"),
                mime = obj.optString("mime"),
                size = obj.optLong("size", 0L),
                status = obj.optString("status"),
            )
        }
    }

    private fun decodeBlocks(items: JSONArray?): List<ChatBlock> {
        if (items == null) return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val obj = items.optJSONObject(index) ?: return@mapNotNull null
            val id = obj.optString("id").trim()
            if (id.isEmpty()) return@mapNotNull null
            when (obj.optString("type").lowercase()) {
                "segment" -> {
                    val thinking = obj.optJSONObject("thinking")?.let { item ->
                        ChatThinking(
                            text = item.optString("text"),
                            durationMs = item.optLong("durationMs", 0L).coerceAtLeast(0L),
                        )
                    }
                    val reply = obj.optJSONObject("reply")?.let { item ->
                        ChatReply(
                            text = item.optString("text"),
                            kind = when (item.optString("kind").lowercase()) {
                                "final" -> ChatReplyKind.Final
                                else -> ChatReplyKind.Intermediate
                            },
                        )
                    }
                    ChatBlock.Segment(id = id, thinking = thinking, reply = reply)
                }

                "operations" -> {
                    val rows = obj.optJSONArray("items")
                    val list = if (rows == null) emptyList() else {
                        (0 until rows.length()).mapNotNull { rowIndex ->
                            val item = rows.optJSONObject(rowIndex) ?: return@mapNotNull null
                            val itemId = item.optString("id").trim().ifEmpty { "op-$rowIndex" }
                            ChatOp(
                                id = itemId,
                                kind = when (item.optString("kind").lowercase()) {
                                    "skill" -> ChatOpKind.Skill
                                    "plugin" -> ChatOpKind.Plugin
                                    else -> ChatOpKind.Tool
                                },
                                name = item.optString("name"),
                                detail = item.optString("detail"),
                                state = when (item.optString("state").lowercase()) {
                                    "generating" -> ChatOpState.Generating
                                    "running" -> ChatOpState.Running
                                    "failed" -> ChatOpState.Failed
                                    else -> ChatOpState.Done
                                },
                                args = item.optString("args"),
                                output = normalizeLegacyCancellationMessage(item.optString("output")),
                                progress = item.optString("progress"),
                                progressPercent = if (item.has("progressPercent")) item.optInt("progressPercent") else null,
                                exitCode = if (item.has("exitCode")) item.optInt("exitCode") else null,
                                durationMs = item.optLong("durationMs", 0L).coerceAtLeast(0L),
                                approval = when (item.optString("approval").lowercase()) {
                                    "pending" -> ChatApproval.Pending
                                    "allowed" -> ChatApproval.Allowed
                                    "denied" -> ChatApproval.Denied
                                    else -> null
                                },
                            )
                        }
                    }
                    ChatBlock.Operations(
                        id = id,
                        items = list,
                        durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                    )
                }

                else -> null
            }
        }
    }
}
