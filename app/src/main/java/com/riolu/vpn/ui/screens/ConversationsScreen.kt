package com.riolu.vpn.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.core.model.ProjectWorkspace
import com.riolu.vpn.core.model.WorkspaceDefaults
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.HideBottomBar
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluEmptyState
import com.riolu.vpn.ui.components.RioluIconButton
import com.riolu.vpn.ui.components.RioluTag
import com.riolu.vpn.ui.components.RioluTextField
import com.riolu.vpn.ui.components.RioluTopBar
import com.riolu.vpn.ui.components.ScreenPadding
import com.riolu.vpn.ui.components.rememberSearchState
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** 左滑露出的操作区宽度：置顶 / 重命名 / 删除各占 60dp */
private val SwipeActionsWidth = 180.dp

/** 滑开或收回的甩动速度阈值（像素/秒） */
private const val FlingVelocity = 900f

/**
 * 对话：agent 对话列表页。
 *
 * 置顶对话排在最前，分组内按手动顺序排列：长按卡片可拖动换位，松手后顺序落盘；
 * 在卡片上向左滑动，操作画布从右侧展开盖住卡片，露出置顶、重命名与删除；点卡片进入聊天页
 * （目前是占位版本）。数据只保存在本机。
 */
@Composable
fun ConversationsScreen(repo: Repository) {
    val t = LocalTokens.current
    val conversations by repo.conversations.collectAsState()
    val workspaces by repo.workspaces.collectAsState()
    val activeWorkspaceId by repo.activeWorkspaceId.collectAsState()
    val search = rememberSearchState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<AgentConversation?>(null) }
    var deleting by remember { mutableStateOf<AgentConversation?>(null) }
    var workspaceCreating by remember { mutableStateOf(false) }
    var workspaceAction by remember { mutableStateOf<ProjectWorkspace?>(null) }
    var workspaceRenaming by remember { mutableStateOf<ProjectWorkspace?>(null) }
    var workspaceDeleting by remember { mutableStateOf<ProjectWorkspace?>(null) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var chatId by rememberSaveable { mutableStateOf<String?>(null) }
    var dragList by remember { mutableStateOf<List<AgentConversation>?>(null) }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }

    val keyword = search.query.trim()
    val visible = remember(conversations, keyword) {
        if (keyword.isEmpty()) {
            conversations
        } else {
            conversations.filter {
                it.title.contains(keyword, ignoreCase = true) ||
                    it.preview.contains(keyword, ignoreCase = true)
            }
        }
    }
    val display = dragList ?: visible
    val chatTarget = chatId?.let { id -> conversations.firstOrNull { it.id == id } }

    LaunchedEffect(chatId, conversations) {
        if (chatId != null && chatTarget == null) chatId = null
    }
    LaunchedEffect(search.engaged) { openId = null }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) openId = null
    }
    BackHandler(enabled = chatTarget != null) { chatId = null }
    HideBottomBar(chatTarget != null)

    if (chatTarget != null) {
        ChatScreen(conversation = chatTarget, repo = repo, onBack = { chatId = null })
        return
    }

    fun startDrag(item: AgentConversation) {
        if (keyword.isNotEmpty() || draggingId == item.id || item.builtIn) return
        settleJob?.cancel()
        settleJob = null
        openId = null
        dragOffset = 0f
        dragList = visible
        draggingId = item.id
    }

    fun dragBy(deltaY: Float) {
        val list = dragList ?: return
        val id = draggingId ?: return
        val dragged = list.firstOrNull { it.id == id } ?: return
        dragOffset += deltaY
        val infos = listState.layoutInfo.visibleItemsInfo
        fun infoOf(itemId: String) = infos.firstOrNull { it.key == itemId }
        val self = infoOf(id) ?: return
        val center = self.offset + self.size / 2f + dragOffset
        val target = list.firstOrNull { other ->
            other.id != id &&
                !other.builtIn &&
                other.pinned == dragged.pinned &&
                infoOf(other.id)?.let { center >= it.offset && center <= it.offset + it.size } == true
        } ?: return
        val fromIndex = list.indexOfFirst { it.id == id }
        val toIndex = list.indexOfFirst { it.id == target.id }
        if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return
        val selfTop = self.offset.toFloat()
        val targetTop = infoOf(target.id)!!.offset.toFloat()
        dragList = list.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        // 槽位换到目标位置后，把位移补回来，卡片继续贴着手指走
        dragOffset += selfTop - targetTop
    }

    fun finishDrag() {
        val list = dragList
        val id = draggingId
        if (list == null || id == null) return
        repo.reorderConversations(list.map { it.id })
        // 顺序已落盘，卡片从手指位置滑回自己的槽位
        settleJob?.cancel()
        settleJob = scope.launch {
            animate(
                initialValue = dragOffset,
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
            ) { value, _ -> dragOffset = value }
            dragOffset = 0f
            dragList = null
            if (draggingId == id) draggingId = null
            settleJob = null
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RioluTopBar(
            title = "对话",
            subtitle = "${conversations.size} 个对话",
            help = ConversationsHelp,
            search = search,
            searchHint = "搜索对话标题或内容",
            actions = {
                RioluIconButton(
                    icon = RioluIcons.plus,
                    contentDescription = "新建对话",
                    onClick = {
                        openId = null
                        creating = true
                    },
                )
            },
        )
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(
                start = ScreenPadding,
                end = ScreenPadding,
                top = RioluSpace.xs,
                bottom = LocalBarReserve.current + RioluSpace.lg,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "workspace_tabs") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        workspaces.forEach { ws ->
                            val selected = ws.id == activeWorkspaceId
                            Box(
                                modifier = Modifier
                                    .height(36.dp)
                                    .widthIn(max = 180.dp)
                                    .clip(RioluShape.pill)
                                    .background(if (selected) t.textPrimary else t.bgFill)
                                    .combinedClickable(
                                        onClick = {
                                            if (!selected) {
                                                openId = null
                                                dragList = null
                                                repo.selectWorkspace(ws.id)
                                            }
                                        },
                                        onLongClick = { workspaceAction = ws },
                                    )
                                    .padding(horizontal = 14.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = ws.name,
                                    style = RioluType.captionLarge,
                                    color = if (selected) t.bgBase else t.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    RioluIconButton(
                        icon = RioluIcons.plus,
                        contentDescription = "添加工作区",
                        onClick = { workspaceCreating = true },
                    )
                }
            }
            if (visible.isEmpty()) {
                item(key = "empty") {
                    if (conversations.isEmpty()) {
                        RioluEmptyState(
                            title = "还没有对话",
                            description = "新建的对话会保存在这台设备上，配置好 AI 供应商后就能在这里接着聊；也可以先打开内置的演示对话看时间线效果。",
                            actionText = "新建对话",
                            onAction = { creating = true },
                        )
                    } else {
                        RioluEmptyState(
                            title = "没有匹配的对话",
                            description = "换个关键词试试",
                        )
                    }
                }
            } else {
                items(display, key = { it.id }) { item ->
                    val isDragging = draggingId == item.id
                    ConversationItem(
                        item = item,
                        expanded = openId == item.id,
                        locked = item.builtIn,
                        dragging = isDragging,
                        dragOffsetY = if (isDragging) dragOffset else 0f,
                        modifier = if (isDragging) Modifier else Modifier.animateItem(),
                        onSwipeStart = { if (openId != null && openId != item.id) openId = null },
                        onOpenChange = { open ->
                            openId = when {
                                open -> item.id
                                openId == item.id -> null
                                else -> openId
                            }
                        },
                        onDragStart = { startDrag(item) },
                        onDrag = { delta -> dragBy(delta) },
                        onDragEnd = { finishDrag() },
                        onClick = {
                            if (openId != null) {
                                openId = null
                            } else {
                                chatId = item.id
                            }
                        },
                        onPin = {
                            openId = null
                            repo.toggleConversationPin(item.id)
                        },
                        onRename = {
                            openId = null
                            renaming = item
                        },
                        onDelete = {
                            openId = null
                            deleting = item
                        },
                    )
                }
            }
        }
    }

    if (creating) {
        ConversationNameDialog(
            title = "新建对话",
            confirmText = "创建",
            initial = "",
            onDismiss = { creating = false },
            onConfirm = { name ->
                val created = repo.createConversation(name)
                creating = false
                repo.postNotice("已新建「${created.title}」")
            },
        )
    }

    if (workspaceCreating) {
        ConversationNameDialog(
            title = "新建工作区",
            confirmText = "创建",
            initial = "",
            placeholder = "工作区名称",
            maxLength = WorkspaceDefaults.MAX_NAME_LENGTH,
            onDismiss = { workspaceCreating = false },
            onConfirm = { name ->
                val created = repo.createWorkspace(name)
                workspaceCreating = false
                repo.postNotice("已新建工作区「${created.name}」")
            },
        )
    }

    workspaceRenaming?.let { target ->
        ConversationNameDialog(
            title = "重命名工作区",
            confirmText = "保存",
            initial = target.name,
            placeholder = "工作区名称",
            maxLength = WorkspaceDefaults.MAX_NAME_LENGTH,
            onDismiss = { workspaceRenaming = null },
            onConfirm = { name ->
                repo.renameWorkspace(target.id, name)
                workspaceRenaming = null
            },
        )
    }

    workspaceAction?.let { target ->
        AlertDialog(
            onDismissRequest = { workspaceAction = null },
            containerColor = t.bgSurface,
            titleContentColor = t.textPrimary,
            textContentColor = t.textSecondary,
            title = {
                Text(text = target.name, style = RioluType.headline, color = t.textPrimary)
            },
            text = {
                Text(
                    text = "切换工作区标签后，文件、记忆、检查点和对话都只属于当前工作区。",
                    style = RioluType.captionLarge,
                    color = t.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !target.builtIn,
                    onClick = {
                        workspaceAction = null
                        workspaceRenaming = target
                    },
                ) {
                    Text(
                        text = if (target.builtIn) "默认名称不可修改" else "重命名",
                        color = if (target.builtIn) t.textDisabled else t.textPrimary,
                    )
                }
            },
            dismissButton = {
                Row {
                    if (!target.builtIn) {
                        TextButton(
                            onClick = {
                                workspaceAction = null
                                workspaceDeleting = target
                            },
                        ) {
                            Text(text = "删除", color = t.dangerColor)
                        }
                    }
                    TextButton(onClick = { workspaceAction = null }) {
                        Text(text = "取消", color = t.textSecondary)
                    }
                }
            },
        )
    }

    workspaceDeleting?.let { target ->
        AlertDialog(
            onDismissRequest = { workspaceDeleting = null },
            containerColor = t.bgSurface,
            titleContentColor = t.textPrimary,
            textContentColor = t.textSecondary,
            title = {
                Text(text = "删除工作区", style = RioluType.headline, color = t.textPrimary)
            },
            text = {
                Text(
                    text = "「${target.name}」中的文件、记忆、检查点和对话都会删除，无法恢复。",
                    style = RioluType.captionLarge,
                    color = t.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        repo.deleteWorkspace(target.id)
                        workspaceDeleting = null
                        repo.postNotice("已删除工作区「${target.name}」")
                    },
                ) {
                    Text(text = "删除", color = t.dangerColor)
                }
            },
            dismissButton = {
                TextButton(onClick = { workspaceDeleting = null }) {
                    Text(text = "取消", color = t.textSecondary)
                }
            },
        )
    }

    renaming?.let { target ->
        ConversationNameDialog(
            title = "重命名对话",
            confirmText = "保存",
            initial = target.title,
            onDismiss = { renaming = null },
            onConfirm = { name ->
                repo.renameConversation(target.id, name)
                renaming = null
            },
        )
    }

    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = t.bgSurface,
            titleContentColor = t.textPrimary,
            textContentColor = t.textSecondary,
            title = {
                Text(text = "删除对话", style = RioluType.headline, color = t.textPrimary)
            },
            text = {
                Text(
                    text = "「${target.title}」删除后无法恢复。",
                    style = RioluType.captionLarge,
                    color = t.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        repo.deleteConversation(target.id)
                        deleting = null
                    },
                ) {
                    Text(text = "删除", color = t.dangerColor)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) {
                    Text(text = "取消", color = t.textSecondary)
                }
            },
        )
    }
}

