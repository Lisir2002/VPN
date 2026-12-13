package com.riolu.vpn.ui.screens

import com.riolu.vpn.ui.components.LocalBarReserve
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.data.NodeInfo
import com.riolu.vpn.data.Repository
import com.riolu.vpn.data.Speed
import com.riolu.vpn.data.UserSummary
import com.riolu.vpn.data.VpnStatus
import com.riolu.vpn.data.formatGb
import com.riolu.vpn.data.toTrafficGb
import com.riolu.vpn.ui.enterUp
import com.riolu.vpn.ui.formatSpeed
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.rememberVpnConnector
import com.riolu.vpn.ui.stopVpn
import com.riolu.vpn.ui.switchVpnNode
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.progressColor
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.ui.theme.warningColor
import com.riolu.vpn.vpn.RioluVpnService
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 首页推荐的节点数量：只给最值得用的几个，完整列表在节点页 */
private const val RECOMMEND_COUNT = 4

/**
 * 首页：连接状态、套餐余量与推荐节点。
 *
 * 整页保持灰阶，彩色只出现在连接环、状态点、延迟档位条和进度条告警上。
 */
@Composable
fun HomeScreen(
    repo: Repository,
    onOpenNode: (String) -> Unit,
) {
    val t = LocalTokens.current
    val user by repo.user.collectAsState()
    val nodes by repo.nodes.collectAsState()
    val status by RioluVpnService.statusFlow.collectAsState()
    val selected by repo.selected.collectAsState()
    val delays by repo.delays.collectAsState()
    val timeouts by repo.timeouts.collectAsState()
    val measuring by repo.measuringNames.collectAsState()
    val favorites by repo.favorites.collectAsState()
    val speed by repo.speed.collectAsState()
    val testing by repo.testing.collectAsState()
    val planRefreshing by repo.planRefreshing.collectAsState()
    val planUpdatedAt by repo.planUpdatedAt.collectAsState()
    val lastError by repo.lastError.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val connect = rememberVpnConnector()

    val currentNode = remember(nodes, selected) { nodes.firstOrNull { it.name == selected } }

    // 热切换的过渡态：请求发出后先让卡片亮一下，状态流回到目标节点时自动收起
    var switchingNode by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(status) {
        val arrived = (status as? VpnStatus.Connected)?.node
        if (arrived != null && arrived == switchingNode) switchingNode = null
    }
    val recommended = remember(nodes, delays) {
        nodes.sortedWith(
            compareByDescending<NodeInfo> { it.online }
                .thenBy { delays[it.name] ?: Int.MAX_VALUE },
        ).take(RECOMMEND_COUNT)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bgBase),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = 16.dp,
            bottom = 16.dp + LocalBarReserve.current,
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "header") {
            HomeHeader(
                testing = testing,
                onRefresh = { scope.launch { repo.refreshAll() } },
                onTest = { scope.launch { repo.measureAll() } },
            )
        }

        item(key = "connection") {
            ConnectionCard(
                status = status,
                node = currentNode,
                delay = selected?.let { delays[it] },
                speed = speed,
                onToggle = {
                    if (status is VpnStatus.Connected) {
                        context.stopVpn()
                    } else {
                        val target = selected
                            ?: recommended.firstOrNull()?.name
                            ?: nodes.firstOrNull()?.name
                        if (target != null) repo.markSelected(target)
                        connect(target)
                    }
                },
            )
        }

        item(key = "planTitle") {
            HomeSectionTitle(text = "套餐余量")
        }

        item(key = "plan") {
            PlanCard(
                user = user,
                refreshing = planRefreshing,
                updatedAt = planUpdatedAt,
                onRefresh = { scope.launch { repo.refreshUser() } },
            )
        }

        item(key = "recommendTitle") {
            HomeSectionTitle(text = "推荐节点")
        }

        if (recommended.isEmpty()) {
            item(key = "empty") {
                HomeEmptyState(
                    title = if (lastError != null) "节点读取失败" else "还没有节点",
                    description = lastError ?: "点右上角刷新，重新读取订阅里的节点",
                )
            }
        } else {
            itemsIndexed(recommended, key = { _, node -> node.id }) { index, node ->
                NodeCard(
                    node = node,
                    delay = delays[node.name],
                    active = node.name == selected,
                    favorite = node.name in favorites,
                    timedOut = timeouts[node.name] == true,
                    measuring = node.name in measuring,
                    switching = switchingNode == node.name,
                    onOpen = {
                        val live = (status as? VpnStatus.Connected)?.node
                        if (live != null && live != node.name) {
                            repo.markSelected(node.name)
                            switchingNode = node.name
                            context.switchVpnNode(node.name)
                            repo.postNotice("正在切换到 ${node.displayName}")
                        } else {
                            onOpenNode(node.name)
                        }
                    },
                    onLongPress = { onOpenNode(node.name) },
                    onFavorite = { repo.toggleFavorite(node.name) },
                    onMeasure = { scope.launch { repo.measure(node.name) } },
                    modifier = Modifier.enterUp(index),
                )
            }
        }

        item(key = "tail") {
            Spacer(modifier = Modifier.height(32.dp))
        }
    }
}

