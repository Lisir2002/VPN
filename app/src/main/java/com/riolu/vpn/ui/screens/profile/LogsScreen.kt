package com.riolu.vpn.ui.screens.profile

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riolu.vpn.log.LogEntry
import com.riolu.vpn.log.LogEntryParser
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.RioluEmptyState
import com.riolu.vpn.ui.components.RioluTopBar
import com.riolu.vpn.ui.components.rememberSearchState
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.warningColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 日志筛选：全部 / 信息 / 警告 / 错误，信息档同时包含调试日志 */
private enum class LogFilter(val label: String) {
    All("全部"),
    Info("信息"),
    Warn("警告"),
    Error("错误"),
}

/**
 * 运行日志：标题下方一行放刷新、复制、分享与清空，再下一行按级别筛选，条目可展开堆栈。
 * 操作都从顶栏挪出来，标题与副标题才不会被挤成两三个字。
 */
@Composable
internal fun LogsScreen(onBack: () -> Unit) {
    val t = LocalTokens.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val search = rememberSearchState()
    var snapshot by remember { mutableStateOf(RioluLogger.tailLines(LOG_PAGE_LIMIT)) }
    var filter by rememberSaveable { mutableStateOf(LogFilter.All) }
    var expanded by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var confirmClear by remember { mutableStateOf(false) }

    val entries = remember(snapshot) { LogEntryParser.parse(snapshot).reversed() }
    val counts = remember(entries) {
        mapOf(
            LogFilter.All to entries.size,
            LogFilter.Info to entries.count { it.level == "INFO" || it.level == "DEBUG" },
            LogFilter.Warn to entries.count { it.level == "WARN" },
            LogFilter.Error to entries.count { it.level == "ERROR" || it.level == "FATAL" },
        )
    }
    val visible = remember(entries, filter, search.query) {
        val keyword = search.query.trim()
        entries.filter { entry ->
            val levelOk = when (filter) {
                LogFilter.All -> true
                LogFilter.Info -> entry.level == "INFO" || entry.level == "DEBUG"
                LogFilter.Warn -> entry.level == "WARN"
                LogFilter.Error -> entry.level == "ERROR" || entry.level == "FATAL"
            }
            val queryOk = keyword.isEmpty() ||
                entry.message.contains(keyword, ignoreCase = true) ||
                entry.tag.contains(keyword, ignoreCase = true) ||
                entry.level.contains(keyword, ignoreCase = true)
            levelOk && queryOk
        }
    }
    val totalBytes = remember(snapshot) { RioluLogger.currentStore()?.totalBytes() ?: 0L }

    fun reload() {
        snapshot = RioluLogger.tailLines(LOG_PAGE_LIMIT)
        expanded = emptySet()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RioluTopBar(
            title = ProfilePage.Logs.title,
            subtitle = "${entries.size} 条 · ${formatBytes(totalBytes)}",
            onBack = onBack,
            help = LogsHelp,
            search = search,
            searchHint = "搜索日志内容或模块",
        )

        // 操作行：四枚等宽胶囊，刷新、复制、分享作用于当前筛选结果，清空另作弱化处理
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RioluSpace.sm),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LogAction(
                icon = RioluIcons.refresh,
                label = "刷新",
                onClick = { reload() },
                modifier = Modifier.weight(1f),
            )
            LogAction(
                icon = RioluIcons.copy,
                label = "复制",
                enabled = visible.isNotEmpty(),
                onClick = {
                    val text = visible.joinToString("\n") { entryText(it) }
                    clipboard.setText(AnnotatedString(text))
                    Toast.makeText(context, "已复制 ${visible.size} 条日志", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.weight(1f),
            )
            LogAction(
                icon = RioluIcons.share,
                label = "分享",
                enabled = visible.isNotEmpty(),
                onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "RioluVPN 运行日志")
                        putExtra(Intent.EXTRA_TEXT, visible.joinToString("\n") { entryText(it) })
                    }
                    runCatching { context.startActivity(Intent.createChooser(send, "分享日志")) }
                },
                modifier = Modifier.weight(1f),
            )
            LogAction(
                icon = RioluIcons.trash,
                label = "清空",
                enabled = entries.isNotEmpty(),
                danger = true,
                onClick = { confirmClear = true },
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RioluSpace.sm)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LogFilter.entries.forEach { item ->
                FilterChip(
                    label = "${item.label} ${counts[item] ?: 0}",
                    selected = filter == item,
                    onClick = { filter = item },
                )
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.xs))
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = RioluSpace.sm,
                end = RioluSpace.sm,
                bottom = LocalBarReserve.current + RioluSpace.lg,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (visible.isEmpty()) {
                item(key = "empty") {
                    RioluEmptyState(
                        title = if (entries.isEmpty()) "还没有日志" else "没有匹配的日志",
                        description = if (entries.isEmpty()) "使用过程中产生的运行记录会显示在这里" else "换个级别或关键词试试",
                    )
                }
            } else {
                itemsIndexed(visible, key = { index, _ -> index }) { index, entry ->
                    LogRow(
                        entry = entry,
                        expanded = index in expanded,
                        onToggle = {
                            expanded = if (index in expanded) expanded - index else expanded + index
                        },
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = t.bgSurface,
            titleContentColor = t.textPrimary,
            textContentColor = t.textSecondary,
            title = {
                Text(text = "清空运行日志", style = RioluType.headline, color = t.textPrimary)
            },
            text = {
                Text(
                    text = "会删除当前已保存的全部日志文件与崩溃快照，此操作不可撤销。",
                    style = RioluType.captionLarge,
                    color = t.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        RioluLogger.clearAll()
                        RioluLogger.i("Log", "日志已清空")
                        confirmClear = false
                        expanded = emptySet()
                        snapshot = emptyList()
                        scope.launch {
                            delay(160)
                            snapshot = RioluLogger.tailLines(LOG_PAGE_LIMIT)
                        }
                    },
                ) {
                    Text(text = "清空", color = t.dangerColor)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(text = "取消", color = t.textSecondary)
                }
            },
        )
    }
}