/**
 * 单条对话：外层负责拖动时的位移与抬升；下面一层是保持不动的卡片，
 * 上面一层是左滑时从右侧展开、盖在卡片上的操作画布。
 *
 * 三套手势分开：combinedClickable 负责点击与长按；长按后由 detectDragGesturesAfterLongPress
 * 接管上下拖动；横向滑动由 detectHorizontalDragGestures 处理，拖动排序期间停用横向手势，
 * 避免两种滑动抢同一个手指。横向滑动只推动画布的展开进度，卡片本身不做位移。
 */
@Composable
private fun ConversationItem(
    item: AgentConversation,
    expanded: Boolean,
    locked: Boolean,
    dragging: Boolean,
    dragOffsetY: Float,
    onSwipeStart: () -> Unit,
    onOpenChange: (Boolean) -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onClick: () -> Unit,
    onPin: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val scope = rememberCoroutineScope()
    val actionsWidthPx = with(LocalDensity.current) { SwipeActionsWidth.toPx() }
    var reveal by remember { mutableFloatStateOf(0f) }
    var swipeJob by remember { mutableStateOf<Job?>(null) }
    val swipeVelocity = remember { SwipeVelocityTracker() }
    val interaction = remember { MutableInteractionSource() }

    val currentExpanded by rememberUpdatedState(expanded)
    val currentOnOpenChange by rememberUpdatedState(onOpenChange)
    val currentOnSwipeStart by rememberUpdatedState(onSwipeStart)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnClick by rememberUpdatedState(onClick)

    val swipeSpec = spring<Float>(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)

    fun animateRevealTo(target: Float) {
        swipeJob?.cancel()
        if (reveal == target) return
        swipeJob = scope.launch {
            animate(
                initialValue = reveal,
                targetValue = target,
                animationSpec = swipeSpec,
            ) { value, _ -> reveal = value }
        }
    }

    fun settle(open: Boolean) {
        val target = if (open) actionsWidthPx else 0f
        if (open != currentExpanded) {
            currentOnOpenChange(open)
        } else {
            animateRevealTo(target)
        }
    }

    // 外部状态变化（打开了另一条、点了卡片收起来等）时跟着滑回或滑出
    LaunchedEffect(expanded) {
        animateRevealTo(if (expanded) actionsWidthPx else 0f)
    }

    val scale by animateFloatAsState(
        targetValue = if (dragging) 1.02f else 1f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "conversationDragScale",
    )

    // 横向手势同时挂在卡片与操作画布上：画布展开后盖住卡片右半边，
    // 从画布上向右滑也能把它收回去，不会因为画布挡住了手势而收不起来
    val horizontalSwipe = Modifier.pointerInput(item.id, dragging, locked) {
        if (!dragging && !locked) {
            detectHorizontalDragGestures(
                onDragStart = {
                    swipeVelocity.reset()
                    currentOnSwipeStart()
                },
                onHorizontalDrag = { change, dragAmount ->
                    change.consume()
                    swipeVelocity.add(change.uptimeMillis, dragAmount)
                    reveal = (reveal - dragAmount).coerceIn(0f, actionsWidthPx)
                },
                onDragEnd = {
                    val velocity = swipeVelocity.velocity()
                    val open = when {
                        velocity < -FlingVelocity -> true
                        velocity > FlingVelocity -> false
                        else -> reveal > actionsWidthPx / 2f
                    }
                    settle(open)
                },
                onDragCancel = { settle(reveal > actionsWidthPx / 2f) },
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .zIndex(if (dragging) 2f else 0f)
            .graphicsLayer {
                translationY = dragOffsetY
                scaleX = scale
                scaleY = scale
                shadowElevation = if (dragging) 10.dp.toPx() else 0f
                shape = RioluShape.card
                clip = true
            },
    ) {
        RioluCard(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = { currentOnClick() },
                    onLongClick = { if (!locked) currentOnDragStart() },
                )
                .then(
                    if (locked) {
                        Modifier
                    } else {
                        Modifier.pointerInput(item.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { currentOnDragStart() },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    currentOnDrag(dragAmount.y)
                                },
                                onDragEnd = { currentOnDragEnd() },
                                onDragCancel = { currentOnDragEnd() },
                            )
                        }
                    },
                )
                .then(horizontalSwipe),
        ) {
            ConversationCardContent(item)
        }

        // 左滑展开的操作画布：盖在卡片之上的一整块独立面板，边界不在卡片上做位移，
        // 而是从卡片右缘向左滑出来，整块不透明；内置演示对话不提供任何左滑操作。
        if (!locked) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clipToBounds(),
            ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(SwipeActionsWidth)
                    .fillMaxHeight()
                    .offset { IntOffset((actionsWidthPx - reveal).roundToInt(), 0) }
                    .then(horizontalSwipe)
                    .background(t.bgFill),
            ) {
                Row(
                    modifier = Modifier.matchParentSize(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SwipeAction(
                        icon = RioluIcons.pin,
                        label = if (item.pinned) "取消置顶" else "置顶",
                        tint = t.textPrimary,
                        onClick = { if (expanded) onPin() },
                    )
                    SwipeAction(
                        icon = RioluIcons.edit,
                        label = "重命名",
                        tint = t.textPrimary,
                        onClick = { if (expanded) onRename() },
                    )
                    SwipeAction(
                        icon = RioluIcons.trash,
                        label = "删除",
                        tint = t.dangerColor,
                        onClick = { if (expanded) onDelete() },
                    )
                }
            }
            }
        }
    }
}

