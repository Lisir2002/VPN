package com.riolu.vpn.data

import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.core.model.WorkspaceDefaults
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
                    put("order", item.order)
                    put("workspaceId", item.workspaceId)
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
                val updatedAt = obj.optLong("updatedAt", 0L)
                AgentConversation(
                    id = id,
                    title = obj.optString("title").trim().ifBlank { DEFAULT_TITLE },
                    preview = obj.optString("preview"),
                    updatedAt = updatedAt,
                    pinned = obj.optBoolean("pinned", false),
                    // 老版本没有 order 字段：按更新时间倒序还原成初始顺序
                    order = if (obj.has("order")) obj.optLong("order", 0L) else -updatedAt,
                    workspaceId = obj.optString("workspaceId").trim().ifBlank { WorkspaceDefaults.DEFAULT_ID },
                )
            }
        }.getOrDefault(emptyList())
    }

    /**
     * 列表顺序：置顶在前，其余按手动顺序排；顺序相同再按更新时间倒序兜底。
     */
    fun sort(list: List<AgentConversation>): List<AgentConversation> =
        list.sortedWith(
            compareBy<AgentConversation> { !it.pinned }
                .thenBy { it.order }
                .thenByDescending { it.updatedAt },
        )

    /** 把列表按给定 id 顺序重排：手动顺序直接写成序号，未出现的条目保持原顺序值 */
    fun reorder(list: List<AgentConversation>, orderedIds: List<String>): List<AgentConversation> {
        val positions = orderedIds.withIndex().associate { (index, id) -> id to index.toLong() }
        return list.map { item -> positions[item.id]?.let { item.copy(order = it) } ?: item }
    }
}
