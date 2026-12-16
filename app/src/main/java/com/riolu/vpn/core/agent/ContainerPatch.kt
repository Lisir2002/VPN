package com.riolu.vpn.core.agent

/** 解析后的文件补丁操作 */
sealed class FilePatchOp {
    abstract val rawPath: String
    data class Add(override val rawPath: String, val content: String) : FilePatchOp()
    data class Delete(override val rawPath: String) : FilePatchOp()
    data class Update(
        override val rawPath: String,
        val moveTo: String?,
        val hunks: List<FilePatchHunk>,
    ) : FilePatchOp()
}

/** 一段修改：可选 @@ 锚点与以空格、-、+ 开头的变更行 */
data class FilePatchHunk(
    val anchor: String?,
    val changes: List<FilePatchChange>,
)

data class FilePatchChange(val op: Char, val text: String)

data class FilePatchParseResult(val ops: List<FilePatchOp> = emptyList(), val error: String? = null)
data class FilePatchApplyResult(val content: String? = null, val error: String? = null)

/**
 * 解析并应用 OpenAI Codex 风格的 apply_patch 文本补丁。
 *
 * 支持 *** Add File、*** Delete File、*** Update File、*** Move to 与多个 @@ 修改块；
 * 修改块按上下文行精确匹配，校验全部通过后再写入容器，避免半途失败留下半截修改。
 */
object ContainerPatch {

    fun parse(text: String): FilePatchParseResult {
        if (text.isBlank()) return FilePatchParseResult(error = "补丁内容不能为空")
        val lines = text.replace("\r\n", "\n").split('\n')
        var start = 0
        while (start < lines.size && lines[start].isBlank()) start++
        if (start >= lines.size || lines[start].trim() != "*** Begin Patch") {
            return FilePatchParseResult(error = "补丁必须以 *** Begin Patch 开头")
        }
        var end = lines.size - 1
        while (end > start && lines[end].isBlank()) end--
        if (end <= start || lines[end].trim() != "*** End Patch") {
            return FilePatchParseResult(error = "补丁必须以 *** End Patch 结尾")
        }
        val ops = mutableListOf<FilePatchOp>()
        var index = start + 1
        while (index < end) {
            val line = lines[index]
            if (line.isBlank()) {
                index++
                continue
            }
            when {
                line.startsWith("*** Add File: ") -> {
                    val path = line.removePrefix("*** Add File: ").trim()
                    if (path.isEmpty()) return FilePatchParseResult(error = "Add File 缺少路径")
                    val content = mutableListOf<String>()
                    index++
                    while (index < end && !isHeader(lines[index])) {
                        val body = lines[index]
                        if (body.isNotEmpty() && body[0] != '+') {
                            return FilePatchParseResult(error = "Add File 的内容行必须以 + 开头：$path")
                        }
                        content += if (body.isEmpty()) "" else body.substring(1)
                        index++
                    }
                    ops += FilePatchOp.Add(path, linesToContent(content))
                }
                line.startsWith("*** Delete File: ") -> {
                    val path = line.removePrefix("*** Delete File: ").trim()
                    if (path.isEmpty()) return FilePatchParseResult(error = "Delete File 缺少路径")
                    ops += FilePatchOp.Delete(path)
                    index++
                }
                line.startsWith("*** Update File: ") -> {
                    val path = line.removePrefix("*** Update File: ").trim()
                    if (path.isEmpty()) return FilePatchParseResult(error = "Update File 缺少路径")
                    index++
                    var moveTo: String? = null
                    if (index < end && lines[index].startsWith("*** Move to: ")) {
                        moveTo = lines[index].removePrefix("*** Move to: ").trim().ifEmpty { null }
                        index++
                    }
                    val hunks = mutableListOf<FilePatchHunk>()
                    var currentAnchor: String? = null
                    var currentChanges = mutableListOf<FilePatchChange>()
                    var inHunk = false
                    fun flushHunk() {
                        if (inHunk || currentChanges.isNotEmpty()) {
                            hunks += FilePatchHunk(currentAnchor, currentChanges)
                        }
                        currentAnchor = null
                        currentChanges = mutableListOf()
                        inHunk = false
                    }
                    while (index < end && !isHeader(lines[index])) {
                        val hunkLine = lines[index]
                        when {
                            hunkLine.startsWith("@@") -> {
                                flushHunk()
                                inHunk = true
                                currentAnchor = hunkLine.removePrefix("@@").trim().ifEmpty { null }
                            }
                            hunkLine == "*** End of File" -> Unit
                            hunkLine.startsWith("+") || hunkLine.startsWith("-") || hunkLine.startsWith(" ") -> {
                                inHunk = true
                                currentChanges += FilePatchChange(hunkLine[0], hunkLine.substring(1))
                            }
                            hunkLine.isEmpty() -> {
                                inHunk = true
                                currentChanges += FilePatchChange(' ', "")
                            }
                            else -> return FilePatchParseResult(
                                error = "Update File 的修改行格式不正确：$path -> $hunkLine",
                            )
                        }
                        index++
                    }
                    flushHunk()
                    if (hunks.isEmpty() && moveTo == null) {
                        return FilePatchParseResult(error = "Update File 没有任何修改或移动目标：$path")
                    }
                    ops += FilePatchOp.Update(path, moveTo, hunks)
                }
                line.startsWith("*** ") -> return FilePatchParseResult(error = "无法识别的补丁操作：$line")
                else -> return FilePatchParseResult(error = "补丁操作前出现多余内容：$line")
            }
        }
        if (ops.isEmpty()) return FilePatchParseResult(error = "补丁里没有文件操作")
        return FilePatchParseResult(ops)
    }

