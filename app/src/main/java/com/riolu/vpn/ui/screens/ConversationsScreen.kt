package com.riolu.vpn.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 对话：agent 对话列表页。
 *
 * 置顶对话排在最前，其余按最近更新倒序；支持新建、重命名、置顶、删除与搜索。
 * 对话正文与消息收发还没做，点开条目只给一句提示；数据只保存在本机。
 */
@Composable
fun ConversationsScreen(repo: Repository) {
    val t = LocalTokens.current
    val conversations by repo.conversations.collectAsState()
    val search = rememberSearchState()
    var creating by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<AgentConversation?>(null) }
    var deleting by remember { mutableStateOf<AgentConversation?>(null) }
    var menuId by remember { mutableStateOf<String?>(null) }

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
                    onClick = { creating = true },
                )
            },
        )
        LazyColumn(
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
            if (visible.isEmpty()) {
                item(key = "empty") {
                    if (conversations.isEmpty()) {
                        RioluEmptyState(
                            title = "还没有对话",
                            description = "新建的对话会保存在这台设备上，之后接入 agent 就能在这里接着聊。",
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
                items(visible, key = { it.id }) { item ->
                    ConversationCard(
                        item = item,
                        menuOpen = menuId == item.id,
                        onOpenMenu = { menuId = if (menuId == item.id) null else item.id },
                        onDismissMenu = { if (menuId == item.id) menuId = null },
                        onClick = { repo.postNotice("「${item.title}」的对话内容页还在开发中") },
                        onTogglePin = {
                            menuId = null
                            repo.toggleConversationPin(item.id)
                        },
                        onRename = {
                            menuId = null
                            renaming = item
                        },
                        onDelete = {
                            menuId = null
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

/** 列表卡片：左侧气泡图标，中间标题与预览，右侧时间与更多操作 */
@Composable
private fun ConversationCard(
    item: AgentConversation,
    menuOpen: Boolean,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val t = LocalTokens.current
    RioluCard(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RioluShape.card)
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 2.dp),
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
                    if (item.pinned) {
                        Spacer(modifier = Modifier.width(8.dp))
                        RioluTag(text = "置顶")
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
            Box {
                RioluIconButton(
                    icon = RioluIcons.more,
                    contentDescription = "更多操作",
                    tint = t.textTertiary,
                    onClick = onOpenMenu,
                )
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = onDismissMenu,
                    containerColor = t.bgSurface,
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (item.pinned) "取消置顶" else "置顶",
                                style = RioluType.body,
                                color = t.textPrimary,
                            )
                        },
                        onClick = onTogglePin,
                    )
                    DropdownMenuItem(
                        text = { Text(text = "重命名", style = RioluType.body, color = t.textPrimary) },
                        onClick = onRename,
                    )
                    DropdownMenuItem(
                        text = { Text(text = "删除", style = RioluType.body, color = t.dangerColor) },
                        onClick = onDelete,
                    )
                }
            }
        }
    }
}

/** 新建与重命名共用的命名弹窗，留空时由仓储回落到默认名「新对话」 */
@Composable
private fun ConversationNameDialog(
    title: String,
    confirmText: String,
    initial: String,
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
                onValueChange = { if (it.length <= 40) value = it },
                placeholder = "对话名称",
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
            heading = "列表顺序",
            body = "置顶的对话排在最前，其余按最近更新时间倒序。点右上角加号新建，卡片右侧的更多按钮可以置顶、重命名或删除，右上角放大镜按标题或预览搜索。",
        ),
        HelpSection(
            heading = "数据保存",
            body = "对话列表只保存在这台设备的应用内部存储，不随账号同步；退出登录不会被清掉，卸载应用会一并删除。",
        ),
        HelpSection(
            heading = "对话内容",
            body = "点开某条对话进入聊天内容页的能力还在开发中，目前这一页先用来管理对话列表。",
        ),
    ),
)
