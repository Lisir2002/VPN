package com.riolu.vpn.core.agent

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

/**
 * 从本地 JSON 或 HTML 文件中提取少量结构化信息。
 *
 * 面向体积很大的接口响应、网页内嵌脚本（例如 RENDER_DATA、__INIT_PROPS__、__NEXT_DATA__）：
 * 只返回结构摘要或按路径选中的字段，并对输出做硬上限，避免模型把几 MB 内容直接打印到终端。
 */
object StructuredDataInspector {

    const val MAX_FILE_BYTES = 16 * 1024 * 1024
    const val DEFAULT_OUTPUT_CHARS = 4000
    const val MAX_OUTPUT_CHARS = 8000
    private const val MAX_LIST_ITEMS = 200
    private const val MAX_SINGLE_ITEM_CHARS = 700

    private val SCRIPT_BLOCK = Regex(
        "<script\\b([^>]*)>(.*?)</script>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val SCRIPT_ID = Regex("(?i)\\bid\\s*=\\s*[\"']([^\"']+)[\"']")
    private val SCRIPT_TYPE = Regex("(?i)\\btype\\s*=\\s*[\"']([^\"']+)[\"']")
    private val SCRIPT_SRC = Regex("(?i)\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']")

    fun inspect(
        fileName: String,
        content: String,
        action: String,
        key: String = "",
        script: String = "",
        offset: Int = 0,
        limit: Int = DEFAULT_OUTPUT_CHARS,
    ): Pair<String, Boolean> {
        if (content.isBlank()) return "文件内容为空：$fileName" to false
        if (content.indexOf('\u0000') >= 0) {
            return "文件是二进制内容，不能按 JSON/HTML 解析：$fileName" to true
        }
        val maxChars = limit.coerceIn(400, MAX_OUTPUT_CHARS)
        val start = offset.coerceAtLeast(0)
        return when (action.trim().lowercase()) {
            "summary", "" -> if (looksLikeHtml(content)) {
                htmlSummary(fileName, content, maxChars) to false
            } else {
                jsonSummary(fileName, content, maxChars) to false
            }

            "json_get" -> jsonGet(fileName, content, key.trim(), start, maxChars) to false
            "html_get" -> htmlGet(fileName, content, script.trim(), key.trim(), start, maxChars) to false
            else -> "action 只能是 summary、json_get 或 html_get。" to true
        }
    }

    private fun looksLikeHtml(content: String): Boolean {
        val head = content.take(2000).lowercase()
        return head.contains("<html") || head.contains("<!doctype html") || head.contains("<script") ||
            content.contains("RENDER_DATA") || content.contains("__INIT_PROPS__") || content.contains("__NEXT_DATA__")
    }

    private fun jsonSummary(fileName: String, raw: String, maxChars: Int): String {
        val parsed = parseJsonValue(raw)
            ?: return "无法解析为 JSON：$fileName（长度约 ${raw.length} 字符）。可以先用 extract_data(action=\"summary\") 以外的 grep/search_files 检查片段，或确认文件内容。"
        val builder = StringBuilder()
        builder.append("文件：").append(fileName).append("（JSON，约 ").append(raw.length).append(" 字符）\n")
        builder.append("顶层类型：").append(typeLabel(parsed)).append('\n')
        appendStructure(builder, parsed, prefix = "", depth = 0, maxDepth = 2)
        builder.append("\n查看具体字段用 extract_data(action=\"json_get\", key=\"字段.子字段\")；数组可用 offset/limit 分页。")
        return clip(builder.toString().trimEnd(), maxChars)
    }

    private fun jsonGet(
        fileName: String,
        raw: String,
        key: String,
        offset: Int,
        maxChars: Int,
    ): String {
        val parsed = parseJsonValue(raw)
            ?: return "无法解析为 JSON：$fileName（长度约 ${raw.length} 字符）。"
        if (key.isEmpty()) {
            val builder = StringBuilder()
            builder.append("文件：").append(fileName).append("（JSON，约 ").append(raw.length).append(" 字符）\n")
            appendStructure(builder, parsed, prefix = "", depth = 0, maxDepth = 2)
            return clip(builder.toString().trimEnd(), maxChars)
        }
        val target = resolvePath(parsed, key)
            ?: return "找不到路径：$key。可用 extract_data(action=\"summary\") 查看顶层结构。"
        return renderSelected("$fileName · $key", target, offset, maxChars)
    }

    private fun htmlSummary(fileName: String, html: String, maxChars: Int): String {
        val scripts = collectScripts(html)
        val builder = StringBuilder()
        builder.append("文件：").append(fileName).append("（HTML，约 ").append(html.length).append(" 字符）\n")
        if (scripts.isEmpty()) {
            builder.append("没有发现 <script> 内嵌脚本。可以把页面正文交给 web_fetch 提取可读文本。")
            return clip(builder.toString(), maxChars)
        }
        builder.append("发现 ").append(scripts.size).append(" 段 <script>（按体积列出前 12 段）：\n")
        scripts.sortedByDescending { it.content.length }.take(12).forEachIndexed { index, item ->
            builder.append("- [").append(index + 1).append("] ")
            builder.append("id=").append(item.id.ifBlank { "（无）" })
            if (item.type.isNotBlank()) builder.append(" type=").append(item.type)
            if (item.src.isNotBlank()) builder.append(" src=").append(item.src.take(120))
            builder.append(" 长度=").append(item.content.length)
            val hint = payloadHint(item.content)
            if (hint.isNotBlank()) builder.append(" ").append(hint)
            builder.append('\n')
        }
        if (scripts.size > 12) builder.append("…（其余 ").append(scripts.size - 12).append(" 段较小，未列出）\n")
        val named = scripts.mapNotNull { item ->
            item.id.takeIf { it.isNotBlank() }?.let { "$it=${item.content.length}" }
        }.take(8)
        if (named.isNotEmpty()) {
            builder.append("可按脚本 id 提取：").append(named.joinToString("、")).append('\n')
        }
        builder.append("不要直接打印整段脚本；用 extract_data(action=\"html_get\", script=\"RENDER_DATA\", key=\"字段路径\") 只取需要的字段。")
        return clip(builder.toString().trimEnd(), maxChars)
    }

    private fun htmlGet(
        fileName: String,
        html: String,
        selector: String,
        key: String,
        offset: Int,
        maxChars: Int,
    ): String {
        val scripts = collectScripts(html)
        if (scripts.isEmpty()) return "文件里没有发现 <script> 内嵌脚本：$fileName"
        val target = if (selector.isEmpty()) {
            scripts.maxByOrNull { it.content.length }
        } else {
            scripts.firstOrNull { it.id.equals(selector, ignoreCase = true) }
                ?: scripts.firstOrNull { it.attrs.contains(selector, ignoreCase = true) }
                ?: scripts.firstOrNull { it.content.contains(selector, ignoreCase = true) }
        } ?: return buildString {
            append("没有找到脚本：").append(selector).append("。可用脚本：")
            val labels = scripts.mapIndexed { index, item ->
                val name = item.id.ifBlank { item.type.ifBlank { "script#${index + 1}" } }
                "$name(${item.content.length})"
            }.take(10)
            append(labels.joinToString("、").ifBlank { "（无）" })
        }
        val payloadText = target.content.trim()
        val decoded = decodeScriptPayload(payloadText)
        if (decoded == null) {
            val preview = payloadText.replace(Regex("\\s+"), " ").take(500)
            return "脚本 ${selector.ifBlank { "（最大脚本）" }} 不是可解析的 JSON（长度 ${payloadText.length}）：\n$preview…\n" +
                "可以改用 shell 的 grep/python3 只提取需要的键值，注意只输出少量字段（不要打印整段脚本）。"
        }
        val parsed = parseJsonValue(decoded)
            ?: return "脚本 ${selector.ifBlank { "（最大脚本）" }} 解码后仍不是标准 JSON（长度 ${decoded.length}）；请用 grep/python3 精确提取单个字段。"
        if (key.isEmpty()) {
            val builder = StringBuilder()
            builder.append("脚本：").append(target.id.ifBlank { selector.ifBlank { "最大脚本" } })
                .append("（解码后 JSON，约 ").append(decoded.length).append(" 字符）\n")
            builder.append("顶层类型：").append(typeLabel(parsed)).append('\n')
            appendStructure(builder, parsed, prefix = "", depth = 0, maxDepth = 2)
            builder.append("\n用 extract_data(action=\"html_get\", script=\"").append(target.id.ifBlank { selector })
                .append("\", key=\"字段.子字段\") 查看具体字段。")
            return clip(builder.toString().trimEnd(), maxChars)
        }
        val resolved = resolvePath(parsed, key)
            ?: return "在脚本 ${target.id.ifBlank { selector }} 中找不到路径：$key。先不带 key 调用 action=\"html_get\" 查看顶层结构。"
        return renderSelected("$fileName · ${target.id.ifBlank { selector }} · $key", resolved, offset, maxChars)
    }

    private fun parseJsonValue(raw: String): Any? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) return runCatching { JSONObject(trimmed) }.getOrNull()
        if (trimmed.startsWith("[")) return runCatching { JSONArray(trimmed) }.getOrNull()
        return null
    }

    private fun resolvePath(root: Any, rawPath: String): Any? {
        val normalized = rawPath.trim().removePrefix("$").removePrefix(".")
        if (normalized.isEmpty()) return root
        val parts = normalized
            .replace(Regex("\\[(\\d+)]"), ".$1")
            .split('.')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        var current: Any? = root
        for (part in parts) {
            current = when (val node = current) {
                is JSONObject -> if (node.has(part)) node.opt(part) else return null
                is JSONArray -> {
                    val index = part.toIntOrNull() ?: return null
                    if (index in 0 until node.length()) node.opt(index) else return null
                }
                else -> return null
            }
            if (current == JSONObject.NULL) return null
        }
        return current
    }

    private fun renderSelected(label: String, value: Any?, offset: Int, maxChars: Int): String {
        if (value == null || value == JSONObject.NULL) return "$label：null"
        return when (value) {
            is JSONArray -> {
                val total = value.length()
                if (total == 0) return "$label：空数组（0 项）"
                val start = offset.coerceIn(0, total)
                if (start >= total) return "$label：数组共 $total 项，offset=$offset 已超出范围。"
                val builder = StringBuilder()
                builder.append(label).append("：数组共 ").append(total).append(" 项，从第 ").append(start + 1).append(" 项开始：\n")
                var index = start
                var shown = 0
                while (index < total && shown < MAX_LIST_ITEMS) {
                    val item = value.opt(index)
                    val rendered = compactValue(item).let {
                        if (it.length > MAX_SINGLE_ITEM_CHARS) it.take(MAX_SINGLE_ITEM_CHARS) + " …" else it
                    }
                    val line = "[$index] $rendered\n"
                    if (shown > 0 && builder.length + line.length > maxChars - 120) break
                    builder.append(line)
                    shown++
                    index++
                }
                val next = start + shown
                if (next < total) {
                    builder.append("…（还有 ").append(total - next).append(" 项，继续读取请传 offset=").append(next).append("）")
                }
                clip(builder.toString().trimEnd(), maxChars)
            }

            is JSONObject -> {
                val compact = value.toString(2)
                val keys = buildList {
                    val iterator = value.keys()
                    while (iterator.hasNext()) add(iterator.next())
                }
                val builder = StringBuilder()
                builder.append(label).append("：对象（").append(keys.size).append(" 个字段：")
                    .append(keys.take(12).joinToString("、")).append(if (keys.size > 12) "…" else "").append("）\n")
                builder.append(compact)
                builder.append("\n可用 key=\"").append(label.substringAfterLast(" · ")).append(".子字段\" 继续深入。")
                clip(builder.toString(), maxChars)
            }

            else -> clip("$label：$value", maxChars)
        }
    }

    private fun appendStructure(
        builder: StringBuilder,
        value: Any?,
        prefix: String,
        depth: Int,
        maxDepth: Int,
    ) {
        if (depth >= maxDepth) return
        when (value) {
            is JSONObject -> {
                val keys = buildList {
                    val iterator = value.keys()
                    while (iterator.hasNext()) add(iterator.next())
                }
                keys.take(20).forEach { key ->
                    val child = value.opt(key)
                    val path = if (prefix.isEmpty()) key else "$prefix.$key"
                    builder.append("  ".repeat(depth + 1)).append("- ").append(path).append(": ")
                        .append(typeLabel(child))
                    when (child) {
                        is JSONObject -> builder.append("（").append(child.length()).append(" 个字段）")
                        is JSONArray -> builder.append("（").append(child.length()).append(" 项）")
                        is String -> builder.append("（").append(child.length).append(" 字符）")
                    }
                    builder.append('\n')
                    if (depth + 1 < maxDepth && (child is JSONObject || child is JSONArray)) {
                        if (child is JSONObject) {
                            appendStructure(builder, child, path, depth + 1, maxDepth)
                        } else if (child is JSONArray && child.length() > 0) {
                            val first = child.opt(0)
                            if (first is JSONObject || first is JSONArray) {
                                builder.append("  ".repeat(depth + 2)).append("- ").append(path).append("[0]: ")
                                    .append(typeLabel(first))
                                if (first is JSONObject) builder.append("（").append(first.length()).append(" 个字段）")
                                if (first is JSONArray) builder.append("（").append(first.length()).append(" 项）")
                                builder.append('\n')
                                appendStructure(builder, first, "$path[0]", depth + 2, maxDepth)
                            }
                        }
                    }
                }
                if (keys.size > 20) builder.append("  ".repeat(depth + 1)).append("…（还有 ").append(keys.size - 20).append(" 个字段）\n")
            }

            is JSONArray -> {
                if (value.length() > 0) {
                    val first = value.opt(0)
                    builder.append("  ".repeat(depth + 1)).append("- [0]: ").append(typeLabel(first))
                    if (first is JSONObject) builder.append("（").append(first.length()).append(" 个字段）")
                    if (first is JSONArray) builder.append("（").append(first.length()).append(" 项）")
                    builder.append('\n')
                    appendStructure(builder, first, "$prefix[0]", depth + 1, maxDepth)
                }
            }
        }
    }

    private fun collectScripts(html: String): List<EmbeddedScript> {
        val result = mutableListOf<EmbeddedScript>()
        SCRIPT_BLOCK.findAll(html).forEachIndexed { index, match ->
            val attrs = match.groupValues[1]
            val content = match.groupValues[2]
            val id = SCRIPT_ID.find(attrs)?.groupValues?.getOrNull(1).orEmpty()
            val type = SCRIPT_TYPE.find(attrs)?.groupValues?.getOrNull(1).orEmpty()
            val src = SCRIPT_SRC.find(attrs)?.groupValues?.getOrNull(1).orEmpty()
            if (content.isNotBlank()) {
                result += EmbeddedScript(index, attrs, id, type, src, content)
            }
        }
        return result
    }

    private fun payloadHint(content: String): String {
        val trimmed = content.trimStart()
        val hints = mutableListOf<String>()
        if (trimmed.startsWith("%7B") || trimmed.startsWith("%5B") || trimmed.startsWith("%7b") || trimmed.startsWith("%5b")) {
            hints += "URL 编码 JSON"
        } else if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            hints += "JSON"
        }
        if (content.contains("__INIT_PROPS__")) hints += "含 __INIT_PROPS__"
        if (content.contains("__NEXT_DATA__")) hints += "含 __NEXT_DATA__"
        if (content.contains("RENDER_DATA")) hints += "含 RENDER_DATA"
        return hints.joinToString(" · ")
    }

    private fun decodeScriptPayload(content: String): String? {
        var text = content.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("%7B", true) || text.startsWith("%5B", true) || text.startsWith("%22", true)) {
            text = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)
        }
        if (text.startsWith("{") || text.startsWith("[")) return text
        val firstBrace = text.indexOfFirst { it == '{' || it == '[' }
        if (firstBrace < 0) return null
        val open = text[firstBrace]
        val close = if (open == '{') '}' else ']'
        val lastBrace = text.lastIndexOf(close)
        if (lastBrace <= firstBrace) return null
        return text.substring(firstBrace, lastBrace + 1)
    }

    private fun compactValue(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject, is JSONArray -> value.toString()
        is String -> if (value.length > MAX_SINGLE_ITEM_CHARS) value.take(MAX_SINGLE_ITEM_CHARS) + " …" else value
        else -> value.toString()
    }

    private fun typeLabel(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> "object"
        is JSONArray -> "array"
        is String -> "string"
        is Boolean -> "boolean"
        is Number -> "number"
        else -> value.javaClass.simpleName
    }

    private fun clip(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val cut = text.take(maxChars.coerceAtLeast(200))
        return "$cut\n…（输出已截断：完整内容约 ${text.length} 字符，仅显示前 ${cut.length} 字符；请用 key/offset/limit 缩小范围）"
    }

    private data class EmbeddedScript(
        val index: Int,
        val attrs: String,
        val id: String,
        val type: String,
        val src: String,
        val content: String,
    )
}