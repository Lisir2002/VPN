package com.riolu.vpn.ui.screens

import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.riolu.vpn.core.agent.AttachmentActionPolicy
import com.riolu.vpn.core.agent.AttachmentRecord
import com.riolu.vpn.core.agent.AttachmentStatus
import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.core.model.ChatBlock
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatOp
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.model.activeAiChat
import com.riolu.vpn.data.Repository
import com.riolu.vpn.core.agent.TodoResolver
import com.riolu.vpn.ui.chat.AskUserDialog
import com.riolu.vpn.ui.chat.AssistantTimeline
import com.riolu.vpn.ui.chat.SuspendTaskDialog
import com.riolu.vpn.ui.chat.TodoDock
import com.riolu.vpn.ui.chat.ToolDetailSheet
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluErrorBanner
import com.riolu.vpn.ui.components.RioluIconButton
import com.riolu.vpn.ui.components.RioluTopBar
import com.riolu.vpn.ui.components.ScreenPadding
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.vm.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 聊天页：风格 D 的 Agent 时间线。
 *
 * 顶部返回与对话标题，中间是用户气泡与助手时间线：思考块流式展开（最多 7 行、自动跟随），
 * 正文开始输出时思考收起；正式回复开始时前面的过程整体收成「执行过程」，
 * 点开后内部成对单元与操作子组仍可分别开合。底部是发送栏，生成中变成停止按钮。
 * 内置演示对话只读，不显示输入栏。
 */