    /** 把若干修改块应用到已有文本，所有块按顺序校验并替换 */
    fun applyUpdate(content: String, update: FilePatchOp.Update): FilePatchApplyResult {
        val hadTrailingNewline = content.endsWith("\n")
        val body = if (hadTrailingNewline) content.dropLast(1) else content
        val lines = if (content.isEmpty()) mutableListOf() else body.split('\n').toMutableList()
        var cursor = 0
        for ((hunkIndex, hunk) in update.hunks.withIndex()) {
            val oldLines = hunk.changes.filter { it.op != '+' }.map { it.text }
            val newLines = hunk.changes.filter { it.op != '-' }.map { it.text }
            var searchFrom = cursor
            val anchor = hunk.anchor?.trim().orEmpty()
            if (anchor.isNotEmpty()) {
                val anchorIndex = lines.indexOfFirst { it.contains(anchor) }
                if (anchorIndex < 0) {
                    return FilePatchApplyResult(error = "第 ${hunkIndex + 1} 个修改块找不到锚点：$anchor")
                }
                searchFrom = anchorIndex
            }
            if (oldLines.isEmpty()) {
                val insertAt = if (anchor.isNotEmpty()) searchFrom + 1 else lines.size
                lines.addAll(insertAt.coerceIn(0, lines.size), newLines)
                cursor = insertAt + newLines.size
                continue
            }
            val position = findBlock(lines, oldLines, searchFrom)
                ?: findUniqueBlock(lines, oldLines)
                ?: return FilePatchApplyResult(
                    error = "第 ${hunkIndex + 1} 个修改块无法匹配文件内容，请先用 read_file 确认原文",
                )
            lines.subList(position, position + oldLines.size).clear()
            lines.addAll(position, newLines)
            cursor = position + newLines.size
        }
        val result = lines.joinToString("\n")
        val finalContent = if (hadTrailingNewline && result.isNotEmpty()) result + "\n" else result
        return FilePatchApplyResult(content = finalContent)
    }

    fun linesToContent(lines: List<String>): String =
        if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n"

    private fun findBlock(lines: List<String>, target: List<String>, from: Int): Int? {
        if (target.isEmpty()) return null
        var index = from.coerceAtLeast(0)
        while (index + target.size <= lines.size) {
            if (blockMatches(lines, target, index)) return index
            index++
        }
        return null
    }

    /** 游标之前只允许唯一匹配，避免多块修改时顺序错乱却误改别处 */
    private fun findUniqueBlock(lines: List<String>, target: List<String>): Int? {
        var found = -1
        var count = 0
        var index = 0
        while (index + target.size <= lines.size) {
            if (blockMatches(lines, target, index)) {
                count++
                found = index
                if (count > 1) return null
                index += target.size
            } else {
                index++
            }
        }
        return if (count == 1) found else null
    }

    private fun blockMatches(lines: List<String>, target: List<String>, start: Int): Boolean {
        for (offset in target.indices) {
            if (lines[start + offset] != target[offset]) return false
        }
        return true
    }

    private fun isHeader(line: String): Boolean =
        line.startsWith("*** Add File: ") ||
            line.startsWith("*** Delete File: ") ||
            line.startsWith("*** Update File: ") ||
            line.startsWith("*** Move to: ") ||
            line == "*** End Patch"
}