/**
 * 操作行里的胶囊按钮：图标加文字，等宽排列，尺寸比筛选胶囊小一档。
 * 「清空」传 danger 时去掉底色，只用危险色描出文字，与常规操作拉开距离。
 */
@Composable
private fun LogAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val t = LocalTokens.current
    val contentColor = when {
        !enabled -> t.textDisabled
        danger -> t.dangerColor
        else -> t.textSecondary
    }
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .clip(RoundedCornerShape(17.dp))
                .background(if (danger) Color.Transparent else t.bgFill)
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = RioluType.captionLarge,
                color = contentColor,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val t = LocalTokens.current
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) t.textPrimary else t.bgFill)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = RioluType.caption,
            color = if (selected) t.textInverse else t.textSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun LogRow(entry: LogEntry, expanded: Boolean, onToggle: () -> Unit) {
    val t = LocalTokens.current
    val color = when (entry.level) {
        "FATAL", "ERROR" -> t.dangerColor
        "WARN" -> t.warningColor
        "DEBUG", "RAW" -> t.textTertiary
        else -> t.textPrimary
    }
    val hasDetail = entry.detail.isNotEmpty()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(t.bgSurface)
            .clickable(enabled = hasDetail, onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (entry.shortTime.isNotEmpty()) {
                Text(
                    text = entry.shortTime,
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = entry.level,
                style = RioluType.caption,
                color = color,
            )
            if (entry.tag.isNotEmpty()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = entry.tag,
                    style = RioluType.caption,
                    color = t.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = entry.message,
            style = RioluType.captionLarge,
            color = if (entry.level == "DEBUG") t.textSecondary else color,
        )
        if (hasDetail && expanded) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = entry.detail.joinToString("\n"),
                style = RioluType.caption.copy(fontFamily = FontFamily.Monospace),
                color = t.textTertiary,
            )
        }
    }
}

private fun entryText(entry: LogEntry): String {
    val head = buildString {
        if (entry.time.isNotEmpty()) append(entry.time).append(' ')
        append(entry.level)
        if (entry.tag.isNotEmpty()) append(' ').append(entry.tag)
        append(' ').append(entry.message)
    }
    return if (entry.detail.isEmpty()) head else head + "\n" + entry.detail.joinToString("\n")
}

private const val LOG_PAGE_LIMIT = 800

private val LogsHelp = HelpContent(
    title = "运行日志",
    sections = listOf(
        HelpSection(
            heading = "记录范围",
            body = "启动、登录与游客模式、隧道连接与断开、节点切换与测速、订阅更新、内核/字体包/应用安装包与 Linux 环境的下载校验和解包、分流名单、权限变化与崩溃快照都会写入日志。",
        ),
        HelpSection(
            heading = "级别",
            body = "DEBUG 为调试细节，INFO 为关键流程，WARN 为可自愈的异常，ERROR 与 FATAL 为失败与崩溃。发布版保留 INFO 及以上日志，方便排查问题。",
        ),
        HelpSection(
            heading = "筛选与展开",
            body = "标题下方一行是刷新、复制、分享与清空，复制和分享只作用于当前筛选出来的条目；再下一行胶囊按级别筛选，右上角放大镜可按关键词或模块搜索，带堆栈或附加信息的条目点击即可展开。",
        ),
        HelpSection(
            heading = "保存与导出",
            body = "日志保存在应用内部目录 files/logs，无需存储权限。单个文件超过 2 MB 自动压缩归档，保留 7 天、总量不超过 20 MB。可复制、分享导出或一键清空。",
        ),
    ),
)
