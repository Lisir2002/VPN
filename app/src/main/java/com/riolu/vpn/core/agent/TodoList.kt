package com.riolu.vpn.core.agent

import org.json.JSONArray
import org.json.JSONObject

/** 任务清单里的一项 */
data class TodoItem(
    val content: String,
    val status: String,
)

/** 解析后的任务清单状态 */
data class TodoState(
    val items: List<TodoItem>,
    val explanation: String = "",
    val updatedAt: Long = 0L,
)

/**
 * 任务清单的校验、序列化与展示。
 *
 * 状态只保留四种：pending（待办）、in_progress（进行中）、completed（已完成）、cancelled（已取消）；
 * 同一时间最多只允许一项处于进行中，清单最多 20 项，避免模型把计划写成流水账。
 */
object TodoList {

    val STATUSES = listOf("pending", "in_progress", "completed", "cancelled")
    const val MAX_ITEMS = 20
    const val MAX_CONTENT_CHARS = 200
    const val MAX_EXPLANATION_CHARS = 400

    /** 把模型传来的 items 数组解析成清单，返回 (清单, 错误信息) */
    fun parseItems(raw: JSONArray?): Pair<List<TodoItem>?, String?> {
        if (raw == null) return null to "items 必须是数组"
        if (raw.length() > MAX_ITEMS) return null to "任务清单最多 $MAX_ITEMS 项，请合并或精简"
        val items = mutableListOf<TodoItem>()
        for (index in 0 until raw.length()) {
            val obj = raw.optJSONObject(index)
                ?: return null to "第 ${index + 1} 项必须是包含 content 和 status 的对象"
            val content = obj.optString("content").trim().replace('\n', ' ').replace('\r', ' ')
            if (content.isEmpty()) return null to "第 ${index + 1} 项缺少 content"
            if (content.length > MAX_CONTENT_CHARS) {
                return null to "第 ${index + 1} 项内容过长（${content.length} 字），最多 $MAX_CONTENT_CHARS 字"
            }
            val status = obj.optString("status").trim().lowercase()
            if (status !in STATUSES) {
                return null to "第 ${index + 1} 项状态不合法：$status，只能是 ${STATUSES.joinToString("、")}"
            }
            items += TodoItem(content, status)
        }
        val active = items.count { it.status == "in_progress" }
        if (active > 1) return null to "同一时间最多只能有一个 in_progress 任务，请先把其他任务改回 pending"
        return items to null
    }

    fun encode(items: List<TodoItem>, explanation: String, updatedAt: Long): String {
        val array = JSONArray()
        items.forEach { item ->
            array.put(
                JSONObject()
                    .put("content", item.content)
                    .put("status", item.status),
            )
        }
        return JSONObject()
            .put("version", 1)
            .put("updatedAt", updatedAt)
            .put("explanation", explanation.take(MAX_EXPLANATION_CHARS))
            .put("items", array)
            .toString()
    }

    /** 从容器里的 todo.json 解出清单；文件内容损坏时返回错误信息 */
    fun decode(raw: String): Pair<TodoState?, String?> {
        val text = raw.trim()
        if (text.isEmpty()) return TodoState(emptyList()) to null
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: return null to "任务清单文件内容损坏，请用 action=write 重新写入清单"
        val array = root.optJSONArray("items") ?: JSONArray()
        val (items, error) = parseItems(array)
        if (items == null) return null to error
        val explanation = root.optString("explanation").trim()
        val updatedAt = root.optLong("updatedAt", 0L)
        return TodoState(items = items, explanation = explanation, updatedAt = updatedAt) to null
    }

    fun render(items: List<TodoItem>, explanation: String = ""): String {
        if (items.isEmpty()) return "当前任务清单为空。"
        val completed = items.count { it.status == "completed" }
        val builder = StringBuilder()
        builder.append("任务清单（").append(completed).append("/").append(items.size).append(" 已完成）\n")
        items.forEachIndexed { index, item ->
            builder.append(index + 1)
                .append(". [")
                .append(item.status)
                .append("] ")
                .append(item.content)
                .append('\n')
        }
        if (explanation.isNotBlank()) {
            builder.append("说明：").append(explanation.take(MAX_EXPLANATION_CHARS))
        }
        return builder.toString().trimEnd()
    }
}