/** 卡片正面：气泡图标、标题与置顶标签、预览与时间 */
@Composable
private fun ConversationCardContent(item: AgentConversation) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(t.bgFill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = RioluIcons.chat,
                contentDescription = null,
                tint = if (item.pinned) t.textPrimary else t.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.title,
                    style = RioluType.bodyStrong,
                    color = t.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                when {
                    item.builtIn -> {
                        Spacer(modifier = Modifier.width(8.dp))
                        RioluTag(text = "演示")
                    }

                    item.pinned -> {
                        Spacer(modifier = Modifier.width(8.dp))
                        RioluTag(text = "置顶")
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.preview.ifBlank { "还没有消息" },
                    style = RioluType.captionLarge,
                    color = t.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val time = conversationTime(item.updatedAt)
                if (time.isNotEmpty()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = time,
                        style = RioluType.caption,
                        color = t.textTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 左滑露出的单个操作：图标在上、文字在下，占满整张卡片的高度 */
@Composable
private fun SwipeAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .width(60.dp)
            .fillMaxHeight()
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = label,
                style = RioluType.caption,
                color = tint,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * 横向滑动的速度估算：按相邻两次事件的时间差算瞬时速度，再做一点平滑。
 * 松手时用它判断是甩开还是收回，没有甩动时由滑开的距离决定。
 */
private class SwipeVelocityTracker {
    private var lastTime = 0L
    private var lastVelocity = 0f

    fun reset() {
        lastTime = 0L
        lastVelocity = 0f
    }

    fun add(timeMillis: Long, deltaX: Float) {
        if (lastTime != 0L) {
            val dt = (timeMillis - lastTime).coerceAtLeast(1L).toFloat() / 1000f
            val instant = deltaX / dt
            lastVelocity = lastVelocity * 0.6f + instant * 0.4f
        } else {
            lastVelocity = 0f
        }
        lastTime = timeMillis
    }

    fun velocity(): Float = lastVelocity
}

/** 新建与重命名共用的命名弹窗，留空时由仓储回落到默认名「新对话」 */
@Composable
private fun ConversationNameDialog(
    title: String,
    confirmText: String,
    initial: String,
    placeholder: String = "对话名称",
    maxLength: Int = 40,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val t = LocalTokens.current
    var value by rememberSaveable(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = t.bgSurface,
        titleContentColor = t.textPrimary,
        textContentColor = t.textSecondary,
        title = {
            Text(text = title, style = RioluType.headline, color = t.textPrimary)
        },
        text = {
            RioluTextField(
                value = value,
                onValueChange = { if (it.length <= maxLength) value = it },
                placeholder = placeholder,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value.trim()) }) {
                Text(text = confirmText, color = t.textPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = t.textSecondary)
            }
        },
    )
}

/** 列表时间：当天给时分，昨天给「昨天」，更早按月日或年-月-日 */
private fun conversationTime(millis: Long): String {
    if (millis <= 0L) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = millis }
    val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
    val sameDay = sameYear && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    val yesterday = Calendar.getInstance().apply {
        timeInMillis = now.timeInMillis
        add(Calendar.DAY_OF_YEAR, -1)
    }
    val isYesterday = sameYear && yesterday.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    return when {
        sameDay -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
        isYesterday -> "昨天"
        sameYear -> SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(millis))
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(millis))
    }
}