@Composable
fun ChatScreen(
    conversation: AgentConversation,
    repo: Repository,
    onBack: () -> Unit,
) {
    val t = LocalTokens.current
    val vm: ChatViewModel = viewModel(
        key = conversation.id,
        factory = ChatViewModel.factory(repo, conversation.id),
    )
    val state by vm.uiState.collectAsState()
    val incoming by repo.lastIncomingAttachment.collectAsState()
    var pendingImport by remember { mutableStateOf<AttachmentRecord?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            repo.ingestAttachment(
                uri = uri,
                originalName = queryDisplayName(context, uri),
                messageId = "",
                workspaceId = repo.conversationWorkspaceId(conversation.id),
                conversationId = conversation.id,
            )
        }
    }
    val providers by repo.aiProviders.collectAsState()
    val active = remember(providers) { activeAiChat(providers) }
    val isDemo = conversation.builtIn || repo.isBuiltInConversation(conversation.id)
    val messages = state.messages
    val listState = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf("") }
    var detailOpId by rememberSaveable { mutableStateOf<String?>(null) }
    val toggles: SnapshotStateMap<String, Boolean> = remember(conversation.id) {
        mutableStateMapOf<String, Boolean>()
    }
    var followTail by remember { mutableStateOf(true) }
    var hadScroll by remember { mutableStateOf(false) }
    // 最近一次触摸列表的时间，用来判断「五秒没有操作」
    val lastTouch = remember { longArrayOf(0L) }

    val lastMessage = messages.lastOrNull()
    val tailLength = lastMessage?.let { message ->
        message.text.length + message.blocks.sumOf { block ->
            when (block) {
                is ChatBlock.Segment ->
                    (block.thinking?.text?.length ?: 0) + (block.reply?.text?.length ?: 0)

                is ChatBlock.Operations -> block.items.size
            }
        }
    } ?: 0

    val modelName = active?.model
        ?: messages.lastOrNull { it.model.isNotBlank() }?.model
        ?: ""
    val subtitle = when {
        isDemo -> "内置演示 · 只读"
        state.generating -> modelName.ifBlank { "未配置模型" } + " · 处理中"
        state.error != null -> modelName.ifBlank { "未配置模型" } + " · 出错"
        modelName.isBlank() -> "未配置模型"
        else -> modelName + " · 已完成"
    }
    val streamingId = if (state.generating) lastMessage?.id else null
    // 详情弹层按 id 从最新消息里取操作项，流式执行中的状态变化也能实时反映到弹层里
    val detailOp: ChatOp? = remember(messages, detailOpId) {
        val target = detailOpId ?: return@remember null
        messages.asSequence()
            .flatMap { it.blocks.asSequence() }
            .filterIsInstance<ChatBlock.Operations>()
            .flatMap { it.items.asSequence() }
            .firstOrNull { it.id == target }
    }
    // 输入框上方任务清单：直接从消息里的 todo 调用推导，工具完成或清单变化时随重组即时更新
    val todoState = remember(messages, state.generating) {
        TodoResolver.forComposer(messages, state.generating)
    }
    var todoExpanded by rememberSaveable(conversation.id) { mutableStateOf(false) }

    // 列表滚动到底的状态：只有用户真的滑过才更新跟随标记，避免内容变长被误判为离开底部
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
            .collect { (scrolling, canForward) ->
                if (scrolling) {
                    hadScroll = true
                } else if (hadScroll) {
                    hadScroll = false
                    followTail = !canForward
                }
            }
    }
    // 有新消息或流式内容增长时跟到底部；用户上滑后不再自动滚，回到底部或五秒无操作后恢复
    // 等一帧再滚：列表要先按新内容量好高度，否则可能差最后一行没滚到位
    LaunchedEffect(messages.size, tailLength, state.generating, followTail) {
        if (messages.isNotEmpty() && followTail) {
            withFrameNanos { }
            listState.scrollBy(100_000f)
        }
    }
    // 生成中被上滑打断跟随后，五秒没有任何触摸就自动恢复跟随，重新贴回底部
    LaunchedEffect(state.generating) {
        if (!state.generating) return@LaunchedEffect
        while (isActive) {
            delay(250L)
            val idle = SystemClock.uptimeMillis() - lastTouch[0]
            if (!followTail && !listState.isScrollInProgress && idle >= 5_000L) {
                followTail = true
            }
        }
    }
    // 列表可视高度会随键盘弹出收起、输入栏长高而变化：跟着底部时把内容一起顶上去，
    // 最新一行不会被输入栏或键盘挡住
    val keepFollowing = rememberUpdatedState(followTail && messages.isNotEmpty())
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.viewportSize.height }
            .drop(1)
            .collect {
                if (keepFollowing.value) {
                    withFrameNanos { }
                    listState.scrollBy(100_000f)
                }
            }
    }

    fun submit() {
        if (state.generating || isDemo) return
        val record = incoming
        val refs = record?.let { listOf(repo.chatAttachmentOf(it)) }.orEmpty()
        val text = input.trim()
        if (text.isEmpty() && refs.isEmpty()) return
        val accepted = vm.send(text, refs)
        if (accepted) {
            followTail = true
            input = ""
            repo.dismissIncomingAttachment()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bgBase)
            .imePadding(),
    ) {
        RioluTopBar(
            title = conversation.title,
            subtitle = subtitle,
            onBack = onBack,
            help = ChatHelp,
        )
        state.error?.let { error ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ScreenPadding, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RioluErrorBanner(
                    text = error,
                    modifier = Modifier.weight(1f),
                )
                RioluIconButton(
                    icon = RioluIcons.close,
                    contentDescription = "关闭错误提示",
                    tint = t.textTertiary,
                    onClick = { vm.dismissError() },
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            if (messages.isEmpty()) {
                ChatEmptyState()
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    when (event.type) {
                                        PointerEventType.Press ->
                                            lastTouch[0] = SystemClock.uptimeMillis()

                                        PointerEventType.Move -> {
                                            followTail = false
                                            lastTouch[0] = SystemClock.uptimeMillis()
                                        }

                                        else -> Unit
                                    }
                                }
                            }
                        },
                    contentPadding = PaddingValues(
                        start = ScreenPadding,
                        end = ScreenPadding,
                        top = RioluSpace.xs,
                        bottom = RioluSpace.xs,
                    ),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(messages, key = { it.id }) { message ->
                        when (message.role) {
                            ChatRole.User -> UserMessage(message)
                            ChatRole.Assistant -> AssistantTimeline(
                                message = message,
                                streaming = message.id == streamingId,
                                toggles = toggles,
                                onDecision = { allow, trust -> vm.respondApproval(allow, trust) },
                                onOpenOp = { op -> detailOpId = op.id },
                            )
                        }
                    }
                }
            }
        }
        if (!isDemo && active == null) {
            RioluCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = ScreenPadding)
                    .padding(bottom = 4.dp),
            ) {
                Text(
                    text = "还没有可用的 AI 供应商：到「我的 → AI 供应商」添加一家、填好密钥并选好默认模型，再回来聊天。",
                    style = RioluType.caption,
                    color = t.textSecondary,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        if (isDemo) {
            DemoReadOnlyBar()
        } else {
            if (todoState != null && todoState.items.isNotEmpty()) {
                TodoDock(
                    state = todoState,
                    expanded = todoExpanded,
                    onToggleExpanded = { todoExpanded = !todoExpanded },
                    modifier = Modifier
                        .padding(horizontal = ScreenPadding)
                        .padding(bottom = 2.dp),
                )
            }
            incoming?.let { record ->
                AttachmentChip(
                    record = record,
                    retainedUri = repo.isAttachmentUriRetained(record.id),
                    onDismiss = { repo.dismissIncomingAttachment() },
                    onRetry = { scope.launch { repo.retryAttachment(record) } },
                    onImport = { pendingImport = record },
                )
            }
            ChatComposer(
                value = input,
                onValueChange = { input = it },
                onSend = { submit() },
                onStop = { vm.stop() },
                onAttach = { picker.launch("*/*") },
                generating = state.generating,
                canSend = active != null,
                hasAttachment = incoming != null,
                onFocus = { followTail = true },
            )
        }
        if (detailOp != null) {
            ToolDetailSheet(
                op = detailOp,
                onDismiss = { detailOpId = null },
            )
        }
        state.pendingQuestion?.let { questions ->
            AskUserDialog(
                questions = questions,
                onSubmit = { answers -> vm.answerQuestion(answers) },
                onCancel = { vm.cancelQuestion() },
            )
        }
        state.pendingSuspend?.let { evidence ->
            SuspendTaskDialog(
                evidence = evidence,
                onContinue = vm::respondSuspendContinue,
                onAbort = vm::respondSuspendAbort,
                onRewrite = vm::respondSuspendRewrite,
            )
        }
        pendingImport?.let { record ->
            AlertDialog(
                onDismissRequest = { pendingImport = null },
                containerColor = t.bgSurface,
                titleContentColor = t.textPrimary,
                textContentColor = t.textSecondary,
                title = { Text("导入工作区", style = RioluType.headline, color = t.textPrimary) },
                text = {
                    Text(
                        "将「${record.originalName}」复制到当前工作区根目录；同名文件将被覆盖，压缩包与可执行内容不会自动解压。",
                        style = RioluType.captionLarge,
                        color = t.textSecondary,
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        scope.launch {
                            val outcome = repo.importAttachmentToWorkspace(record.id, record.originalName)
                            if (outcome.isError) repo.postNotice(outcome.output)
                        }
                        pendingImport = null
                    }) {
                        Text("导入", color = t.textPrimary)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingImport = null }) {
                        Text("取消", color = t.textSecondary)
                    }
                },
            )
        }
    }
}