@Composable
private fun HomeHeader(
    testing: Boolean,
    onRefresh: () -> Unit,
    onTest: () -> Unit,
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "精灵VPN",
            style = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = t.textPrimary),
            modifier = Modifier.weight(1f),
        )
        DarkIconButton(
            icon = RioluIcons.refresh,
            description = "刷新",
            tint = t.textSecondary,
            onClick = onRefresh,
        )
        DarkIconButton(
            icon = RioluIcons.speed,
            description = "测速",
            tint = if (testing) t.progressColor else t.textSecondary,
            onClick = onTest,
        )
    }
}

@Composable
private fun HomeSectionTitle(text: String) {
    val t = LocalTokens.current
    Text(
        text = text,
        style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = t.textPrimary),
        modifier = Modifier.padding(top = 8.dp),
    )
}

/** 连接主卡：连接环承担状态，按钮只用反色，异常时图标与文案同时出现 */
@Composable
private fun ConnectionCard(
    status: VpnStatus,
    node: NodeInfo?,
    delay: Int?,
    speed: Speed,
    onToggle: () -> Unit,
) {
    val t = LocalTokens.current
    val connected = status is VpnStatus.Connected
    val connecting = status is VpnStatus.Connecting
    val failed = status is VpnStatus.Failed

    val title = when (status) {
        is VpnStatus.Connected -> "已连接"
        is VpnStatus.Connecting -> "正在连接"
        is VpnStatus.Failed -> "连接失败"
        VpnStatus.Disconnected -> "未连接"
    }
    val subtitle = when (status) {
        is VpnStatus.Failed -> status.message
        is VpnStatus.Connected -> if (speed.up + speed.down > 0) {
            "↑ ${formatSpeed(speed.up)} · ↓ ${formatSpeed(speed.down)}"
        } else {
            node?.displayName ?: "已建立隧道"
        }
        else -> node?.displayName ?: "在下方选择一个节点"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(t.bgSurface)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ConnectRing(status = status, onClick = onToggle)
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = title,
            style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = t.textPrimary),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = subtitle,
            style = TextStyle(fontSize = 13.sp, color = t.textSecondary),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            DelayTierBar(delay = delay)
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (delay == null) "未测速" else "${delay}ms",
                style = if (delay == null) {
                    delayStyle(t).copy(color = t.textTertiary)
                } else {
                    delayStyle(t)
                },
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        ConnectButton(
            connected = connected,
            connecting = connecting,
            failed = failed,
            onClick = onToggle,
        )
    }
}

/** 连接环：未连接灰环，连接中进度色旋转呼吸，已连接成功色环，失败危险色环 */
@Composable
private fun ConnectRing(
    status: VpnStatus,
    onClick: () -> Unit,
) {
    val t = LocalTokens.current
    val connecting = status is VpnStatus.Connecting
    val ringColor = when (status) {
        is VpnStatus.Connected -> t.successColor
        is VpnStatus.Connecting -> t.progressColor
        is VpnStatus.Failed -> t.dangerColor
        VpnStatus.Disconnected -> t.borderStrong
    }

    val spin: Float
    val breathe: Float
    if (connecting) {
        val transition = rememberInfiniteTransition(label = "connectRing")
        spin = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
            label = "spin",
        ).value
        breathe = transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "breathe",
        ).value
    } else {
        spin = 0f
        breathe = 1f
    }

    Box(
        modifier = Modifier
            .size(132.dp)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        if (status is VpnStatus.Connected) {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .clip(CircleShape)
                    .background(t.status.successFill),
            )
        }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 3.dp.toPx()
            val diameter = size.minDimension - stroke
            val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
            val arcSize = Size(diameter, diameter)
            drawArc(
                color = t.divider,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke),
            )
            if (connecting) {
                drawArc(
                    color = ringColor.copy(alpha = breathe),
                    startAngle = spin,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            } else {
                drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke),
                )
            }
        }
        Icon(
            imageVector = if (status is VpnStatus.Failed) RioluIcons.warning else RioluIcons.power,
            contentDescription = null,
            tint = when (status) {
                is VpnStatus.Failed -> t.dangerColor
                VpnStatus.Disconnected -> t.textSecondary
                else -> t.textPrimary
            },
            modifier = Modifier.size(40.dp),
        )
    }
}

