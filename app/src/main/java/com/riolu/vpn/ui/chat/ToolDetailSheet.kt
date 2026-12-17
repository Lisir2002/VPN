package com.riolu.vpn.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.core.model.ChatApproval
import com.riolu.vpn.core.model.ChatOp
import com.riolu.vpn.core.model.ChatOpKind
import com.riolu.vpn.core.model.ChatOpState
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.successColor
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

/**
 * 工具调用详情弹层。
 *
 * 展示工具名称、请求参数与完整响应；缺失的部分按调用状态给出明确说明，
 * 长内容在弹层内滚动，请求和响应都支持一键复制与长按选择。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolDetailSheet(
    op: ChatOp,
    onDismiss: () -> Unit,
) {
    val t = LocalTokens.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val request = remember(op.args) { buildRequestView(op.args) }
    val response = remember(op.output) { cleanTerminalText(op.output) }
    var copied by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(copied) {
        if (copied != null) {
            delay(1500L)
            copied = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = t.bgRaised,
        shape = RioluShape.sheet,
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = RioluSpace.xs),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(40.dp)
                        .height(4.dp)
                        .clip(RioluShape.pill)
                        .background(t.border),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = RioluSpace.md)
                .padding(bottom = RioluSpace.lg),
        ) {
            // 头部：工具图标、名称、类别与状态
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(t.bgFill),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = iconForKind(op.kind),
                        contentDescription = null,
                        tint = t.textPrimary,
                        modifier = Modifier.size(21.dp),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = op.name.ifBlank { op.kind.label },
                        style = RioluType.headline,
                        color = t.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitleLine(op),
                        style = RioluType.caption,
                        color = t.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusChip(op)
            }

            Spacer(modifier = Modifier.height(RioluSpace.md))

            // 下载安装类工具：单独一行展示实时进度条与百分比
            val showProgress = (op.state == ChatOpState.Running || op.state == ChatOpState.Generating) &&
                (op.progressPercent != null || op.progress.isNotBlank())
            if (showProgress) {
                DownloadProgressRow(op)
                Spacer(modifier = Modifier.height(RioluSpace.sm))
            }

            // 请求
            DetailSection(
                title = "请求",
                subtitle = request.summary,
                copyLabel = if (copied == "request") "已复制" else "复制",
                canCopy = request.copyText.isNotBlank(),
                onCopy = {
                    copyText(context, request.copyText)
                    copied = "request"
                },
            ) {
                if (request.rows.isEmpty() && request.raw.isBlank()) {
                    EmptyHint(
                        icon = RioluIcons.cube,
                        text = emptyRequestHint(op),
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        request.rows.forEach { row ->
                            DetailField(label = row.label, value = row.value)
                        }
                        if (request.raw.isNotBlank()) {
                            DetailCodeBlock(text = request.raw, color = t.textPrimary)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(RioluSpace.sm))

            // 响应
            DetailSection(
                title = "响应",
                subtitle = responseSummary(op, response),
                copyLabel = if (copied == "response") "已复制" else "复制",
                canCopy = response.isNotBlank(),
                onCopy = {
                    copyText(context, response)
                    copied = "response"
                },
            ) {
                if (response.isBlank()) {
                    EmptyHint(
                        icon = if (op.state == ChatOpState.Running || op.state == ChatOpState.Generating) {
                            RioluIcons.chevronRight
                        } else {
                            RioluIcons.cube
                        },
                        text = emptyResponseHint(op),
                        trailingSpinner = (op.state == ChatOpState.Running || op.state == ChatOpState.Generating) &&
                            op.approval != ChatApproval.Pending,
                    )
                } else {
                    DetailCodeBlock(
                        text = response,
                        color = if (op.state == ChatOpState.Failed) t.dangerColor else t.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadProgressRow(op: ChatOp) {
    val t = LocalTokens.current
    val percent = op.progressPercent?.coerceIn(0, 100)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(t.bgFill)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = op.progress.ifBlank { "正在下载安装包…" },
                style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                color = t.textPrimary,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (percent != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = percent.toString() + "%",
                    style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                    color = t.textPrimary,
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        if (percent != null) {
            LinearProgressIndicator(
                progress = { percent / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = t.textPrimary,
                trackColor = t.divider,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = t.textPrimary,
                trackColor = t.divider,
            )
        }
    }
}

@Composable
private fun DetailSection(
    title: String,
    subtitle: String,
    copyLabel: String,
    canCopy: Boolean,
    onCopy: () -> Unit,
    content: @Composable () -> Unit,
) {
    val t = LocalTokens.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                        color = t.textPrimary,
                    )
                    if (subtitle.isNotBlank()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = subtitle,
                            style = RioluType.caption,
                            color = t.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(t.bgFill)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = canCopy,
                        onClick = onCopy,
                    )
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = copyLabel,
                    style = RioluType.caption,
                    color = if (canCopy) t.textSecondary else t.textDisabled,
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun DetailField(label: String, value: String) {
    val t = LocalTokens.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = RioluType.caption,
            color = t.textTertiary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        DetailCodeBlock(text = value, color = t.textPrimary)
    }
}

@Composable
private fun DetailCodeBlock(text: String, color: Color) {
    val t = LocalTokens.current
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(t.bgFill)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        SelectionContainer {
            Text(
                text = text,
                style = RioluType.captionLarge.copy(
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 20.sp,
                ),
                color = color,
            )
        }
    }
}

@Composable
private fun EmptyHint(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    trailingSpinner: Boolean = false,
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(t.bgFill)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = t.textTertiary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            style = RioluType.captionLarge,
            color = t.textSecondary,
            modifier = Modifier.weight(1f),
        )
        if (trailingSpinner) {
            Spacer(modifier = Modifier.width(8.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                strokeWidth = 1.5.dp,
                color = t.textTertiary,
            )
        }
    }
}

@Composable
private fun StatusChip(op: ChatOp) {
    val t = LocalTokens.current
    val waiting = op.approval == ChatApproval.Pending
    val (text, color) = when {
        waiting -> "等待确认" to t.textSecondary
        op.state == ChatOpState.Done -> "已完成" to t.successColor
        op.state == ChatOpState.Generating -> opStatusText(op) to t.textSecondary
        op.state == ChatOpState.Running -> opStatusText(op) to t.textSecondary
        else -> "失败" to t.dangerColor
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(t.bgFill)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            waiting -> Icon(
                imageVector = RioluIcons.warning,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(12.dp),
            )

            op.state == ChatOpState.Done -> Icon(
                imageVector = RioluIcons.check,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(12.dp),
            )

            op.state == ChatOpState.Running || op.state == ChatOpState.Generating -> CircularProgressIndicator(
                modifier = Modifier.size(10.dp),
                strokeWidth = 1.5.dp,
                color = color,
            )

            else -> Icon(
                imageVector = RioluIcons.warning,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(12.dp),
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(text = text, style = RioluType.caption, color = color)
    }
}

private data class RequestRow(val label: String, val value: String)

private data class RequestView(
    val rows: List<RequestRow>,
    val raw: String,
    val copyText: String,
    val summary: String,
)

private fun buildRequestView(rawArgs: String): RequestView {
    val trimmed = rawArgs.trim()
    val copyText = prettyArguments(trimmed)
    if (trimmed.isEmpty() || trimmed == "{}") {
        return RequestView(emptyList(), "", "", "")
    }
    val json = runCatching { JSONObject(trimmed) }.getOrNull()
        ?: return RequestView(emptyList(), trimmed, copyText, "原始参数")
    if (json.length() == 0) return RequestView(emptyList(), "", "", "")

    val rows = mutableListOf<RequestRow>()
    val consumed = mutableSetOf<String>()

    fun takeText(key: String, label: String): String {
        if (!json.has(key)) return ""
        consumed += key
        val value = when (val raw = json.opt(key)) {
            null, JSONObject.NULL -> ""
            is JSONObject -> raw.toString(2)
            is JSONArray -> raw.toString(2)
            else -> raw.toString()
        }.trim()
        if (value.isNotEmpty()) rows += RequestRow(label, value)
        return value
    }

    takeText("command", "命令")
    takeText("path", "路径")
    val method = takeText("method", "请求方法")
    takeText("url", "请求地址")
    takeText("headers", "请求头")
    takeText("body", "请求体")
    takeText("content", "内容")

    json.keys().forEach { key ->
        if (key in consumed) return@forEach
        val value = when (val raw = json.opt(key)) {
            null, JSONObject.NULL -> ""
            is JSONObject -> raw.toString(2)
            is JSONArray -> raw.toString(2)
            else -> raw.toString()
        }
        if (value.isNotBlank()) rows += RequestRow(key, value)
    }

    val summary = when {
        method.isNotBlank() && json.has("url") -> method.uppercase() + " 请求"
        json.has("command") -> "Shell 命令"
        json.has("path") -> "文件操作"
        else -> rows.size.toString() + " 个参数"
    }
    return RequestView(rows = rows, raw = "", copyText = copyText, summary = summary)
}

private fun prettyArguments(raw: String): String {
    if (raw.isEmpty()) return ""
    val json = runCatching { JSONObject(raw) }.getOrNull()
    return if (json != null && json.length() > 0) json.toString(2) else raw
}

private fun subtitleLine(op: ChatOp): String {
    val parts = mutableListOf(op.kind.label)
    if (op.durationMs > 0L) parts += "耗时 " + formatOpDuration(op.durationMs)
    if (op.approval == ChatApproval.Denied) parts += "已拒绝"
    return parts.joinToString(" · ")
}

private fun formatOpDuration(ms: Long): String = when {
    ms < 1000L -> ms.toString() + " 毫秒"
    ms < 60_000L -> String.format("%.1f", ms / 1000.0) + " 秒"
    else -> {
        val minutes = ms / 60_000L
        val seconds = (ms % 60_000L) / 1000L
        minutes.toString() + " 分 " + seconds + " 秒"
    }
}

private fun responseSummary(op: ChatOp, cleaned: String): String {
    if (cleaned.isBlank()) return ""
    val lineCount = cleaned.lines().size
    val charCount = cleaned.length
    return lineCount.toString() + " 行 · " + charCount + " 字"
}

private fun emptyRequestHint(op: ChatOp): String = when {
    op.approval == ChatApproval.Pending -> "这次调用先要你确认，确认前还没有携带参数。"
    op.args.isBlank() -> "这次调用没有携带参数。"
    else -> "没有需要展示的请求内容。"
}

private fun emptyResponseHint(op: ChatOp): String = when {
    op.approval == ChatApproval.Pending -> "等待你确认后才开始执行。"
    op.approval == ChatApproval.Denied -> "你拒绝了这次调用，因此没有执行。"
    op.state == ChatOpState.Generating -> opGeneratingLabel(op) + "，完成后会显示在这里…"
    op.state == ChatOpState.Running -> opRunningLabel(op) + "，结果返回后会显示在这里…"
    op.state == ChatOpState.Failed -> "这次调用失败了，但没有返回具体错误信息。"
    else -> "工具已执行完成，没有返回任何内容。"
}

/** 去掉终端颜色控制符和不可见控制字符，避免响应里出现乱码转义序列 */
internal fun cleanTerminalText(raw: String): String {
    if (raw.isBlank()) return ""
    val noAnsi = ANSI_PATTERN.replace(raw, "")
    val noOsc = OSC_PATTERN.replace(noAnsi, "")
    return buildString(noOsc.length) {
        noOsc.forEach { ch ->
            when {
                ch == '\n' || ch == '\t' -> append(ch)
                ch == '\r' -> Unit
                ch.code < 0x20 -> Unit
                ch.code == 0x7F -> Unit
                else -> append(ch)
            }
        }
    }.trim()
}

private fun copyText(context: Context, text: String) {
    if (text.isBlank()) return
    runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("工具调用", text))
    }
}

private fun iconForKind(kind: ChatOpKind) = when (kind) {
    ChatOpKind.Tool -> RioluIcons.wrench
    ChatOpKind.Skill -> RioluIcons.spark
    ChatOpKind.Plugin -> RioluIcons.plug
}

private val ANSI_PATTERN = Regex("\\u001B\\[[0-9;?]*[ -/]*[@-~]")
private val OSC_PATTERN = Regex("\\u001B\\][^\\u0007\\u001B]*(?:\\u0007|\\u001B\\\\)")