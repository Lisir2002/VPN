package com.riolu.vpn.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.data.Repository
import com.riolu.vpn.core.model.Speed
import com.riolu.vpn.core.model.VpnStatus
import com.riolu.vpn.ui.components.ScreenHeaderHeight
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpIconButton
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.rememberVpnConnector
import com.riolu.vpn.ui.stopVpn
import com.riolu.vpn.ui.switchVpnNode
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.RioluMotion
import com.riolu.vpn.ui.theme.latencyColor
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.ui.vm.NodesViewModel
import com.riolu.vpn.core.model.formatSpeed

/**
 * 节点详情：顶部数据位可横滑，标题与说明，规格标签，使用说明，节点信息，
 * 底部固定条放收藏、测速与连接。整页灰阶，彩色只出现在状态点与延迟档位条。
 */
@Composable
fun NodeDetailScreen(
    node: String,
    repo: Repository,
    onBack: () -> Unit,
) {
    val t = LocalTokens.current
    // T05 推广：7 处 collectAsState 聚合为单一 NodesUiState，交互与视觉零变化
    val vm: NodesViewModel = viewModel(factory = NodesViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    val nodes = state.nodes
    val delays = state.delays
    val timeouts = state.timeouts
    val measuring = state.measuringNames
    val favorites = state.favorites
    val status = state.status
    val speed = state.speed
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val connect = rememberVpnConnector(repo)

    val info = nodes.firstOrNull { it.name == node }
    val delay = delays[node]
    val favorite = node in favorites
    val timedOut = timeouts[node] == true
    val isMeasuring = node in measuring
    val liveNode = (status as? VpnStatus.Connected)?.node
    val connected = liveNode != null
    val isCurrent = liveNode == node

    // 本次停留在详情页期间收集到的延迟，画成一小排柱子看稳定度
    val latencyHistory = remember { mutableStateListOf<Int>() }
    LaunchedEffect(delay) {
        if (delay != null) {
            latencyHistory.add(delay)
            while (latencyHistory.size > 8) latencyHistory.removeAt(0)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bgBase),
    ) {
        val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = topInset + 52.dp, bottom = 112.dp),
        ) {
            item(key = "hero") {
                NodeHeroCard(
                    info = info,
                    name = node,
                    delay = delay,
                    timedOut = timedOut,
                    isMeasuring = isMeasuring,
                    isCurrent = isCurrent,
                    connected = connected,
                    speed = speed,
                    history = latencyHistory,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item(key = "specs") {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NodeTag(text = info?.protocolLabel ?: "—")
                    NodeTag(text = info?.rateLabel ?: "— 倍")
                    NodeTag(text = if (info?.online == true) "在线" else "离线")
                }
            }
            item(key = "info") {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                    DetailSectionTitle(text = "节点信息")
                    Spacer(modifier = Modifier.height(8.dp))
                    DetailInfoRow(label = "地区", value = info?.region ?: "其他")
                    HorizontalDivider(thickness = 1.dp, color = t.divider)
                    DetailInfoRow(label = "协议", value = info?.protocolLabel ?: "—")
                    HorizontalDivider(thickness = 1.dp, color = t.divider)
                    DetailInfoRow(label = "倍率", value = info?.rateLabel ?: "— 倍")
                    HorizontalDivider(thickness = 1.dp, color = t.divider)
                    DetailInfoRow(label = "状态", value = if (info?.online == true) "在线" else "离线")
                    HorizontalDivider(thickness = 1.dp, color = t.divider)
                    DetailInfoRow(label = "节点编号", value = info?.id?.toString() ?: "—")
                }
            }
        }

        // 顶部悬浮的返回与复制
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                // 与其它页面同一套顶栏高度与留白，返回键位置不随手换页
                .statusBarsPadding()
                .heightIn(min = ScreenHeaderHeight)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DarkIconButton(
                icon = RioluIcons.back,
                description = "返回",
                tint = t.textPrimary,
                onClick = onBack,
            )
            Spacer(modifier = Modifier.weight(1f))
            HelpIconButton(content = NodeDetailHelp)
            DarkIconButton(
                icon = RioluIcons.share,
                description = "复制节点名称",
                tint = t.textPrimary,
                onClick = {
                    clipboard.setText(AnnotatedString(node))
                    vm.postNotice("已复制节点名称")
                },
            )
        }

        // 底部固定条
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(t.bgSurface)
                .navigationBarsPadding(),
        ) {
            HorizontalDivider(thickness = 1.dp, color = t.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DarkFavoriteButton(
                    favorite = favorite,
                    onClick = { vm.toggleFavorite(node) },
                )
                DetailButton(
                    text = if (isMeasuring) "测速中" else "测速",
                    primary = false,
                    enabled = !isMeasuring,
                    onClick = { vm.measure(node) },
                    modifier = Modifier.weight(1f),
                )
                DetailButton(
                    text = when {
                        isCurrent -> "断开"
                        connected -> "切换到此节点"
                        else -> "连接到此节点"
                    },
                    primary = !isCurrent,
                    enabled = status !is VpnStatus.Connecting,
                    onClick = {
                        when {
                            isCurrent -> context.stopVpn()
                            // 已连接时换节点：只切内核代理组，隧道不断开
                            connected -> {
                                vm.markSelected(node)
                                context.switchVpnNode(node)
                                vm.postNotice("正在切换到 ${info?.displayName ?: node}")
                            }
                            else -> {
                                vm.markSelected(node)
                                connect(node)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun DetailSectionTitle(text: String) {
    val t = LocalTokens.current
    Text(
        text = text,
        style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = t.textPrimary),
    )
}

@Composable
private fun DetailInfoRow(label: String, value: String) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = TextStyle(fontSize = 15.sp, color = t.textSecondary),
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = TextStyle(fontSize = 15.sp, color = t.textPrimary),
        )
    }
}

/** 底部按钮：主按钮反色，次按钮描边，都不整块填充状态色 */
@Composable
private fun DetailButton(
    text: String,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(CircleShape)
            .background(if (primary) t.textPrimary else androidx.compose.ui.graphics.Color.Transparent)
            .then(
                if (primary) Modifier else Modifier.border(1.dp, t.borderStrong, CircleShape),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = TextStyle(
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = if (primary) t.textInverse else t.textPrimary,
            ),
        )
    }
}

/** 收藏：未收藏描边，已收藏实心，收藏时弹动一次。颜色只用灰阶，不占用状态色 */
@Composable
private fun DarkFavoriteButton(
    favorite: Boolean,
    onClick: () -> Unit,
) {
    val t = LocalTokens.current
    val scale = remember { Animatable(1f) }
    val haptic = LocalHapticFeedback.current

    LaunchedEffect(favorite) {
        if (favorite) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            scale.animateTo(RioluMotion.HeartPeak, RioluMotion.springSpec())
            scale.animateTo(1f, RioluMotion.springSpec())
        }
    }

    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (favorite) RioluIcons.heartFilled else RioluIcons.heart,
            contentDescription = if (favorite) "取消收藏" else "收藏",
            tint = if (favorite) t.textPrimary else t.textTertiary,
            modifier = Modifier
                .size(22.dp)
                .scale(scale.value),
        )
    }
}