/** 主连接按钮：暗色下冷白底黑字，连接态改为描边，不整块填充状态色 */
@Composable
private fun ConnectButton(
    connected: Boolean,
    connecting: Boolean,
    failed: Boolean,
    onClick: () -> Unit,
) {
    val t = LocalTokens.current
    val label = when {
        connected -> "断开"
        connecting -> "正在连接"
        failed -> "重试"
        else -> "连接"
    }
    val filled = !connected
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(CircleShape)
            .background(if (filled) t.textPrimary else Color.Transparent)
            .then(
                if (filled) Modifier else Modifier.border(1.dp, t.borderStrong, CircleShape),
            )
            .clickable(enabled = !connecting, onClick = onClick)
            .alpha(if (connecting) 0.5f else 1f),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = if (filled) t.textInverse else t.textPrimary,
            ),
        )
    }
}

/** 套餐余量：剩余流量、已用比例、套餐名与到期时间，数据与门户保持同步 */
@Composable
private fun PlanCard(
    user: UserSummary?,
    refreshing: Boolean,
    updatedAt: Long,
    onRefresh: () -> Unit,
) {
    val t = LocalTokens.current
    val used = user?.usedGb.toTrafficGb()
    val total = user?.totalGb.toTrafficGb()
    val known = used != null && total != null && total > 0
    val remaining = if (known) (total!! - used!!).coerceAtLeast(0.0) else null
    val fraction = if (known) (used!! / total!!).coerceIn(0.0, 1.0).toFloat() else 0f
    val low = known && remaining != null && remaining / total!! < 0.1

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(t.bgSurface)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "剩余流量",
                style = TextStyle(fontSize = 13.sp, color = t.textSecondary),
                modifier = Modifier.weight(1f),
            )
            DarkIconButton(
                icon = RioluIcons.refresh,
                description = "刷新套餐余量",
                tint = if (refreshing) t.progressColor else t.textSecondary,
                onClick = onRefresh,
                size = 32.dp,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = if (remaining != null) formatGb(remaining) else "—",
                style = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.SemiBold, color = t.textPrimary),
            )
            Text(
                text = if (known) " / ${formatGb(total!!)} GB" else " GB",
                style = TextStyle(fontSize = 14.sp, color = t.textSecondary),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp),
            color = if (low) t.warningColor else t.textPrimary,
            trackColor = t.divider,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = when {
                    user == null -> "套餐信息读取中"
                    remaining == null -> "套餐流量未知"
                    remaining <= 0 -> "流量已用尽"
                    else -> "已用 ${formatGb(used!!)} GB"
                },
                style = TextStyle(fontSize = 13.sp, color = t.textPrimary),
                modifier = Modifier.weight(1f),
            )
            Text(
                text = expiryText(user),
                style = TextStyle(fontSize = 12.sp, color = t.textTertiary),
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = planCaption(user, updatedAt),
            style = TextStyle(fontSize = 12.sp, color = t.textTertiary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 套餐名与最近一次同步时间 */
private fun planCaption(user: UserSummary?, updatedAt: Long): String {
    val plan = user?.plan?.trim().orEmpty()
    val time = if (updatedAt > 0L) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(updatedAt))
    } else {
        ""
    }
    return when {
        plan.isNotEmpty() && time.isNotEmpty() -> "$plan · $time 同步"
        plan.isNotEmpty() -> plan
        time.isNotEmpty() -> "$time 同步"
        else -> "—"
    }
}

private fun expiryText(user: UserSummary?): String {
    val raw = user?.expiredAt?.trim().orEmpty()
    return if (raw.isEmpty() || raw == "-") "不限时" else "到期 $raw"
}

@Composable
private fun HomeEmptyState(title: String, description: String) {
    val t = LocalTokens.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, color = t.textPrimary),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = description,
            style = TextStyle(fontSize = 13.sp, color = t.textSecondary),
        )
    }
}
