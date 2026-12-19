package com.riolu.vpn.ui.chat

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riolu.vpn.core.model.ChatBlock
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatApproval
import com.riolu.vpn.core.model.ChatOp
import com.riolu.vpn.core.model.ChatOpKind
import com.riolu.vpn.core.model.ChatOpState
import com.riolu.vpn.core.model.ChatReplyKind
import com.riolu.vpn.core.model.ReplyActionsPolicy
import com.riolu.vpn.core.model.ReplyPlainText
import com.riolu.vpn.core.model.ChatThinking
import com.riolu.vpn.core.agent.TodoList
import com.riolu.vpn.core.agent.TodoResolver
import com.riolu.vpn.core.agent.TodoState
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.cardFill
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.progressColor
import com.riolu.vpn.ui.theme.successColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

/**
 * 助手一轮回答的时间线（风格 D）。
 *
 * 左侧竖轨串起节点：成对单元（思考 + 对应回复）与操作子组。
 * 正式回复存在时，前面的过程收进一行「执行过程」外层折叠；点开后仍是原来的顺序，
 * 每个思考与操作子组可以单独来回开合。手动开合状态记在 [toggles] 里，
 * 默认状态由节点自身推导，因此新阶段开始时的自动折叠不会覆盖用户手动展开的组。
 */
@Composable
internal fun AssistantTimeline(
    message: ChatMessage,
    streaming: Boolean,
    toggles: SnapshotStateMap<String, Boolean>,
    onDecision: (Boolean, Boolean) -> Unit = { _, _ -> },
    onOpenOp: (ChatOp) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val blocks = message.blocks
    val lastSegment = blocks.lastOrNull() as? ChatBlock.Segment
    val finalSegment = lastSegment?.takeIf { it.reply == null || it.reply.kind == ChatReplyKind.Final }
    val processBlocks = if (finalSegment != null) blocks.dropLast(1) else blocks
    val numbering = remember(message.id, message.blocks) {
        val map = mutableMapOf<String, Int>()
        var count = 0
        message.blocks.forEach { block ->
            if (block is ChatBlock.Segment && block.reply?.kind == ChatReplyKind.Intermediate) {
                count++
                map[block.id] = count
            }
        }
        map
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (processBlocks.isNotEmpty()) {
            if (finalSegment != null) {
                TimelineRow(icon = RioluIcons.layers, isLast = false) {
                    ProcessGroup(
                        blocks = processBlocks,
                        processMs = message.processMs,
                        numbering = numbering,
                        defaultExpanded = finalSegment.reply == null,
                        toggles = toggles,
                        onDecision = onDecision,
                        onOpenOp = onOpenOp,
                    )
                }
            } else {
                processBlocks.forEachIndexed { index, block ->
                    val isLast = index == processBlocks.lastIndex && !message.stopped
                    when (block) {
                        is ChatBlock.Segment -> TimelineRow(icon = RioluIcons.bulb, isLast = isLast) {
                            SegmentCard(
                                segment = block,
                                label = numbering[block.id]?.let { number -> "中间回复 " + number },
                                toggles = toggles,
                                nested = false,
                            )
                        }

                        is ChatBlock.Operations -> TimelineRow(icon = RioluIcons.layers, isLast = isLast) {
                            OpsCard(ops = block, toggles = toggles, nested = false, onDecision = onDecision, onOpenOp = onOpenOp)
                        }
                    }
                }
                if (message.stopped) {
                    Text(
                        text = "已停止生成",
                        style = RioluType.caption,
                        color = LocalTokens.current.textTertiary,
                        modifier = Modifier.padding(start = 36.dp, top = 2.dp, bottom = 12.dp),
                    )
                }
            }
        }
        if (finalSegment != null) {
            TimelineRow(icon = RioluIcons.cube, isLast = true) {
                FinalSegment(
                    segment = finalSegment,
                    streaming = streaming,
                    stopped = message.stopped,
                    toggles = toggles,
                )
            }
        }
    }
}