private val ConversationsHelp = HelpContent(
    title = "对话",
    sections = listOf(
        HelpSection(
            heading = "排序与分组",
            body = "置顶的对话排在最前，其余按你手动排的顺序排列。长按卡片可以上下拖动调整顺序，松手后顺序会保存；搜索过滤时不能拖动。点右上角加号新建，放大镜按标题或预览搜索。",
        ),
        HelpSection(
            heading = "左滑操作",
            body = "在卡片上向左滑动，操作画布会从右侧滑出来盖住卡片，卡片本身不会左右移动，画布整块不透明，露出置顶、重命名与删除。滑开后点一下卡片会先收起，再点一下才进入对话。打开一条时其余卡片会自动收起。",
        ),
        HelpSection(
            heading = "数据保存",
            body = "对话列表与顺序只保存在这台设备的应用内部存储，不随账号同步；退出登录不会被清掉，卸载应用会一并删除。",
        ),
        HelpSection(
            heading = "对话内容",
            body = "点开某条对话进入聊天页：思考与正文会流式输出，过程按时间线折叠；在输入栏发消息即可继续追问。",
        ),
        HelpSection(
            heading = "内置演示对话",
            body = "「对话流演示」硬编码在应用里，固定在列表最前并标有「演示」标签，不能拖动、重命名、置顶或删除；打开后是只读时间线，用来查看思考、中间回复、操作子折叠、公式与代码的渲染效果。",
        ),
    ),
)