/** 用户消息：右对齐的浅底胶囊；附件在正文下方列出，便于回看本轮带了哪些文件 */
@Composable
private fun UserMessage(message: ChatMessage) {
    val t = LocalTokens.current
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 300.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (message.text.isNotBlank()) {
                SelectionContainer {
                    Text(
                        text = message.text,
                        style = RioluType.body,
                        color = t.textPrimary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(t.bgFill)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }
            message.attachments.forEach { attachment ->
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(t.bgFill)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = RioluIcons.upload,
                        contentDescription = null,
                        tint = t.textSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = attachment.originalName,
                        style = RioluType.captionLarge,
                        color = t.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 220.dp),
                    )
                }
            }
        }
    }
}

/** 空对话：提示从下方输入 */
@Composable
private fun ChatEmptyState() {
    val t = LocalTokens.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = RioluSpace.lg),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(t.bgFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = RioluIcons.chat,
                    contentDescription = null,
                    tint = t.textTertiary,
                    modifier = Modifier.size(32.dp),
                )
            }
            Spacer(modifier = Modifier.height(RioluSpace.sm))
            Text(
                text = "开始新的对话",
                style = RioluType.headline,
                color = t.textPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            Text(
                text = "在下方输入问题，思考过程与正式回复会按时间线流式显示在这里。",
                style = RioluType.captionLarge,
                color = t.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 内置演示对话的只读提示条，替代发送栏 */
@Composable
private fun DemoReadOnlyBar() {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = ScreenPadding, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RioluShape.pill)
                .background(t.bgFill)
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = RioluIcons.cube,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "内置演示对话 · 只读，不能发送或修改",
                style = RioluType.captionLarge,
                color = t.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 发送栏：圆角输入框与发送 / 停止按钮，生成中按钮切换成停止 */
@Composable
private fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onAttach: () -> Unit,
    generating: Boolean,
    canSend: Boolean,
    hasAttachment: Boolean = false,
    modifier: Modifier = Modifier,
    onFocus: () -> Unit = {},
) {
    val t = LocalTokens.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sendEnabled = generating || (canSend && (value.isNotBlank() || hasAttachment))
    val containerColor: Color = if (sendEnabled) t.textPrimary else t.bgFill
    val iconTint: Color = if (sendEnabled) t.textInverse else t.textDisabled

    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = ScreenPadding, vertical = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RioluShape.pill)
                .background(t.bgFill)
                .clickable { onAttach() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = RioluIcons.upload,
                contentDescription = "添加附件",
                tint = t.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp, max = 128.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(t.bgFill)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = "发消息…",
                    style = RioluType.body,
                    color = t.textTertiary,
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = RioluType.body.copy(color = t.textPrimary),
                cursorBrush = SolidColor(t.textPrimary),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (canSend && !generating && (value.isNotBlank() || hasAttachment)) {
                            onSend()
                            keyboard?.hide()
                        }
                    },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { state -> if (state.isFocused) onFocus() },
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RioluShape.pill)
                .background(containerColor)
                .clickable(enabled = sendEnabled) {
                    if (generating) onStop() else onSend()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (generating) RioluIcons.stop else RioluIcons.send,
                contentDescription = if (generating) "停止生成" else "发送",
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** 输入栏上方的最近附件提示：展示文件名、类型与处理状态，按状态提供重试或导入入口，关闭只隐藏提示 */
@Composable
private fun AttachmentChip(
    record: AttachmentRecord,
    retainedUri: Boolean,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onImport: () -> Unit,
) {
    val t = LocalTokens.current
    val statusColor = if (record.status == AttachmentStatus.FAILED) t.dangerColor else t.textSecondary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenPadding, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RioluShape.pill)
                .background(t.bgFill)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = RioluIcons.upload,
                contentDescription = null,
                tint = statusColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = record.originalName + " · " + attachmentStatusLabel(record.status),
                style = RioluType.captionLarge,
                color = t.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        when {
            AttachmentActionPolicy.canRetry(record.status, retainedUri) -> {
                ChipAction(label = "重试", color = t.textPrimary, onClick = onRetry)
            }
            AttachmentActionPolicy.needsReselection(record.status, retainedUri) -> {
                Text(
                    text = "请重新选择文件",
                    style = RioluType.captionLarge,
                    color = t.textTertiary,
                    maxLines = 1,
                )
            }
        }
        if (AttachmentActionPolicy.canImport(record.status)) {
            ChipAction(label = "导入", color = t.textPrimary, onClick = onImport)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RioluShape.pill)
                .clickable { onDismiss() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = RioluIcons.close,
                contentDescription = "移除提示",
                tint = t.textTertiary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun ChipAction(label: String, color: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RioluShape.pill)
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RioluType.captionLarge, color = color, maxLines = 1)
    }
}

