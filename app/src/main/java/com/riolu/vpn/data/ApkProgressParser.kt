package com.riolu.vpn.data

import com.riolu.vpn.core.agent.ToolProgressUpdate

/**
 * 解析 apk 安装输出里的下载/安装百分比。
 *
 * apk 的进度条会用回车覆盖同一行并夹带终端控制符，这里先清掉控制符，
 * 再取最新百分比并按阶段生成提示文案；重复百分比不重复通知界面。
 */
internal class ApkProgressParser {
    private val buffer = StringBuilder()
    private var lastPercent = -1
    private var lastStage = ""

    fun feed(chunk: String): ToolProgressUpdate? {
        if (chunk.isEmpty()) return null
        buffer.append(chunk)
        if (buffer.length > BUFFER_LIMIT) buffer.delete(0, buffer.length - BUFFER_LIMIT)
        val plain = stripControl(buffer.toString())
        val percent = PERCENT_PATTERN.findAll(plain)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .lastOrNull()
            ?.coerceIn(0, 100)
        val stage = detectStage(plain)
        if (percent != null && percent != lastPercent) {
            lastPercent = percent
            lastStage = stage
            return ToolProgressUpdate(percent = percent, text = stage)
        }
        if (percent == null && stage.isNotEmpty() && stage != lastStage) {
            lastStage = stage
            return ToolProgressUpdate(percent = null, text = stage)
        }
        return null
    }

    fun finish(success: Boolean): ToolProgressUpdate = if (success) {
        lastPercent = 100
        ToolProgressUpdate(percent = 100, text = "软件包安装完成")
    } else {
        ToolProgressUpdate(percent = lastPercent.takeIf { it >= 0 }, text = "软件包安装失败")
    }

    private fun stripControl(raw: String): String {
        val noAnsi = ANSI_PATTERN.replace(raw, "")
        return noAnsi.replace('\r', '\n')
    }

    private fun detectStage(text: String): String {
        val lower = text.lowercase()
        return when {
            lower.contains("installing") || text.contains("安装") && !lower.contains("download") -> "正在安装软件包"
            lower.contains("downloading") || lower.contains("fetching") ||
                lower.contains("fetch") && !lower.contains("ok:") -> "正在下载软件包"
            lower.contains("ok:") -> "正在完成安装"
            else -> "正在下载并安装软件包"
        }
    }

    companion object {
        private const val BUFFER_LIMIT = 4096
        private val ANSI_PATTERN = Regex("\\u001B\\[[0-9;?]*[ -/]*[@-~]")
        private val PERCENT_PATTERN = Regex("(\\d{1,3})\\s*%")
    }
}
