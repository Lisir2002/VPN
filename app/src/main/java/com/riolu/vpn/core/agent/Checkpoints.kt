package com.riolu.vpn.core.agent

/** 检查点元信息 */
data class CheckpointInfo(
    val id: String,
    val created: String,
    val sizeBytes: Long,
    val note: String,
)

/**
 * 工作目录检查点的容器内命令构造。
 *
 * 快照用容器里的 tar 打包整个 /root（不含运行数据目录），
 * 恢复时先完整解包到临时目录，再替换工作目录内容，避免半途失败把原文件清空。
 * 检查点目录固定在 /root/.riolu-checkpoints 下，随工作目录持久保留。
 */
object Checkpoints {

    const val ROOT = "/root/.riolu-checkpoints"
    const val MAX_KEEP = 20
    const val OK_MARKER = "__RIOLU_CHECKPOINT_OK__"
    const val EXISTS_MARKER = "__RIOLU_CHECKPOINT_EXISTS__"
    const val EMPTY_MARKER = "__RIOLU_CHECKPOINT_EMPTY__"
    const val MISSING_MARKER = "__RIOLU_CHECKPOINT_MISSING__"
    const val BROKEN_MARKER = "__RIOLU_CHECKPOINT_BROKEN__"
    const val NO_DIFF_MARKER = "__RIOLU_NO_DIFF__"
    const val RESTORE_OK_MARKER = "__RIOLU_RESTORE_OK__"

    private val idRegex = Regex("^cp-[0-9]{8}-[0-9]{6}(?:-[0-9]{1,2})?$")

    /** 运行数据目录：不进入快照，恢复时也保留 */
    private val runtimeDirs = listOf(".riolu-checkpoints", ".riolu", ".cache")

    fun validId(id: String): Boolean = idRegex.matches(id)

    fun sanitizeNote(raw: String): String = raw
        .replace('\r', ' ')
        .replace('\n', ' ')
        .replace('\t', ' ')
        .replace('|', '/')
        .trim()
        .take(120)

    fun createCommand(id: String, note: String, created: String): String {
        require(validId(id)) { "非法检查点编号" }
        val dir = "$ROOT/$id"
        val info = ContainerFiles.quote(
            "note=" + sanitizeNote(note) + "\ncreated=" + created.replace('\n', ' ').replace('\r', ' ') + "\n",
        )
        val excludeList = runtimeDirs.joinToString(" ") { ContainerFiles.quote(it) }
        return buildString {
            appendLine("root=${ContainerFiles.quote(ROOT)}")
            appendLine("dir=${ContainerFiles.quote(dir)}")
            appendLine("mkdir -p \"\$root\" || exit 2")
            appendLine("mkdir \"\$dir\" 2>/dev/null || { echo '$EXISTS_MARKER'; exit 3; }")
            appendLine("printf '%s' $info > \"\$dir/info.txt\" || exit 4")
            appendLine("printf '%s\\n' $excludeList > \"\$dir/exclude.txt\" || exit 5")
            appendLine("cd /root || exit 6")
            appendLine("tar -czf \"\$dir/workspace.tar.gz\" -X \"\$dir/exclude.txt\" . 2>\"\$dir/tar.err\"")
            appendLine("rc=\$?")
            appendLine("if [ \$rc -ne 0 ]; then cat \"\$dir/tar.err\" 2>/dev/null; rm -rf \"\$dir\"; exit \$rc; fi")
            appendLine("rm -f \"\$dir/tar.err\"")
            appendLine("size=\$(wc -c < \"\$dir/workspace.tar.gz\" | tr -d ' ')")
            appendLine("echo '$OK_MARKER $id' \$size")
            appendLine("count=0")
            appendLine("for old in \$(ls -1dt \"\$root\"/cp-* 2>/dev/null); do")
            appendLine("  count=\$((count + 1))")
            appendLine("  if [ \$count -gt $MAX_KEEP ]; then rm -rf \"\$old\" 2>/dev/null; fi")
            appendLine("done")
            append("exit 0")
        }
    }

