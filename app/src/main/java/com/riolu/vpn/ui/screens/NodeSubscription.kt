package com.riolu.vpn.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluInfoRow
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.maskSubscriptionUrl
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 节点列表上方的订阅条：一句话说明这份列表从哪来、什么时候拉的，
 * 右侧「更新」是最常用的动作，点整条才进地址详情。
 */
@Composable
internal fun SubscriptionStrip(
    repo: Repository,
    onOpen: () -> Unit,
) {
    val t = LocalTokens.current
    val nodes by repo.nodes.collectAsState()
    val subscribedAt by repo.subscribedAt.collectAsState()
    val busy by repo.busy.collectAsState()
    val scope = rememberCoroutineScope()
    val interaction = remember { MutableInteractionSource() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(RioluShape.card)
            .background(t.bgFill)
            .clickable(interactionSource = interaction, indication = null, onClick = onOpen)
            .padding(horizontal = RioluSpace.sm, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (subscribedAt > 0L) "订阅 · ${relativeTime(subscribedAt)}更新" else "订阅 · 尚未拉取",
                style = RioluType.captionLarge,
                color = t.textPrimary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${nodes.size} 个节点 · 地址与凭证",
                style = RioluType.caption,
                color = t.textTertiary,
            )
        }
        Spacer(modifier = Modifier.width(RioluSpace.xs))
        Box(
            modifier = Modifier
                .clip(RioluShape.pill)
                .background(t.bgSurface)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !busy,
                ) {
                    scope.launch { repo.updateSubscription() }
                }
                .padding(horizontal = RioluSpace.sm, vertical = 6.dp),
        ) {
            Text(
                text = if (busy) "更新中…" else "更新订阅",
                style = RioluType.captionLarge,
                color = if (busy) t.textTertiary else t.textPrimary,
            )
        }
    }
}

/** 订阅详情弹层：地址（掩码）、节点数、上次更新时间，复制与更新都收在这里 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NodeSubscriptionSheet(repo: Repository, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState()
    val url by repo.subscriptionUrl.collectAsState()
    val nodes by repo.nodes.collectAsState()
    val subscribedAt by repo.subscribedAt.collectAsState()
    val busy by repo.busy.collectAsState()
    val clipboard = LocalClipboardManager.current
    val t = LocalTokens.current
    val scope = rememberCoroutineScope()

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
                .padding(horizontal = RioluSpace.md)
                .padding(bottom = RioluSpace.lg),
        ) {
            Text(text = "订阅", style = RioluType.headline, color = t.textPrimary)
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            RioluCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = RioluSpace.md, vertical = RioluSpace.xs)) {
                    RioluInfoRow(
                        label = "上次更新",
                        value = if (subscribedAt > 0L) {
                            "${relativeTime(subscribedAt)}（${absoluteTime(subscribedAt)}）"
                        } else {
                            "尚未拉取"
                        },
                    )
                    RioluDivider()
                    RioluInfoRow(label = "节点数量", value = "${nodes.size} 个")
                    RioluDivider()
                    RioluInfoRow(label = "订阅地址", value = url?.let { maskSubscriptionUrl(it) } ?: "未读取到")
                }
            }

            Spacer(modifier = Modifier.height(RioluSpace.sm))
            Row(horizontalArrangement = Arrangement.spacedBy(RioluSpace.xs)) {
                RioluButton(
                    text = "复制地址",
                    onClick = {
                        url?.let {
                            clipboard.setText(AnnotatedString(it))
                            repo.postNotice("已复制订阅地址")
                        }
                    },
                    modifier = Modifier.weight(1f),
                    style = RioluButtonStyle.Secondary,
                    enabled = url != null,
                )
                RioluButton(
                    text = if (busy) "更新中…" else "更新订阅",
                    onClick = { scope.launch { repo.updateSubscription() } },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                )
            }

            Spacer(modifier = Modifier.height(RioluSpace.sm))
            Text(
                text = "订阅地址等同账号凭证，不要分享给他人。更新后节点列表会同步刷新；已连接的隧道不会中断，重连后使用新配置。",
                style = RioluType.footnote,
                color = t.textTertiary,
            )
        }
    }
}

/** 相对时间：刚刚、12 分钟前、3 小时前、2 天前 */
private fun relativeTime(millis: Long): String {
    val delta = System.currentTimeMillis() - millis
    return when {
        delta < 60_000L -> "刚刚"
        delta < 3_600_000L -> "${delta / 60_000L} 分钟前"
        delta < 86_400_000L -> "${delta / 3_600_000L} 小时前"
        else -> "${delta / 86_400_000L} 天前"
    }
}

private fun absoluteTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(millis))