/** 顶部信息卡：名称、三个关键指标、一行状态，下面并排放趋势与实时速率 */
@Composable
private fun NodeHeroCard(
    info: NodeInfo?,
    name: String,
    delay: Int?,
    timedOut: Boolean,
    isMeasuring: Boolean,
    isCurrent: Boolean,
    connected: Boolean,
    speed: Speed,
    history: List<Int>,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val latencyText = when {
        isMeasuring -> "…"
        timedOut -> "超时"
        delay == null -> "—"
        else -> delay.toString()
    }
    val latencyUnit = if (!timedOut && !isMeasuring && delay != null) "ms" else null
    val latencyColor = t.latencyColor(delay = delay, timeout = timedOut)

    Column(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(t.bgSurface)
                .padding(18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NodeFlag(code = info?.flagCode.orEmpty())
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = info?.displayName ?: name,
                        style = TextStyle(
                            fontSize = 21.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = t.textPrimary,
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "${info?.region ?: "其他"} · ${info?.protocolLabel ?: "—"}",
                        style = TextStyle(fontSize = 12.5.sp, color = t.textSecondary),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                NodeStatePill(isCurrent = isCurrent, connected = connected, online = info?.online == true)
            }

            Spacer(modifier = Modifier.height(18.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                MetricCell(
                    value = latencyText,
                    unit = latencyUnit,
                    label = "握手延迟",
                    valueColor = if (isMeasuring) t.textTertiary else latencyColor,
                    modifier = Modifier.weight(1f),
                )
                MetricDivider()
                MetricCell(
                    value = info?.rate ?: "—",
                    unit = "倍",
                    label = "流量倍率",
                    valueColor = t.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                MetricDivider()
                MetricCell(
                    value = info?.protocolLabel ?: "—",
                    unit = null,
                    label = "协议",
                    valueColor = t.textPrimary,
                    valueSize = 18,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = when {
                    isCurrent && connected -> "正在使用该节点。换到其他节点时连接不会中断，新通道握手完成后才会让位。"
                    connected -> "点击下方按钮即可热切换，不必先断开，切换过程中不会断网。"
                    info?.online == true -> "节点在线，可以直接连接。"
                    else -> "节点当前离线，连接可能失败。"
                },
                style = TextStyle(fontSize = 13.sp, color = t.textSecondary, lineHeight = 19.sp),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TrendCard(
                history = history,
                delay = delay,
                timedOut = timedOut,
                modifier = Modifier.weight(1f),
            )
            SessionCard(
                connected = connected,
                speed = speed,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 指标格：大数字在上、说明在下，单位跟在数字后面压小 */
@Composable
private fun MetricCell(
    value: String,
    label: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
    unit: String? = null,
    valueSize: Int = 26,
) {
    val t = LocalTokens.current
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = value,
                style = TextStyle(
                    fontSize = valueSize.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = valueColor,
                ),
                maxLines = 1,
            )
            if (unit != null && value != "—" && value != "超时") {
                Text(
                    text = " $unit",
                    style = TextStyle(fontSize = 11.sp, color = t.textSecondary),
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = label, style = TextStyle(fontSize = 12.sp, color = t.textSecondary))
    }
}

/** 指标之间的竖分割线 */
@Composable
private fun MetricDivider() {
    val t = LocalTokens.current
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(36.dp)
            .background(t.divider),
    )
}

/** 节点状态：当前节点 / 在线 / 离线，用一个小圆点加两字说明 */
@Composable
private fun NodeStatePill(isCurrent: Boolean, connected: Boolean, online: Boolean) {
    val t = LocalTokens.current
    val color = when {
        isCurrent && connected -> t.successColor
        online -> t.textTertiary
        else -> t.dangerColor
    }
    val label = when {
        isCurrent && connected -> "当前"
        online -> "在线"
        else -> "离线"
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(t.bgFill)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(text = label, style = TextStyle(fontSize = 11.sp, color = color))
    }
}

/** 最近几次测速柱条：高度按本次区间归一，颜色沿用延迟分档 */
@Composable
private fun TrendCard(history: List<Int>, delay: Int?, timedOut: Boolean, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    val slots = 9
    val max = history.maxOrNull() ?: 0
    val min = history.minOrNull() ?: 0
    val span = (max - min).coerceAtLeast(30)
    val values = history.takeLast(slots)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(t.bgSurface)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(text = "最近测速", style = TextStyle(fontSize = 12.sp, color = t.textSecondary))
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.height(36.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            repeat(slots) { index ->
                val offset = index - (slots - values.size)
                val value = if (offset >= 0) values.getOrNull(offset) else null
                val height = if (value == null) {
                    6.dp
                } else {
                    (8 + (value - min) * 26 / span).dp
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(height)
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            if (value == null) t.border else t.latencyColor(value),
                        ),
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = when {
                timedOut -> "本次超时"
                delay != null -> "当前 ${delay}ms · ${values.size} 次记录"
                else -> "还没有测速记录"
            },
            style = TextStyle(fontSize = 11.sp, color = t.textTertiary),
        )
    }
}

/** 实时速率：只在连接状态下有值，未连接时给占位 */
@Composable
private fun SessionCard(connected: Boolean, speed: Speed, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(t.bgSurface)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(text = "实时速率", style = TextStyle(fontSize = 12.sp, color = t.textSecondary))
        Spacer(modifier = Modifier.height(10.dp))
        RateRow(
            icon = RioluIcons.upload,
            label = "上传",
            value = if (connected) formatSpeed(speed.up) else "—",
        )
        Spacer(modifier = Modifier.height(8.dp))
        RateRow(
            icon = RioluIcons.download,
            label = "下载",
            value = if (connected) formatSpeed(speed.down) else "—",
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = if (connected) "数据来自本机内核" else "连接后显示",
            style = TextStyle(fontSize = 11.sp, color = t.textTertiary),
        )
    }
}

@Composable
private fun RateRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, value: String) {
    val t = LocalTokens.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = t.textTertiary,
            modifier = Modifier.size(13.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = label, style = TextStyle(fontSize = 12.sp, color = t.textTertiary))
        Spacer(modifier = Modifier.weight(1f))
        Text(text = value, style = TextStyle(fontSize = 12.sp, color = t.textPrimary))
    }
}

private val NodeDetailHelp = HelpContent(
    title = "节点详情",
    sections = listOf(
        HelpSection(
            heading = "计费倍率",
            body = "连接后按节点倍率计费，4.5 倍的节点每传输 1 GB 会扣除 4.5 GB 套餐流量。",
        ),
        HelpSection(
            heading = "测速结果",
            body = "测速结果是本机到节点的握手延迟，不代表实际带宽；页面上的小柱状图记录本次停留期间测得的延迟变化。",
        ),
        HelpSection(
            heading = "连接与切换",
            body = "未连接时点连接到此节点即可发起连接；已连接时点切换到此节点会热切换，不中断当前隧道；连接当前节点时按钮变为断开。",
        ),
    ),
)