/** 时间线的一行：左侧圆形节点，右侧内容；非最后一行在竖轨上继续向下连 */
@Composable
private fun TimelineRow(
    icon: ImageVector,
    isLast: Boolean,
    content: @Composable () -> Unit,
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                val x = 18.dp.toPx()
                val endY = if (isLast) 30.dp.toPx() else size.height
                drawLine(
                    color = t.bgFill,
                    start = Offset(x, 0f),
                    end = Offset(x, endY),
                    strokeWidth = 1.5.dp.toPx(),
                )
            },
    ) {
        Box(modifier = Modifier.width(36.dp)) {
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(t.bgSurface),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = t.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 0.dp else 12.dp),
        ) {
            content()
        }
    }
}

/**
 * 外层「执行过程」折叠：收起时是一行摘要；展开后标题行仍可点收起，
 * 底部再加一行「收起执行过程」，过程很长时不用滚回顶部。
 */
@Composable
private fun ProcessGroup(
    blocks: List<ChatBlock>,
    processMs: Long,
    numbering: Map<String, Int>,
    defaultExpanded: Boolean,
    toggles: SnapshotStateMap<String, Boolean>,
    onDecision: (Boolean, Boolean) -> Unit,
    onOpenOp: (ChatOp) -> Unit,
) {
    val t = LocalTokens.current
    val key = "process_" + blockId(blocks.first())
    val expanded = toggles[key] ?: defaultExpanded
    val summary = remember(blocks, processMs) { summarizeProcess(blocks, processMs) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(t.bgSurface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { toggles[key] = !expanded }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (expanded) "执行过程 · 已展开" else "执行过程",
                    style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                    color = t.textPrimary,
                )
                if (summary.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = summary,
                        style = RioluType.caption,
                        color = t.textTertiary,
                    )
                }
            }
            if (expanded) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(t.bgFill)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = "收起", style = RioluType.caption, color = t.textSecondary)
                    Spacer(modifier = Modifier.width(3.dp))
                    Icon(
                        imageVector = RioluIcons.chevronDown,
                        contentDescription = null,
                        tint = t.textSecondary,
                        modifier = Modifier.size(13.dp),
                    )
                }
            } else {
                Icon(
                    imageVector = RioluIcons.chevronRight,
                    contentDescription = null,
                    tint = t.textTertiary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                blocks.forEach { block ->
                    when (block) {
                        is ChatBlock.Segment -> SegmentCard(
                            segment = block,
                            label = numbering[block.id]?.let { number -> "中间回复 " + number },
                            toggles = toggles,
                            nested = true,
                        )

                        is ChatBlock.Operations -> OpsCard(ops = block, toggles = toggles, nested = true, onDecision = onDecision, onOpenOp = onOpenOp)
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(t.divider),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { toggles[key] = false }
                    .padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = RioluIcons.chevronDown,
                    contentDescription = null,
                    tint = t.textTertiary,
                    modifier = Modifier
                        .size(14.dp)
                        .graphicsLayer { rotationZ = 180f },
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(text = "收起执行过程", style = RioluType.caption, color = t.textSecondary)
            }
        }
    }
}

/**
 * 成对单元卡：同一轮的思考与它对应的中间回复绑在一起，思考可以单独开合。
 */
@Composable
private fun SegmentCard(
    segment: ChatBlock.Segment,
    label: String?,
    toggles: SnapshotStateMap<String, Boolean>,
    nested: Boolean,
) {
    val t = LocalTokens.current
    val background = if (nested) t.bgBase else t.bgSurface
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .padding(start = 10.dp, end = 12.dp, top = 4.dp, bottom = 10.dp),
    ) {
        segment.thinking?.let { thinking ->
            if (thinking.text.isNotBlank()) {
                ThinkingBlock(
                    stateKey = "think_" + segment.id,
                    thinking = thinking,
                    streaming = false,
                    defaultExpanded = false,
                    toggles = toggles,
                )
            }
        }
        val reply = segment.reply
        if (reply != null && reply.text.isNotEmpty()) {
            if (label != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(t.textTertiary),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = label, style = RioluType.caption, color = t.textTertiary)
                }
                Spacer(modifier = Modifier.height(3.dp))
            }
            SelectionContainer {
                MarkdownText(
                    markdown = reply.text,
                    baseStyle = RioluType.body,
                    color = t.textPrimary,
                )
            }
        }
    }
}

