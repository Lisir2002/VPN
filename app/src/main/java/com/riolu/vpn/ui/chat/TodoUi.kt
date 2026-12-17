package com.riolu.vpn.ui.chat

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.core.agent.TodoItem
import com.riolu.vpn.core.agent.TodoList
import com.riolu.vpn.core.agent.TodoProgress
import com.riolu.vpn.core.agent.TodoState
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.progressColor
import com.riolu.vpn.ui.theme.successColor

/**
 * 贴在输入框上方的任务清单状态条。
 *
 * 默认收起，只显示进度环、已完成数量与当前步骤；点击后展开完整清单，
 * 列表在固定高度内滚动，避免长时间任务把聊天区挤没。清单变化时尺寸平滑过渡。
 */
@Composable
internal fun TodoDock(
    state: TodoState,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val progress = remember(state.items) { TodoList.progress(state.items) }
    val active = remember(state.items) { state.items.firstOrNull { it.status == "in_progress" } }
    val headline = when {
        progress.allDone -> "全部完成"
        progress.allCancelled -> "任务已全部取消"
        active != null -> "正在做 · " + active.content
        progress.completed > 0 -> "剩余 " + (progress.total - progress.completed) + " 项待办"
        else -> "等待开始 · " + progress.total + " 项待办"
    }
    val headlineColor = when {
        progress.allDone -> t.successColor
        progress.allCancelled -> t.textTertiary
        else -> t.textPrimary
    }
    val animatedProgress by animateFloatAsState(progress.fraction, label = "todoDockProgress")
    val chevronRotation by animateFloatAsState(if (expanded) 180f else 0f, label = "todoDockChevron")
    val shape = RoundedCornerShape(20.dp)
    val listScroll = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .clip(shape)
            .background(t.bgSurface)
            .border(1.dp, t.border, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (expanded) "收起任务清单" else "展开任务清单",
                    onClick = onToggleExpanded,
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TodoProgressRing(progress = progress, modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "任务清单",
                        style = RioluType.caption,
                        color = t.textTertiary,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (progress.allDone) "已完成" else progress.completed.toString() + "/" + progress.total,
                        style = RioluType.caption.copy(fontWeight = FontWeight.Medium),
                        color = if (progress.allDone) t.successColor else t.textSecondary,
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = headline,
                    style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                    color = headlineColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = RioluIcons.chevronDown,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
            )
        }
        LinearProgressIndicator(
            progress = { animatedProgress },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .height(3.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = if (progress.allDone) t.successColor else t.progressColor,
            trackColor = t.bgFill,
        )
        if (expanded) {
            Spacer(modifier = Modifier.height(10.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(t.divider),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(listScroll)
                    .padding(horizontal = 6.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (state.explanation.isNotBlank()) {
                    Text(
                        text = state.explanation,
                        style = RioluType.caption,
                        color = t.textTertiary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
                state.items.forEach { item ->
                    TodoItemRow(
                        item = item,
                        background = if (item.status == "in_progress") t.bgFill else Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                    )
                }
            }
        }
    }
}

/** 工具详情里的完整任务清单卡片 */
@Composable
internal fun TodoChecklistCard(
    state: TodoState,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val progress = remember(state.items) { TodoList.progress(state.items) }
    val animatedProgress by animateFloatAsState(progress.fraction, label = "todoCardProgress")
    val shape = RoundedCornerShape(16.dp)
    val cardColor = t.bgFill

    if (state.items.isEmpty()) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(cardColor)
                .border(1.dp, t.border, shape)
                .padding(14.dp),
        ) {
            Text(
                text = "当前任务清单为空",
                style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                color = t.textSecondary,
            )
            if (state.explanation.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = state.explanation, style = RioluType.caption, color = t.textTertiary)
            }
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardColor)
            .border(1.dp, t.border, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TodoProgressRing(progress = progress, modifier = Modifier.size(28.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        progress.allDone -> "任务全部完成"
                        progress.allCancelled -> "任务已全部取消"
                        else -> "任务进度"
                    },
                    style = RioluType.bodyStrong,
                    color = if (progress.allDone) t.successColor else t.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                val countText = progress.completed.toString() + "/" + progress.total + " 已完成" +
                    if (progress.cancelled > 0) " · " + progress.cancelled + " 项已取消" else ""
                Text(
                    text = countText,
                    style = RioluType.caption,
                    color = t.textSecondary,
                    maxLines = 1,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = progress.percent.toString() + "%",
                style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                color = if (progress.allDone) t.successColor else t.textSecondary,
            )
        }
        LinearProgressIndicator(
            progress = { animatedProgress },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp),
            color = if (progress.allDone) t.successColor else t.progressColor,
            trackColor = t.border,
        )
        if (state.explanation.isNotBlank()) {
            Text(
                text = state.explanation,
                style = RioluType.caption,
                color = t.textTertiary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            state.items.forEach { item ->
                TodoItemRow(
                    item = item,
                    background = if (item.status == "in_progress") t.bgSurface else Color.Transparent,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** 任务详情内的请求摘要，替代整段 JSON */
@Composable
internal fun TodoRequestSummary(
    action: String,
    itemCount: Int,
    explanation: String,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(t.bgFill)
            .border(1.dp, t.border, shape)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = RioluIcons.layers,
            contentDescription = null,
            tint = t.textSecondary,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp),
        )
        Spacer(modifier = Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (action.equals("write", ignoreCase = true)) {
                    "整表写入 · " + itemCount + " 项任务"
                } else {
                    "读取当前任务清单"
                },
                style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                color = t.textPrimary,
            )
            if (explanation.isNotBlank()) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = explanation,
                    style = RioluType.caption,
                    color = t.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun TodoItemRow(
    item: TodoItem,
    background: Color,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val active = item.status == "in_progress"
    val cancelled = item.status == "cancelled"
    val completed = item.status == "completed"
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .semantics {
                contentDescription = todoStatusLabel(item.status) + "：" + item.content
            }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TodoStatusMark(status = item.status, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(9.dp))
        Text(
            text = item.content,
            style = if (active) {
                RioluType.captionLarge.copy(fontWeight = FontWeight.Medium)
            } else {
                RioluType.captionLarge
            },
            color = when {
                active -> t.textPrimary
                completed -> t.textSecondary
                cancelled -> t.textTertiary
                else -> t.textSecondary
            },
            textDecoration = if (cancelled) TextDecoration.LineThrough else null,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        when {
            active -> {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "进行中",
                    style = RioluType.caption,
                    color = t.progressColor,
                    maxLines = 1,
                )
            }

            cancelled -> {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "已取消",
                    style = RioluType.caption,
                    color = t.textTertiary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun TodoProgressRing(
    progress: TodoProgress,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val animated by animateFloatAsState(progress.fraction, label = "todoRingProgress")
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 2.dp.toPx()
            val inset = stroke / 2f
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = t.border,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            if (animated > 0f) {
                drawArc(
                    color = if (progress.allDone) t.successColor else t.progressColor,
                    startAngle = -90f,
                    sweepAngle = 360f * animated,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        when {
            progress.allDone -> Icon(
                imageVector = RioluIcons.check,
                contentDescription = null,
                tint = t.successColor,
                modifier = Modifier.size(12.dp),
            )

            progress.allCancelled -> Icon(
                imageVector = RioluIcons.minus,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier.size(11.dp),
            )

            progress.total > 0 -> Text(
                text = progress.completed.toString(),
                style = RioluType.caption.copy(fontSize = 9.sp, lineHeight = 10.sp, fontWeight = FontWeight.SemiBold),
                color = t.textSecondary,
            )
        }
    }
}

@Composable
internal fun TodoStatusMark(
    status: String,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    val t = LocalTokens.current
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        when (status) {
            "completed" -> {
                Box(
                    modifier = Modifier
                        .size(size)
                        .clip(CircleShape)
                        .background(t.successColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = RioluIcons.check,
                        contentDescription = null,
                        tint = t.successColor,
                        modifier = Modifier.size(size * 0.62f),
                    )
                }
            }

            "in_progress" -> CircularProgressIndicator(
                modifier = Modifier.size(size - 2.dp),
                strokeWidth = 2.dp,
                color = t.progressColor,
            )

            "cancelled" -> {
                Box(
                    modifier = Modifier
                        .size(size)
                        .clip(CircleShape)
                        .background(t.bgFill),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = RioluIcons.minus,
                        contentDescription = null,
                        tint = t.textTertiary,
                        modifier = Modifier.size(size * 0.52f),
                    )
                }
            }

            else -> Box(
                modifier = Modifier
                    .size(size - 2.dp)
                    .border(1.5.dp, t.textTertiary, CircleShape),
            )
        }
    }
}

internal fun todoStatusLabel(status: String): String = when (status) {
    "completed" -> "已完成"
    "in_progress" -> "进行中"
    "cancelled" -> "已取消"
    else -> "待办"
}
