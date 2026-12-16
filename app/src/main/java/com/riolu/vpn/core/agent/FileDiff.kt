package com.riolu.vpn.core.agent

/** 文件差异工具的结构化结果 */
sealed interface FileDiffResult {
    data class Diff(
        val text: String,
        val totalLines: Int,
        val added: Int,
        val removed: Int,
        val offset: Int,
        val shownLines: Int,
        val oldExists: Boolean,
        val newExists: Boolean,
    ) : FileDiffResult

    data object Same : FileDiffResult

    data class Failure(val message: String) : FileDiffResult
}

/**
 * 文件差异工具的容器命令构造与结果解析。
 *
 * 比较在容器内用 busybox diff 完成：支持当前文件与检查点快照、两个当前文件两种来源；
 * 结果先写到临时文件再按 offset / maxLines 截取，避免大文件把上下文一次撑爆。
 */
object FileDiff {

    const val ERROR_MARKER = "__RIOLU_DIFF_ERROR__"
    const val NONE_MARKER = "__RIOLU_DIFF_NONE__"
    const val META_MARKER = "__RIOLU_DIFF_META__"

    /** 与当前检查点快照比较，guestPath 是 /root 下的绝对路径 */
    fun checkpointCommand(
        guestPath: String,
        checkpointId: String,
        contextLines: Int,
        offset: Int,
        maxLines: Int,
    ): String {
        require(Checkpoints.validId(checkpointId)) { "非法检查点编号" }
        require(guestPath.startsWith(ContainerFiles.HOME + "/")) { "文件必须位于工作目录" }
        val rel = guestPath.removePrefix(ContainerFiles.HOME + "/")
        val archive = Checkpoints.ROOT + "/" + checkpointId + "/workspace.tar.gz"
        return buildString {
            appendLine("archive=${ContainerFiles.quote(archive)}")
            appendLine("newPath=${ContainerFiles.quote(guestPath)}")
            appendLine("[ -f \"\$archive\" ] || { echo '${ERROR_MARKER}检查点不存在或已损坏：$checkpointId'; exit 2; }")
            appendLine("if [ -e \"\$newPath\" ] && [ ! -f \"\$newPath\" ]; then echo '${ERROR_MARKER}只能比较普通文件：$rel'; exit 5; fi")
            appendDiffBody(
                oldExpression = "snapshot",
                relativeOld = rel,
                relativeNew = rel,
                archiveExpr = "\$archive",
                newPathExpr = "\$newPath",
                oldLabel = "a/$rel",
                newLabel = "b/$rel",
                contextLines = contextLines,
                offset = offset,
                maxLines = maxLines,
            )
        }
    }

    /** 比较两个当前工作目录文件 */
    fun twoFilesCommand(
        oldGuestPath: String,
        newGuestPath: String,
        contextLines: Int,
        offset: Int,
        maxLines: Int,
    ): String {
        require(oldGuestPath.startsWith(ContainerFiles.HOME + "/")) { "文件必须位于工作目录" }
        require(newGuestPath.startsWith(ContainerFiles.HOME + "/")) { "文件必须位于工作目录" }
        val oldRel = oldGuestPath.removePrefix(ContainerFiles.HOME + "/")
        val newRel = newGuestPath.removePrefix(ContainerFiles.HOME + "/")
        return buildString {
            appendLine("oldPath=${ContainerFiles.quote(oldGuestPath)}")
            appendLine("newPath=${ContainerFiles.quote(newGuestPath)}")
            appendLine("if [ -e \"\$oldPath\" ] && [ ! -f \"\$oldPath\" ]; then echo '${ERROR_MARKER}只能比较普通文件：$oldRel'; exit 5; fi")
            appendLine("if [ -e \"\$newPath\" ] && [ ! -f \"\$newPath\" ]; then echo '${ERROR_MARKER}只能比较普通文件：$newRel'; exit 5; fi")
            appendDiffBody(
                oldExpression = "workspace",
                relativeOld = oldRel,
                relativeNew = newRel,
                archiveExpr = "",
                newPathExpr = "\$newPath",
                oldLabel = "a/$oldRel",
                newLabel = "b/$newRel",
                contextLines = contextLines,
                offset = offset,
                maxLines = maxLines,
            )
        }
    }