private fun attachmentStatusLabel(status: String): String = when (status) {
    "receiving" -> "接收中"
    "saved" -> "已落盘"
    "identified" -> "识别完成"
    "preprocessing" -> "预处理中"
    "understandable" -> "可理解"
    "partial" -> "部分可理解"
    "failed" -> "失败"
    "cancelled" -> "已取消"
    else -> status
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String {
    return runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull() ?: "分享文件"
}

private val ChatHelp = HelpContent(
    title = "聊天",
    sections = listOf(
        HelpSection(
            heading = "时间线怎么读",
            body = "同一轮的思考与它对应的回复绑在一起，不拆开也不和别的折叠混在一起；两段中间回复之间的工具、技能、插件操作单独做子折叠。正式回复开始输出时，前面的过程会收成一行「执行过程」，点开后仍是原来的顺序。",
        ),
        HelpSection(
            heading = "展开与收起",
            body = "折叠标题整行都可以点：收起时是箭头朝右的摘要行，展开后右侧变成「收起」，底部还有一行「收起执行过程」。每个思考块与操作子组也能各自来回开合；手动展开过的组不会被之后的自动折叠收掉。",
        ),
        HelpSection(
            heading = "任务清单",
            body = "模型用 todo 规划多步骤任务时，输入框上方会出现一条任务清单：显示进度环、已完成数量和当前步骤，点一下展开完整清单，再点收起。任务全部完成后显示全部完成，新一轮任务开始而模型还没写新清单时不会挂在输入框上方挡着。",
        ),
        HelpSection(
            heading = "思考与正文",
            body = "思考块在流式输出时展开，最多显示 7 行，超出可上下滑动并自动跟随；你上滑打断后 5 秒没有操作会恢复跟随。正文一开始输出，思考就自动收成一行。",
        ),
        HelpSection(
            heading = "模型与请求",
            body = "聊天固定使用第一家已启用且选好默认模型的供应商，模型在「我的 → AI 供应商 → 模型」里改。请求会尽量开启模型自身的思考能力：Anthropic 带 thinking 预算，Gemini 带思考摘要，OpenAI 推理模型带 reasoning_effort。",
        ),
        HelpSection(
            heading = "内置演示对话",
            body = "「对话流演示」硬编码在应用里，固定在列表最前，不能重命名、置顶、删除或修改；打开就能看到完整的思考、中间回复、操作子折叠、公式与代码渲染。",
        ),
        HelpSection(
            heading = "消息保存",
            body = "普通对话与消息只保存在这台设备上，退出登录不会被清掉；停止生成时保留已经输出的部分并标记「已停止生成」。",
        ),
    ),
)
