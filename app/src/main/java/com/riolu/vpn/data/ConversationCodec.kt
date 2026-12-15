package com.riolu.vpn.data

import com.riolu.vpn.core.model.AgentConversation
import org.json.JSONArray
import org.json.JSONObject

/**
 * 对话列表的本地存储格式：JSON 数组，一条记录对应一个对话摘要。
 *
 * 只信任 id 非空，其余字段缺失都用默认值补齐；解析失败的整条跳过或整体回落为空列表，
 * 存储损坏时不至于让对话栏打不开。
 */
internal object ConversationCodec {

    const val DEFAULT_TITLE = "新对话"

    fun encode(list: List<AgentConversation>): String {
        val array = JSONArray()
        list.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("preview", item.preview)
                    put("updatedAt", item.updatedAt)
                    put("pinned", item.pinned)
                },
            )
        }
        return array.toString()
    }

    fun decode(raw: String?): List<AgentConversation> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val id = obj.optString("id").trim()
                if (id.isEmpty()) return@mapNotNull null
                AgentConversation(
                    id = id,
                    title = obj.optString("title").trim().ifBlank { DEFAULT_TITLE },
                    preview = obj.optString("preview"),
                    updatedAt = obj.optLong("updatedAt", 0L),
                    pinned = obj.optBoolean("pinned", false),
                )
            }
        }.getOrDefault(emptyList())
    }

    /** 列表顺序：置顶在前，其余按最近更新倒序；时间与标题都相同时保持原顺序 */
    fun sort(list: List<AgentConversation>): List<AgentConversation> =
        list.sortedWith(
            compareBy<AgentConversation> { !it.pinned }
                .thenByDescending { it.updatedAt },
        )
}
