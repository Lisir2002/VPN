package com.riolu.vpn.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluTopBar
import com.riolu.vpn.ui.components.ScreenPadding
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 聊天页占位：消息与 agent 接入之前先把页面骨架立起来。
 *
 * 顶部返回与对话标题，中间说明还在开发，底部只画出发送栏的形状且不可输入；
 * 接入真实消息后替换中间区域与发送栏即可，列表侧不用再改导航。
 */
@Composable
fun ChatScreen(conversation: AgentConversation, onBack: () -> Unit) {
    val t = LocalTokens.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bgBase),
    ) {
        RioluTopBar(
            title = conversation.title,
            subtitle = "聊天页 · 开发中",
            onBack = onBack,
            help = ChatHelp,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = RioluSpace.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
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
            Spacer(modifier = Modifier.height(RioluSpace.md))
            Text(
                text = "聊天内容还在开发中",
                style = RioluType.headline,
                color = t.textPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            Text(
                text = "接入 agent 之后，这里会显示这段对话的消息，也可以继续追问。",
                style = RioluType.captionLarge,
                color = t.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
        // 发送栏占位：只示意布局，不响应输入与点击
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = ScreenPadding, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RioluShape.pill)
                    .background(t.bgFill)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "发消息…（开发中）",
                    style = RioluType.body,
                    color = t.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RioluShape.pill)
                    .background(t.bgFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = RioluIcons.send,
                    contentDescription = null,
                    tint = t.textDisabled,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

private val ChatHelp = HelpContent(
    title = "聊天页",
    sections = listOf(
        HelpSection(
            heading = "当前状态",
            body = "这是聊天页的占位版本：顶部显示对话标题，底部发送栏只示意布局，暂不能输入或发送消息。",
        ),
        HelpSection(
            heading = "后续",
            body = "接入 agent 后，这里会按时间显示消息记录，并支持继续追问；对话标题仍可在列表页重命名。",
        ),
    ),
)
