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

/** 任务清单的完成情况；已取消的任务不计入分母 */
data class TodoProgress(
    val completed: Int,
    val total: Int,
    val active: Int,
    val cancelled: Int,
) {
    val allDone: Boolean get() = total > 0 && completed == total
    val allCancelled: Boolean get() = total == 0 && cancelled > 0
    val fraction: Float get() = if (total > 0) completed.toFloat() / total else 0f
    val percent: Int get() = (fraction * 100f + 0.5f).toInt().coerceIn(0, 100)
}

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

    /** 统计有效任务的完成进度：cancelled 项只展示，不占分母 */
    fun progress(items: List<TodoItem>): TodoProgress {
        val effective = items.filter { it.status != "cancelled" }
        return TodoProgress(
            completed = effective.count { it.status == "completed" },
            total = effective.size,
            active = effective.count { it.status == "in_progress" },
            cancelled = items.size - effective.size,
        )
    }

    /**
     * 从模型写入参数里提取清单，用于工具执行期间的即时预览。
     * 参数尚不完整或校验不通过时返回 null，界面继续沿用上一份有效清单。
     */
    fun parseWriteArgs(rawArgs: String): TodoState? {
        if (rawArgs.isBlank()) return null
        val root = runCatching { JSONObject(rawArgs) }.getOrNull() ?: return null
        if (!root.optString("action").trim().equals("write", ignoreCase = true)) return null
        val (items, _) = parseItems(root.optJSONArray("items"))
        if (items == null) return null
        return TodoState(
            items = items,
            explanation = root.optString("explanation").trim().take(MAX_EXPLANATION_CHARS),
        )
    }

    /**
     * 解析工具返回的任务清单文本，兼容 write 与 read 的输出。
     * 返回空清单表示清单被清空或当前没有清单；无法识别时返回 null。
     */
    fun parseRendered(raw: String): TodoState? {
        val text = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (text.isEmpty()) return null
        if (text.startsWith("任务清单已清空") ||
            text.startsWith("当前没有任务清单") ||
            text.startsWith("当前任务清单为空")
        ) {
            return TodoState(emptyList())
        }
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val headerIndex = lines.indexOfFirst { it.startsWith("任务清单（") && it.endsWith("已完成）") }
        if (headerIndex < 0) return null
        val itemPattern = Regex("""^(\d+)\.\s*\[(pending|in_progress|completed|cancelled)]\s*(.*)$""")
        val items = mutableListOf<TodoItem>()
        var explanation = ""
        for (line in lines.drop(headerIndex + 1)) {
            val match = itemPattern.matchEntire(line)
            if (match != null) {
                val content = match.groupValues[3].trim()
                if (content.isNotEmpty()) {
                    items += TodoItem(content = content, status = match.groupValues[2])
                }
                continue
            }
            if (line.startsWith("说明：")) {
                explanation = line.removePrefix("说明：").trim().take(MAX_EXPLANATION_CHARS)
            }
        }
        if (items.size > MAX_ITEMS) return null
        if (items.count { it.status == "in_progress" } > 1) return null
        return TodoState(items = items, explanation = explanation)
    }

    fun render(items: List<TodoItem>, explanation: String = ""): String {
        if (items.isEmpty()) return "当前任务清单为空。"
        val stateProgress = progress(items)
        val builder = StringBuilder()
        builder.append("任务清单（")
            .append(stateProgress.completed)
            .append("/")
            .append(stateProgress.total)
            .append(" 已完成）\n")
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