/**
 * 思考块：标题行显示用时或流式转圈，点一下展开 / 收起。
 * 展开后最多显示 7 行，超出可上下滑动：流式输出时自动跟随到底部，
 * 用户上滑打断后 5 秒没有操作就恢复跟随。
 */
@Composable
private fun ThinkingBlock(
    stateKey: String,
    thinking: ChatThinking,
    streaming: Boolean,
    defaultExpanded: Boolean,
    toggles: SnapshotStateMap<String, Boolean>,
) {
    val t = LocalTokens.current
    val expanded = toggles[stateKey] ?: defaultExpanded
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 标题行只留够点按的高度，展开后的气泡才能紧贴标题，不留一大段空白
                .heightIn(min = 36.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { toggles[stateKey] = !expanded }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = RioluIcons.bulb,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = "思考过程", style = RioluType.captionLarge, color = t.textSecondary)
            if (streaming) {
                Spacer(modifier = Modifier.width(6.dp))
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.5.dp,
                    color = t.textTertiary,
                )
            } else if (thinking.durationMs > 0L) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "· 用时 " + formatDuration(thinking.durationMs),
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Icon(
                imageVector = RioluIcons.chevronRight,
                contentDescription = if (expanded) "收起思考" else "展开思考",
                tint = t.textTertiary,
                modifier = Modifier
                    .size(15.dp)
                    .graphicsLayer { rotationZ = if (expanded) 90f else 0f },
            )
        }
        if (expanded) {
            if (thinking.text.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                ThinkingContent(text = thinking.text, streaming = streaming)
            } else if (streaming) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "正在思考…",
                    style = thinkingTextStyle(),
                    color = thinkingTextColor(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(t.bgFill.copy(alpha = 0.6f))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** 思考文字的排版：比正文小两号，颜色取次要色再淡一点，和正式回复区分开 */
@Composable
private fun thinkingTextStyle(): TextStyle {
    val base = RioluType.body
    return base.copy(fontSize = base.fontSize * 0.80f, lineHeight = base.lineHeight * 0.80f)
}

/** 思考文字的颜色：介于次要文字与辅助文字之间，读起来不抢正文 */
@Composable
private fun thinkingTextColor(): Color =
    lerp(LocalTokens.current.textSecondary, LocalTokens.current.textTertiary, 0.7f)

/** 思考正文：高度最多 7 行，可滚动；流式时自动跟随底部，上滑后 5 秒无操作恢复跟随 */
@Composable
private fun ThinkingContent(text: String, streaming: Boolean) {
    val t = LocalTokens.current
    val density = LocalDensity.current
    val style = thinkingTextStyle()
    val maxHeight = with(density) { style.lineHeight.toDp() } * 7
    val scroll = rememberScrollState()
    var follow by remember { mutableStateOf(streaming) }
    val lastTouch = remember { longArrayOf(0L) }

    LaunchedEffect(streaming) {
        if (streaming) follow = true
    }
    LaunchedEffect(follow) {
        if (follow) {
            snapshotFlow { scroll.maxValue }.collect { max ->
                scroll.scrollTo(max)
            }
        }
    }
    LaunchedEffect(streaming) {
        if (!streaming) return@LaunchedEffect
        while (isActive) {
            delay(250L)
            if (!follow && SystemClock.uptimeMillis() - lastTouch[0] >= 5_000L) {
                follow = true
            }
        }
    }

    val observeTouch = Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press || event.type == PointerEventType.Move) {
                    follow = false
                    lastTouch[0] = SystemClock.uptimeMillis()
                }
            }
        }
    }

    // 思考正文单独一层很淡的底，和正式回复在视觉上分开又不抢版面
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(t.bgFill.copy(alpha = 0.6f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .then(observeTouch)
                .verticalScroll(scroll),
        ) {
            MarkdownText(
                markdown = if (streaming) text + "▍" else text,
                baseStyle = style,
                color = thinkingTextColor(),
                compact = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 操作子组：中间回复之间的工具 / 技能 / 插件调用，执行中展开，结束后收成一行摘要 */
@Composable
private fun OpsCard(
    ops: ChatBlock.Operations,
    toggles: SnapshotStateMap<String, Boolean>,
    nested: Boolean,
    onDecision: (Boolean, Boolean) -> Unit,
    onOpenOp: (ChatOp) -> Unit,
) {
    val t = LocalTokens.current
    val cardBackground = if (nested) t.bgBase else t.bgSurface
    val rowBackground = if (nested) t.bgSurface else t.bgFill
    val waiting = ops.items.any { it.approval == ChatApproval.Pending }
    val running = ops.items.any { it.state == ChatOpState.Running }
    val generating = ops.items.any { it.state == ChatOpState.Generating }
    val runningItem = ops.items.firstOrNull { it.state == ChatOpState.Running }
    val active = running || generating
    val key = "ops_" + ops.id
    // 等待用户确认时强制展开，避免把确认入口折叠隐藏
    val expanded = if (waiting) true else toggles[key] ?: active
    val meta = remember(ops) { opsMeta(ops) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(cardBackground),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !waiting,
                ) { toggles[key] = !expanded }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                waiting -> Icon(
                    imageVector = RioluIcons.warning,
                    contentDescription = null,
                    tint = t.textSecondary,
                    modifier = Modifier.size(15.dp),
                )

                running || generating -> CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.5.dp,
                    color = t.textSecondary,
                )

                else -> Icon(
                    imageVector = RioluIcons.layers,
                    contentDescription = null,
                    tint = t.textTertiary,
                    modifier = Modifier.size(15.dp),
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        waiting -> "操作 · 等待确认"
                        running && runningItem?.progressPercent != null -> {
                            "操作 · " + opRunningLabel(runningItem) + " " + runningItem.progressPercent + "%"
                        }
                        running -> "操作 · 执行中"
                        generating -> "操作 · 正在生成"
                        else -> "操作 · " + ops.items.size + " 项"
                    },
                    style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                    color = t.textPrimary,
                )
                if (meta.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = meta, style = RioluType.caption, color = t.textTertiary)
                }
            }
            Icon(
                imageVector = RioluIcons.chevronRight,
                contentDescription = if (expanded) "收起操作" else "展开操作",
                tint = t.textTertiary,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = if (expanded) 90f else 0f },
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ops.items.forEach { item ->
                    OpRow(item = item, background = rowBackground, onDecision = onDecision, onOpenOp = onOpenOp)
                }
            }
        }
    }
}