    private fun StringBuilder.appendDiffBody(
        oldExpression: String,
        relativeOld: String,
        relativeNew: String,
        archiveExpr: String,
        newPathExpr: String,
        oldLabel: String,
        newLabel: String,
        contextLines: Int,
        offset: Int,
        maxLines: Int,
    ) {
        val relOldQuote = ContainerFiles.quote(relativeOld)
        val memberQuote = ContainerFiles.quote("./" + relativeOld)
        val tmpOld = "\$tmp/" + relativeOld
        appendLine("root=${ContainerFiles.quote(Checkpoints.ROOT)}")
        appendLine("mkdir -p \"\$root\" || exit 3")
        appendLine("tmp=\"\$root/.filediff-\$\$\"")
        appendLine("rm -rf \"\$tmp\"")
        appendLine("mkdir -p \"\$tmp\" || exit 3")
        appendLine("trap 'rm -rf \"\$tmp\"' EXIT")
        appendLine("old=/dev/null")
        appendLine("new=/dev/null")
        appendLine("oldExists=0")
        appendLine("newExists=0")
        if (oldExpression == "snapshot") {
            appendLine("oldRel=$relOldQuote")
            appendLine("member=$memberQuote")
            appendLine("if tar -tzf \"$archiveExpr\" 2>/dev/null | grep -qxF \"\$member\"; then")
            appendLine("  tar -xzf \"$archiveExpr\" -C \"\$tmp\" \"\$member\" 2>/dev/null || { echo '${ERROR_MARKER}解包检查点快照失败'; exit 4; }")
            appendLine("  old=\"$tmpOld\"")
            appendLine("  if [ ! -f \"\$old\" ]; then echo '${ERROR_MARKER}检查点里的该路径不是普通文件：$relativeOld'; exit 5; fi")
            appendLine("  oldExists=1")
            appendLine("fi")
        } else {
            appendLine("if [ -f \"\$oldPath\" ]; then old=\"\$oldPath\"; oldExists=1; fi")
        }
        appendLine("if [ -f \"$newPathExpr\" ]; then new=\"$newPathExpr\"; newExists=1; fi")
        appendLine("if [ \"\$oldExists\" = \"0\" ] && [ \"\$newExists\" = \"0\" ]; then echo '${ERROR_MARKER}文件在两个版本中都不存在：$relativeNew'; exit 6; fi")
        appendLine("diff -U $contextLines -L ${ContainerFiles.quote(oldLabel)} -L ${ContainerFiles.quote(newLabel)} \"\$old\" \"\$new\" > \"\$tmp/diff.out\" 2>\"\$tmp/diff.err\"")
        appendLine("rc=\$?")
        appendLine("if [ \$rc -gt 1 ]; then echo '${ERROR_MARKER}生成差异失败：'; cat \"\$tmp/diff.err\" 2>/dev/null; exit \$rc; fi")
        appendLine("if [ ! -s \"\$tmp/diff.out\" ]; then echo '$NONE_MARKER'; exit 0; fi")
        appendLine("total=\$(wc -l < \"\$tmp/diff.out\" | tr -d ' ')")
        appendLine("plus=\$(sed '1,2d' \"\$tmp/diff.out\" | grep -c '^+' 2>/dev/null)")
        appendLine("minus=\$(sed '1,2d' \"\$tmp/diff.out\" | grep -c '^-' 2>/dev/null)")
        appendLine("shown=0")
        appendLine("if [ \"$offset\" -lt \"\$total\" ]; then")
        appendLine("  start=\$(( $offset + 1 ))")
        appendLine("  end=\$(( $offset + $maxLines ))")
        appendLine("  [ \"\$end\" -le \"\$total\" ] || end=\$total")
        appendLine("  shown=\$(( end - $offset ))")
        appendLine("fi")
        appendLine("echo '$META_MARKER|'\"\$total\"'|'\"\$plus\"'|'\"\$minus\"'|$offset|'\"\$shown\"'|'\"\$oldExists\"'|'\"\$newExists\"")
        appendLine("if [ \"\$shown\" -gt 0 ]; then sed -n \"\${start},\${end}p\" \"\$tmp/diff.out\"; fi")
        append("exit 0")
    }

    fun parse(output: String): FileDiffResult {
        val lines = output.split('\n').map { it.trimEnd('\r') }
        val errorLine = lines.firstOrNull { it.startsWith(ERROR_MARKER) }
        if (errorLine != null) {
            val remainder = lines.dropWhile { !it.startsWith(ERROR_MARKER) }
                .joinToString("\n") { it.removePrefix(ERROR_MARKER) }
                .trim()
            return FileDiffResult.Failure(remainder.ifEmpty { "生成差异失败" })
        }
        if (lines.any { it == NONE_MARKER }) return FileDiffResult.Same
        val metaIndex = lines.indexOfFirst { it.startsWith(META_MARKER + "|") }
        if (metaIndex < 0) {
            return FileDiffResult.Failure("无法解析差异结果：" + output.trim().take(500))
        }
        val parts = lines[metaIndex].removePrefix(META_MARKER + "|").split('|')
        if (parts.size < 7) return FileDiffResult.Failure("差异统计信息不完整：" + lines[metaIndex])
        val total = parts[0].toIntOrNull() ?: return FileDiffResult.Failure("无法解析差异总行数")
        val added = parts[1].toIntOrNull() ?: 0
        val removed = parts[2].toIntOrNull() ?: 0
        val offset = parts[3].toIntOrNull() ?: 0
        val shown = parts[4].toIntOrNull() ?: 0
        val oldExists = parts[5] == "1"
        val newExists = parts[6] == "1"
        val text = lines.drop(metaIndex + 1)
            .dropLastWhile { it.isEmpty() || it.startsWith("…（输出过长") }
            .joinToString("\n")
        return FileDiffResult.Diff(
            text = text,
            totalLines = total,
            added = added,
            removed = removed,
            offset = offset,
            shownLines = shown,
            oldExists = oldExists,
            newExists = newExists,
        )
    }
}