    fun listCommand(): String = buildString {
        appendLine("root=${ContainerFiles.quote(ROOT)}")
        appendLine("[ -d \"\$root\" ] || { echo '$EMPTY_MARKER'; exit 0; }")
        appendLine("found=0")
        appendLine("for d in \"\$root\"/cp-*; do")
        appendLine("  [ -d \"\$d\" ] || continue")
        appendLine("  [ -f \"\$d/workspace.tar.gz\" ] || continue")
        appendLine("  id=\${d##*/}")
        appendLine("  size=\$(wc -c < \"\$d/workspace.tar.gz\" 2>/dev/null | tr -d ' ')")
        appendLine("  created=\$(sed -n 's/^created=//p' \"\$d/info.txt\" 2>/dev/null | head -n 1)")
        appendLine("  note=\$(sed -n 's/^note=//p' \"\$d/info.txt\" 2>/dev/null | head -n 1)")
        appendLine("  printf '%s|%s|%s|%s\\n' \"\$id\" \"\$created\" \"\$size\" \"\$note\"")
        appendLine("  found=1")
        appendLine("done")
        append("[ \"\$found\" = \"1\" ] || echo '$EMPTY_MARKER'\n")
        append("exit 0")
    }

    fun diffCommand(id: String): String {
        require(validId(id)) { "非法检查点编号" }
        val dir = "$ROOT/$id"
        val tmp = "$ROOT/.diff-$id-\$\$"
        return buildString {
            appendLine("root=${ContainerFiles.quote(ROOT)}")
            appendLine("dir=${ContainerFiles.quote(dir)}")
            appendLine("tmp=\"$tmp\"")
            appendLine("[ -f \"\$dir/workspace.tar.gz\" ] || { echo '$MISSING_MARKER'; exit 2; }")
            appendLine("rm -rf \"\$tmp\"")
            appendLine("mkdir -p \"\$tmp\" || exit 3")
            appendLine("trap 'rm -rf \"\$tmp\"' EXIT")
            appendLine("tar -xzf \"\$dir/workspace.tar.gz\" -C \"\$tmp\" || { echo '$BROKEN_MARKER'; exit 4; }")
            appendLine("diff -rq \"\$tmp\" /root 2>&1 | grep -v -E 'Only in /root: \\.(riolu-checkpoints|riolu|cache)\$' | sed \"s#\$tmp#快照#g\"")
            appendLine("exit 0")
        }
    }

    fun restoreCommand(id: String): String {
        require(validId(id)) { "非法检查点编号" }
        val dir = "$ROOT/$id"
        val tmp = "$ROOT/.restore-$id-\$\$"
        return buildString {
            appendLine("root=${ContainerFiles.quote(ROOT)}")
            appendLine("dir=${ContainerFiles.quote(dir)}")
            appendLine("tmp=\"$tmp\"")
            appendLine("[ -f \"\$dir/workspace.tar.gz\" ] || { echo '$MISSING_MARKER'; exit 2; }")
            appendLine("rm -rf \"\$tmp\"")
            appendLine("mkdir -p \"\$tmp\" || exit 3")
            appendLine("trap 'rm -rf \"\$tmp\"' EXIT")
            appendLine("tar -xzf \"\$dir/workspace.tar.gz\" -C \"\$tmp\" || { echo '$BROKEN_MARKER'; exit 4; }")
            appendLine("find /root -mindepth 1 -maxdepth 1 ! -name '.riolu-checkpoints' ! -name '.riolu' ! -name '.cache' -exec rm -rf {} + || exit 5")
            appendLine("for f in \"\$tmp\"/* \"\$tmp\"/.[!.]* \"\$tmp\"/..?*; do")
            appendLine("  [ -e \"\$f\" ] || [ -L \"\$f\" ] || continue")
            appendLine("  mv \"\$f\" /root/ || exit 6")
            appendLine("done")
            append("echo '$RESTORE_OK_MARKER'\n")
            append("exit 0")
        }
    }

    fun parseList(output: String): List<CheckpointInfo> {
        val result = mutableListOf<CheckpointInfo>()
        output.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line == EMPTY_MARKER) return@forEach
            val parts = line.split('|', limit = 4)
            if (parts.size < 3) return@forEach
            val id = parts[0].trim()
            if (!validId(id)) return@forEach
            val created = parts[1].trim()
            val size = parts[2].trim().toLongOrNull() ?: 0L
            val note = parts.getOrElse(3) { "" }.trim()
            result += CheckpointInfo(id = id, created = created, sizeBytes = size, note = note)
        }
        return result.sortedByDescending { it.id }
    }
}