@Composable
private fun OpRow(
    item: ChatOp,
    background: Color,
    onDecision: (Boolean, Boolean) -> Unit,
    onOpenOp: (ChatOp) -> Unit,
) {
    val t = LocalTokens.current
    val todoState = remember(item.name, item.state, item.args, item.output) {
        if (item.name == TodoResolver.TODO_TOOL_NAME) TodoResolver.stateForOp(item) else null
    }
    val todoProgress = remember(todoState) { todoState?.let { TodoList.progress(it.items) } }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onOpenOp(item) }
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = iconFor(item.kind),
                contentDescription = null,
                tint = t.textSecondary,
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                text = item.kind.label,
                style = RioluType.caption,
                color = t.textTertiary,
                maxLines = 1,
                modifier = Modifier.width(28.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = if (todoState != null) "任务清单" else item.name,
                style = RioluType.captionLarge,
                color = t.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            if (item.approval == ChatApproval.Pending) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = RioluIcons.warning,
                        contentDescription = null,
                        tint = t.textSecondary,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(text = "等待确认", style = RioluType.caption, color = t.textSecondary)
                }
            } else when (item.state) {
                ChatOpState.Done -> Row(verticalAlignment = Alignment.CenterVertically) {
                    val todoSettled = todoProgress == null || todoProgress.allDone || todoProgress.allCancelled
                    Icon(
                        imageVector = if (todoProgress != null && !todoSettled) RioluIcons.layers else RioluIcons.check,
                        contentDescription = null,
                        tint = if (todoProgress == null || todoProgress.allDone) t.successColor else t.textSecondary,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = if (todoProgress != null) {
                            todoProgress.completed.toString() + "/" + todoProgress.total
                        } else {
                            "已完成"
                        },
                        style = RioluType.caption,
                        color = if (todoProgress == null || todoProgress.allDone) t.successColor else t.textSecondary,
                    )
                }

                ChatOpState.Running, ChatOpState.Generating -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(10.dp),
                        strokeWidth = 1.5.dp,
                        color = t.textTertiary,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = opStatusText(item),
                        style = RioluType.caption,
                        color = t.textSecondary,
                    )
                }

                ChatOpState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = RioluIcons.warning,
                        contentDescription = null,
                        tint = t.dangerColor,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(text = "失败", style = RioluType.caption, color = t.dangerColor)
                }
            }
            Spacer(modifier = Modifier.width(2.dp))
            Icon(
                imageVector = RioluIcons.chevronRight,
                contentDescription = "查看详情",
                tint = t.textTertiary,
                modifier = Modifier.size(14.dp),
            )
        }
        val detailText = if (todoState != null) todoInlineSummary(todoState) else item.detail
        if (detailText.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = detailText,
                style = RioluType.caption,
                color = t.textSecondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (todoState != null && todoProgress != null && todoState.items.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { todoProgress.fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = if (todoProgress.allDone) t.successColor else t.progressColor,
                trackColor = t.divider,
            )
        }
        val percent = item.progressPercent
        val inProgress = item.state == ChatOpState.Running || item.state == ChatOpState.Generating
        if (inProgress && (percent != null || item.progress.isNotBlank())) {
            Spacer(modifier = Modifier.height(6.dp))
            if (percent != null) {
                LinearProgressIndicator(
                    progress = { (percent.coerceIn(0, 100)) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = t.textPrimary,
                    trackColor = t.divider,
                )
                Spacer(modifier = Modifier.height(5.dp))
            }
            if (item.progress.isNotBlank()) {
                Text(
                    text = item.progress,
                    style = RioluType.caption,
                    color = t.textTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val shownOutput = cleanTerminalText(item.output)
        if (shownOutput.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = shownOutput,
                style = RioluType.caption,
                color = t.textTertiary,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (item.approval == ChatApproval.Pending) {
            Spacer(modifier = Modifier.height(10.dp))
            ApprovalPanel(item = item, onDecision = onDecision)
        }
    }
}

/**
 * 工具调用确认卡片。
 *
 * 上部说明这次调用需要确认，中间用一行勾选项决定本次会话是否记住，
 * 底部并排放拒绝与允许两个按钮；确认后卡片随调用状态一起消失。
 */
@Composable
private fun ApprovalPanel(
    item: ChatOp,
    onDecision: (Boolean, Boolean) -> Unit,
) {
    val t = LocalTokens.current
    var trust by remember(item.id) { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardFill(t))
            .border(1.dp, t.border, shape)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(t.bgFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = RioluIcons.warning,
                    contentDescription = null,
                    tint = t.textPrimary,
                    modifier = Modifier.size(15.dp),
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "需要你确认",
                    style = RioluType.captionLarge.copy(fontWeight = FontWeight.Medium),
                    color = t.textPrimary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "允许后才会执行这次调用，拒绝会告知模型",
                    style = RioluType.caption,
                    color = t.textSecondary,
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { trust = !trust }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val boxShape = RoundedCornerShape(5.dp)
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(boxShape)
                    .background(if (trust) t.textPrimary else Color.Transparent)
                    .then(
                        if (trust) {
                            Modifier
                        } else {
                            Modifier.border(1.5.dp, t.borderStrong, boxShape)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (trust) {
                    Icon(
                        imageVector = RioluIcons.check,
                        contentDescription = null,
                        tint = t.textInverse,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "本次会话内不再询问此工具",
                    style = RioluType.caption,
                    color = if (trust) t.textPrimary else t.textSecondary,
                )
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = "只对 " + item.name + " 生效，离开对话页后失效",
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RioluButton(
                text = "拒绝",
                onClick = { onDecision(false, false) },
                style = RioluButtonStyle.Outline,
                modifier = Modifier.weight(1f),
            )
            RioluButton(
                text = "允许",
                onClick = { onDecision(true, trust) },
                style = RioluButtonStyle.Primary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 最终成对单元：思考折叠成一行紧贴在正式回复上方，正文流式输出时只补一个光标块 */
@Composable
private fun FinalSegment(
    segment: ChatBlock.Segment,
    streaming: Boolean,
    stopped: Boolean,
    toggles: SnapshotStateMap<String, Boolean>,
) {
    val t = LocalTokens.current
    val thinking = segment.thinking
    val thinkStreaming = streaming && segment.reply == null
    val hasReply = segment.reply != null
    val replyText = segment.reply?.text.orEmpty()

    // 思考结束（正文开始输出）与生成完成时都自动收起一次思考过程：
    // 之前手动展开过也收回，想看再点开，不把一个摊开的思考块留在正式回复上面
    var hadReply by remember { mutableStateOf(hasReply) }
    var wasStreaming by remember { mutableStateOf(streaming) }
    LaunchedEffect(hasReply, streaming) {
        val replyStarted = hasReply && !hadReply
        val finished = wasStreaming && !streaming && hasReply
        if (replyStarted || finished) {
            toggles["think_" + segment.id] = false
        }
        hadReply = hasReply
        wasStreaming = streaming
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (thinking != null && (thinking.text.isNotBlank() || thinkStreaming)) {
            ThinkingBlock(
                stateKey = "think_" + segment.id,
                thinking = thinking,
                streaming = thinkStreaming,
                defaultExpanded = thinkStreaming || (stopped && segment.reply == null),
                toggles = toggles,
            )
        }
        if (replyText.isNotEmpty()) {
            Spacer(modifier = Modifier.height(4.dp))
            SelectionContainer {
                MarkdownText(
                    markdown = if (streaming) replyText + "▍" else replyText,
                    modifier = Modifier.fillMaxWidth(),
                    baseStyle = RioluType.body,
                    color = t.textPrimary,
                )
            }
        }
        val hasFinal = segment.reply?.kind == ChatReplyKind.Final
        val showActions = ReplyActionsPolicy.shouldShow(replyText, streaming, stopped, hasFinal)
        if (showActions) {
            Spacer(modifier = Modifier.height(8.dp))
            ReplyActionBar(plainText = remember(replyText) { ReplyPlainText.extract(replyText) })
        }
        if (stopped) {
            Spacer(modifier = Modifier.height(if (replyText.isNotEmpty()) 6.dp else 4.dp))
            Text(text = "已停止生成", style = RioluType.caption, color = t.textTertiary)
        }
    }
}

private fun iconFor(kind: ChatOpKind): ImageVector = when (kind) {
    ChatOpKind.Tool -> RioluIcons.wrench
    ChatOpKind.Skill -> RioluIcons.spark
    ChatOpKind.Plugin -> RioluIcons.plug
}

private fun blockId(block: ChatBlock): String = when (block) {
    is ChatBlock.Segment -> block.id
    is ChatBlock.Operations -> block.id
}

/** 操作子组摘要：项数与用时，例如「工具 2 · 技能 1 · 用时 6 秒」 */
/** 工具参数仍在生成时的状态文案，按操作类型给出更具体的反馈 */
internal fun opGeneratingLabel(op: ChatOp): String = when (op.name) {
    "code_execute" -> "正在生成脚本"
    "code_search" -> "正在检索工具"
    "code_describe" -> "正在查看工具说明"
    "write_file" -> "正在生成文件"
    "edit_file" -> "正在生成修改"
    "read_file" -> "准备读取"
    "shell" -> "正在生成命令"
    "apk_tool" -> "准备安装"
    "todo" -> "正在生成任务清单"
    "scratch" -> "正在生成临时目录操作"
    "task_memory" -> "正在生成临时记忆"
    "memory_search" -> "正在生成检索参数"
    "memory_save" -> "正在生成记忆内容"
    "memory_review" -> "正在整理记忆"
    "memory_schema" -> "正在读取表结构"
    "attachment_list" -> "正在准备附件清单"
    "attachment_inspect" -> "正在准备附件查看"
    "attachment_extract" -> "正在准备附件提取"
    "document_extract" -> "正在准备文档读取"
    "video_frames" -> "正在准备视频抽帧"
    "attachment_import" -> "正在准备导入工作区"
    "extract_data" -> "正在准备数据提取"
    else -> "正在生成参数"
}

/** 工具开始执行后的状态文案，写文件、改文件等耗时操作不再只显示笼统的「执行中」 */
internal fun opRunningLabel(op: ChatOp): String = when (op.name) {
    "code_execute" -> "正在执行脚本"
    "code_search" -> "正在检索工具"
    "code_describe" -> "正在查看工具说明"
    "write_file" -> "正在写入"
    "edit_file" -> "正在修改"
    "read_file" -> "正在读取"
    "shell" -> "正在执行"
    "list_tools" -> "正在读取工具列表"
    "apk_tool" -> "正在安装"
    "todo" -> "正在更新任务清单"
    "scratch" -> "正在处理临时目录"
    "task_memory" -> "正在读写临时记忆"
    "memory_search" -> "正在检索记忆"
    "memory_save" -> "正在保存记忆"
    "memory_review" -> "正在整理记忆"
    "memory_schema" -> "正在读取表结构"
    "attachment_list" -> "正在读取附件清单"
    "attachment_inspect" -> "正在查看附件详情"
    "attachment_extract" -> "正在提取附件产物"
    "document_extract" -> "正在提取文档正文"
    "video_frames" -> "正在抽取视频画面帧"
    "attachment_import" -> "正在导入工作区"
    "workspace_status" -> "正在检查工作区"
    "extract_data" -> "正在提取数据"
    else -> "执行中"
}

/** 操作行里的 todo 摘要：完成比例 + 当前正在做的事 */
private fun todoInlineSummary(state: TodoState): String {
    if (state.items.isEmpty()) return "任务清单已清空"
    val progress = TodoList.progress(state.items)
    val active = state.items.firstOrNull { it.status == "in_progress" }
    val headline = when {
        active != null -> "正在做：" + active.content
        progress.allDone -> "全部完成"
        progress.allCancelled -> "任务已全部取消"
        else -> "等待开始"
    }
    return progress.completed.toString() + "/" + progress.total + " · " + headline
}

/** 操作行右侧的状态文案，有下载百分比时带上进度 */
internal fun opStatusText(op: ChatOp): String {
    val base = when (op.state) {
        ChatOpState.Generating -> opGeneratingLabel(op)
        ChatOpState.Running -> opRunningLabel(op)
        ChatOpState.Done -> "已完成"
        ChatOpState.Failed -> "失败"
    }
    val percent = op.progressPercent
    return if (op.state == ChatOpState.Running && percent != null && percent in 0..99) {
        base + " " + percent + "%"
    } else {
        base
    }
}

private fun opsMeta(ops: ChatBlock.Operations): String {
    val parts = mutableListOf<String>()
    ChatOpKind.entries.forEach { kind ->
        val count = ops.items.count { it.kind == kind }
        if (count > 0) parts += kind.label + " " + count
    }
    if (ops.durationMs > 0L) parts += "用时 " + formatDuration(ops.durationMs)
    return parts.joinToString(" · ")
}

/** 外层折叠摘要：思考段数、中间回复段数、操作组数（工具 / 技能 / 插件次数）与总用时 */
internal fun summarizeProcess(blocks: List<ChatBlock>, processMs: Long): String {
    val segments = blocks.filterIsInstance<ChatBlock.Segment>()
    val thinkCount = segments.count { it.thinking != null }
    val midCount = segments.count { it.reply?.kind == ChatReplyKind.Intermediate }
    val opsGroups = blocks.filterIsInstance<ChatBlock.Operations>()
    val parts = mutableListOf<String>()
    if (thinkCount > 0) parts += thinkCount.toString() + " 段思考"
    if (midCount > 0) parts += midCount.toString() + " 段中间回复"
    if (opsGroups.isNotEmpty()) {
        val counts = mutableListOf<String>()
        ChatOpKind.entries.forEach { kind ->
            val count = opsGroups.sumOf { group -> group.items.count { it.kind == kind } }
            if (count > 0) counts += kind.label + " " + count
        }
        val detail = counts.joinToString(" · ")
        parts += if (detail.isEmpty()) {
            opsGroups.size.toString() + " 组操作"
        } else {
            opsGroups.size.toString() + " 组操作（" + detail + "）"
        }
    }
    if (processMs > 0L) parts += "用时 " + formatDuration(processMs)
    return parts.joinToString(" · ")
}

/** 用时文案：不足一秒按一秒算，超过一分钟写成「X 分 Y 秒」 */
internal fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000.0).roundToInt().coerceAtLeast(1)
    return if (totalSeconds < 60) {
        totalSeconds.toString() + " 秒"
    } else {
        (totalSeconds / 60).toString() + " 分 " + (totalSeconds % 60).toString() + " 秒"
    }
}
