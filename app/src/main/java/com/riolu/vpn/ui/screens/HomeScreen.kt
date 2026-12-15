package com.riolu.vpn.ui.screens

import com.riolu.vpn.ui.components.HideBottomBar
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.RioluTopBar
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.core.model.FlowRecord
import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.ui.AppCatalog
import com.riolu.vpn.data.Repository
import com.riolu.vpn.core.model.Speed
import com.riolu.vpn.core.model.TestProgress
import com.riolu.vpn.core.model.UserSummary
import com.riolu.vpn.core.model.VpnStatus
import com.riolu.vpn.core.model.formatGb
import com.riolu.vpn.core.model.toTrafficGb
import com.riolu.vpn.ui.enterUp
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluMetric
import com.riolu.vpn.ui.components.RioluSegmented
import com.riolu.vpn.ui.components.RioluTag
import com.riolu.vpn.ui.reconnectVpn
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.relativeTime
import com.riolu.vpn.ui.rememberVpnConnector
import com.riolu.vpn.ui.stopVpn
import com.riolu.vpn.ui.switchVpnNode
import com.riolu.vpn.ui.vm.HomeViewModel
import com.riolu.vpn.ui.theme.LocalFontScale
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.progressColor
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.ui.theme.warningColor
import com.riolu.vpn.vpn.AppRouting
import com.riolu.vpn.vpn.AppRoutingMode
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.riolu.vpn.core.model.formatSpeed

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
    onOpenRouting: () -> Unit,
    onOpenUsage: () -> Unit,
    isGuest: Boolean = false,
    onLogin: (() -> Unit)? = null,
) {
    val t = LocalTokens.current
    // T05：21 处 collectAsState 聚合为单一 HomeUiState，交互与视觉零变化
    val vm: HomeViewModel = viewModel(factory = HomeViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    val user = state.user
    val nodes = state.nodes
    val status = state.status
    val selected = state.selected
    val delays = state.delays
    val timeouts = state.timeouts
    val measuring = state.measuringNames
    val favorites = state.favorites
    val speed = state.speed
    val testing = state.testing
    val testProgress = state.testProgress
    val flowRecords = state.flowRecords
    val planRefreshing = state.planRefreshing
    val planUpdatedAt = state.planUpdatedAt
    val routingMode = state.routingMode
    val routingAllowed = state.routingAllowed
    val routingDenied = state.routingDenied
    val subscribedAt = state.subscribedAt
    val busy = state.busy
    val lastError = state.lastError
    val context = LocalContext.current
    val connect = rememberVpnConnector(repo)
    var subscriptionOpen by rememberSaveable { mutableStateOf(false) }
    HideBottomBar(subscriptionOpen)

    val currentNode = remember(nodes, selected) { nodes.firstOrNull { it.name == selected } }
    val routingSummary = AppRouting.summary(routingMode, routingAllowed, routingDenied)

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

    // 游客模式没有登录，先提示登录；已登录时按原有路径连接或挑最优节点
    val onToggleConnect: () -> Unit = {
        when {
            isGuest -> vm.postNotice("请先登录账号后再连接")
            status is VpnStatus.Connected -> context.stopVpn()
            selected != null -> connect(selected)
            else -> vm.pickBestAndConnect(connect)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bgBase),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            RioluTopBar(
                title = "精灵VPN",
                help = HomeHelp,
                actions = {
                    DarkIconButton(
                        icon = RioluIcons.refresh,
                        description = "刷新",
                        tint = t.textSecondary,
                        onClick = { vm.refreshAll() },
                    )
                    DarkIconButton(
                        icon = RioluIcons.speed,
                        description = "测速",
                        tint = if (testing) t.progressColor else t.textSecondary,
                        onClick = { vm.measureAll() },
                    )
                },
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f),
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = 4.dp,
                    bottom = 16.dp + LocalBarReserve.current,
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "cards") {
                    HomeCardPager(
                        status = status,
                        node = currentNode,
                        delay = selected?.let { delays[it] },
                        speed = speed,
                        progress = testProgress,
                        onToggle = onToggleConnect,
                        routingMode = routingMode,
                        routingSummary = routingSummary,
                        allowed = routingAllowed,
                        denied = routingDenied,
                        connectedNode = (status as? VpnStatus.Connected)?.node,
                        records = flowRecords,
                        onOpenUsage = onOpenUsage,
                        onModeChange = { mode ->
                            vm.saveRouting(mode, routingAllowed, routingDenied)
                            val live = status as? VpnStatus.Connected
                            if (live != null) {
                                context.reconnectVpn(live.node)
                                vm.postNotice("分流已改为「${mode.title}」，正在重建隧道")
                            } else {
                                vm.postNotice("分流已改为「${mode.title}」，连接时生效")
                            }
                        },
                        onManage = onOpenRouting,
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
                        syncing = busy,
                        nodeCount = nodes.size,
                        subscribedAt = subscribedAt,
                        onSync = { vm.syncAccountAndSubscription() },
                        onOpenSubscription = { subscriptionOpen = true },
                        guest = isGuest,
                        onLogin = onLogin,
                    )
                }

                item(key = "recommendTitle") {
                    HomeSectionTitle(text = "推荐节点")
                }

                if (recommended.isEmpty()) {
                    item(key = "empty") {
                        if (isGuest) {
                            HomeEmptyState(
                                title = "登录后同步订阅节点",
                                description = "登录账号后自动读取订阅里的节点",
                                actionText = "去登录",
                                onAction = onLogin,
                            )
                        } else {
                            HomeEmptyState(
                                title = if (lastError != null) "节点读取失败" else "还没有节点",
                                description = lastError ?: "点右上角刷新，重新读取订阅里的节点",
                            )
                        }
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
                                    vm.markSelected(node.name)
                                    switchingNode = node.name
                                    context.switchVpnNode(node.name)
                                    vm.postNotice("正在切换到 ${node.displayName}")
                                } else {
                                    onOpenNode(node.name)
                                }
                            },
                            onLongPress = { onOpenNode(node.name) },
                            onFavorite = { vm.toggleFavorite(node.name) },
                            onMeasure = { vm.measure(node.name) },
                            modifier = Modifier.enterUp(index),
                        )
                    }
                }

                item(key = "tail") {
                    Spacer(modifier = Modifier.height(32.dp))
                }
            }
        }

        if (subscriptionOpen) {
            NodeSubscriptionSheet(
                repo = repo,
                onDismiss = { subscriptionOpen = false },
                onLogin = onLogin,
            )
        }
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
    progress: TestProgress?,
    onToggle: () -> Unit,
    routingLabel: String,
    onOpenRouting: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val connected = status is VpnStatus.Connected
    val connecting = status is VpnStatus.Connecting
    val failed = status is VpnStatus.Failed
    // 测速只在未连接时占据卡片主位：已连接时的自动测速不该盖掉连接状态
    val measuring = progress != null && !connected

    val title = when {
        measuring -> "正在测速"
        status is VpnStatus.Connected -> "已连接"
        status is VpnStatus.Connecting -> "正在连接"
        status is VpnStatus.Failed -> "连接失败"
        else -> "未连接"
    }
    val subtitle = when {
        measuring -> "已测 ${progress!!.done} / ${progress.total} 个节点，选延迟最低的连接"
        status is VpnStatus.Failed -> status.message
        status is VpnStatus.Connected -> if (speed.up + speed.down > 0) {
            "上行 ${formatSpeed(speed.up)} · 下行 ${formatSpeed(speed.down)}"
        } else {
            node?.displayName ?: "已建立隧道"
        }
        else -> node?.displayName ?: "在下方选择一个节点"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(20.dp))
            .background(t.bgSurface)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ConnectRing(status = status, busy = measuring, onClick = onToggle)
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
        if (measuring) {
            TestProgressRow(progress = progress!!)
        } else {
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
        }
        Spacer(modifier = Modifier.height(16.dp))
        ConnectButton(
            connected = connected,
            connecting = connecting,
            failed = failed,
            measuring = measuring,
            onClick = onToggle,
        )
        Spacer(modifier = Modifier.height(10.dp))
        // 分应用入口留在这里：不必滑到第二张卡也能知道当前分流并进去改
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .clickable { onOpenRouting() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "分应用 · $routingLabel",
                style = TextStyle(fontSize = 12.sp, color = t.textSecondary),
                maxLines = 1,
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = RioluIcons.chevronRight,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

/**
 * 测速进度：一条细进度条加百分比，替代延迟档位条出现在同一位置，
 * 让卡片在测速期间高度与其它状态一致，不会跳一下。
 */
@Composable
private fun TestProgressRow(progress: TestProgress) {
    val t = LocalTokens.current
    val target = progress.fraction
    val shown by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(280, easing = FastOutSlowInEasing),
        label = "testProgress",
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .width(160.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(t.divider),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(shown)
                    .clip(CircleShape)
                    .background(t.progressColor),
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "${(target * 100).toInt()}%",
            style = delayStyle(t).copy(color = t.textTertiary),
        )
    }
}

/** 连接环：未连接灰环，连接或测速中进度色旋转呼吸，已连接成功色环，失败危险色环 */
@Composable
private fun ConnectRing(
    status: VpnStatus,
    busy: Boolean = false,
    onClick: () -> Unit,
) {
    val t = LocalTokens.current
    val connecting = status is VpnStatus.Connecting
    val active = connecting || busy
    // 颜色与形态都走过渡：旋转弧淡出、整环淡入，进度色到成功色渐变，不硬切
    val targetColor = when {
        active -> t.progressColor
        status is VpnStatus.Connected -> t.successColor
        status is VpnStatus.Failed -> t.dangerColor
        else -> t.borderStrong
    }
    val ringColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(STATUS_TRANSITION_MILLIS, easing = FastOutSlowInEasing),
        label = "ringColor",
    )
    val activeWeight by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(STATUS_TRANSITION_MILLIS, easing = FastOutSlowInEasing),
        label = "ringActive",
    )
    val fillWeight by animateFloatAsState(
        targetValue = if (status is VpnStatus.Connected) 1f else 0f,
        animationSpec = tween(STATUS_TRANSITION_MILLIS, easing = FastOutSlowInEasing),
        label = "ringFill",
    )

    // 旋转与呼吸常驻运行，只在可见时体现，省一次动画控制器的启停抖动
    val transition = rememberInfiniteTransition(label = "connectRing")
    val spin = transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
        label = "spin",
    ).value
    val breathe = transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breathe",
    ).value

    Box(
        modifier = Modifier
            .size(132.dp)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        if (fillWeight > 0f) {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .clip(CircleShape)
                    .background(t.status.successFill.copy(alpha = t.status.successFill.alpha * fillWeight)),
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
            // 静止态整环：进入连接或测速时淡出
            if (activeWeight < 1f) {
                drawArc(
                    color = ringColor.copy(alpha = (1f - activeWeight) * ringColor.alpha),
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke),
                )
            }
            // 进行态旋转弧：连接成功时随颜色渐变一起淡出，交回绿色整环
            if (activeWeight > 0f) {
                drawArc(
                    color = ringColor.copy(alpha = breathe * activeWeight),
                    startAngle = spin,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        Icon(
            imageVector = when {
                busy -> RioluIcons.speed
                status is VpnStatus.Failed -> RioluIcons.warning
                else -> RioluIcons.power
            },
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

/** 卡片状态切换的过渡时长：颜色、形态都按这个节奏走，快慢一致 */
private const val STATUS_TRANSITION_MILLIS = 460

/** 主连接按钮：暗色下冷白底黑字，连接态改为描边，不整块填充状态色 */
@Composable
private fun ConnectButton(
    connected: Boolean,
    connecting: Boolean,
    failed: Boolean,
    measuring: Boolean,
    onClick: () -> Unit,
) {
    val t = LocalTokens.current
    val label = when {
        measuring -> "测速中"
        connected -> "断开"
        connecting -> "正在连接"
        failed -> "重试"
        else -> "连接"
    }
    val filled = !connected
    val disabled = connecting || measuring
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(CircleShape)
            .background(if (filled) t.textPrimary else Color.Transparent)
            .then(
                if (filled) Modifier else Modifier.border(1.dp, t.borderStrong, CircleShape),
            )
            .clickable(enabled = !disabled, onClick = onClick)
            .alpha(if (disabled) 0.5f else 1f),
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

/**
 * 套餐余量：剩余流量、已用比例、套餐名与到期时间。
 *
 * 卡片同时承担同步入口：右上「同步」一次刷新套餐与节点订阅，
 * 底部一行只放订阅状态，点整行才进地址与凭证详情。
 */
@Composable
private fun PlanCard(
    user: UserSummary?,
    refreshing: Boolean,
    updatedAt: Long,
    syncing: Boolean,
    nodeCount: Int,
    subscribedAt: Long,
    onSync: () -> Unit,
    onOpenSubscription: () -> Unit,
    guest: Boolean = false,
    onLogin: (() -> Unit)? = null,
) {
    val t = LocalTokens.current
    val used = user?.usedGb.toTrafficGb()
    val total = user?.totalGb.toTrafficGb()
    val known = used != null && total != null && total > 0
    val remaining = if (known) (total!! - used!!).coerceAtLeast(0.0) else null
    val fraction = if (known) (used!! / total!!).coerceIn(0.0, 1.0).toFloat() else 0f
    val low = known && remaining != null && remaining / total!! < 0.1
    val working = syncing || refreshing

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
            SyncChip(
                working = working,
                guest = guest,
                onClick = if (guest) (onLogin ?: {}) else onSync,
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
                    guest -> "登录后查看套餐余量"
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
            text = if (guest) "登录后自动同步套餐与订阅" else planCaption(user, updatedAt),
            style = TextStyle(fontSize = 12.sp, color = t.textTertiary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = t.divider, thickness = 1.dp)
        Spacer(modifier = Modifier.height(12.dp))

        val subscriptionInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(
                    interactionSource = subscriptionInteraction,
                    indication = null,
                    onClick = if (guest) (onLogin ?: {}) else onOpenSubscription,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "节点订阅",
                    style = TextStyle(fontSize = 13.sp, color = t.textPrimary),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = when {
                        guest -> "登录后同步"
                        nodeCount == 0 -> "还没拉取"
                        subscribedAt > 0L -> "$nodeCount 个 · ${relativeTime(subscribedAt)}更新"
                        else -> "$nodeCount 个"
                    },
                    style = TextStyle(fontSize = 12.sp, color = t.textTertiary),
                )
            }
            Icon(
                imageVector = RioluIcons.chevronRight,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** 同步胶囊：文字随状态变，不做旋转图标，避免整卡注意力被吸走 */
@Composable
private fun SyncChip(working: Boolean, guest: Boolean = false, onClick: () -> Unit) {
    val t = LocalTokens.current
    Box(
        modifier = Modifier
            .height(28.dp)
            .clip(CircleShape)
            .border(1.dp, if (working) t.divider else t.borderStrong, CircleShape)
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                enabled = !working,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = when {
                guest -> "登录"
                working -> "同步中"
                else -> "同步"
            },
            style = TextStyle(fontSize = 12.sp, color = if (working) t.textTertiary else t.textPrimary),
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
private fun HomeEmptyState(
    title: String,
    description: String,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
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
        if (actionText != null && onAction != null) {
            Spacer(modifier = Modifier.height(16.dp))
            RioluButton(
                text = actionText,
                onClick = onAction,
                style = RioluButtonStyle.Secondary,
            )
        }
    }
}


/**
 * 首页操作卡：连接与代理隧道并排，左右滑动切换。
 *
 * 卡片右边缘露下一张一截，配合底部圆点，滑一下就到代理隧道；
 * 两张卡高度取同一个槽位，滑到哪张都是同样的观感。
 */
@Composable
private fun HomeCardPager(
    status: VpnStatus,
    node: NodeInfo?,
    delay: Int?,
    speed: Speed,
    progress: TestProgress?,
    onToggle: () -> Unit,
    routingMode: AppRoutingMode,
    routingSummary: String,
    allowed: Set<String>,
    denied: Set<String>,
    connectedNode: String?,
    onModeChange: (AppRoutingMode) -> Unit,
    onManage: () -> Unit,
    records: List<FlowRecord>,
    onOpenUsage: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(pageCount = { 3 })
    // 字号可调，卡片高度跟着放大，避免大字时把内容挤掉
    val scale = LocalFontScale.current.factor.coerceIn(0.9f, 1.15f)
    val cardHeight: Dp = (384 * scale).dp

    Column(modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val pageWidth = maxWidth - 28.dp
            HorizontalPager(
                state = pager,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(cardHeight),
                pageSize = PageSize.Fixed(pageWidth),
                pageSpacing = 12.dp,
            ) { index ->
                when (index) {
                    0 -> ConnectionCard(
                        status = status,
                        node = node,
                        delay = delay,
                        speed = speed,
                        progress = progress,
                        onToggle = onToggle,
                        routingLabel = routingSummary,
                        onOpenRouting = onManage,
                    )
                    1 -> TunnelCard(
                        mode = routingMode,
                        allowed = allowed,
                        denied = denied,
                        connected = connectedNode != null,
                        onModeChange = onModeChange,
                        onManage = onManage,
                    )
                    else -> UsageCard(records = records, onOpenAll = onOpenUsage)
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        PagerDots(
            count = 3,
            current = pager.currentPage,
            onSelect = { scope.launch { pager.animateScrollToPage(it) } },
        )
    }
}

/** 分页圆点：当前页拉长，其余收成小圆点，点击直接切页 */
@Composable
private fun PagerDots(count: Int, current: Int, onSelect: (Int) -> Unit) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { index ->
            val active = index == current
            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .size(width = if (active) 16.dp else 6.dp, height = 6.dp)
                    .clip(CircleShape)
                    .background(if (active) t.textPrimary else t.textTertiary.copy(alpha = 0.35f))
                    .clickable { onSelect(index) },
            )
        }
    }
}

/**
 * 代理隧道卡：当前分流结论放最大，模式就地可改，应用名单进二级页挑。
 *
 * 模式改动会重建隧道，所以由调用方直接重连，不做「改一下断一次」的手动确认。
 */
@Composable
private fun TunnelCard(
    mode: AppRoutingMode,
    allowed: Set<String>,
    denied: Set<String>,
    connected: Boolean,
    onModeChange: (AppRoutingMode) -> Unit,
    onManage: () -> Unit,
) {
    val t = LocalTokens.current
    val count = if (mode == AppRoutingMode.Deny) denied.size else allowed.size
    val headline = when (mode) {
        AppRoutingMode.Global -> "所有应用走隧道"
        AppRoutingMode.Allow -> if (count == 0) "还没选择应用" else "仅 $count 个应用走隧道"
        AppRoutingMode.Deny -> if (count == 0) "还没排除应用" else "排除 $count 个应用"
    }
    val note = when (mode) {
        AppRoutingMode.Global -> "开关一开，全部流量都进隧道"
        AppRoutingMode.Allow -> "清单外的应用照常用手机网络"
        AppRoutingMode.Deny -> "被排除的应用照常用手机网络"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(20.dp))
            .background(t.bgSurface)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "代理隧道",
                style = RioluType.headline,
                color = t.textPrimary,
            )
            Spacer(modifier = Modifier.weight(1f))
            RioluTag(
                text = if (connected) "生效中" else "未连接",
                modifier = Modifier,
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = headline,
            style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = t.textPrimary),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = note,
            style = TextStyle(fontSize = 13.sp, color = t.textSecondary),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(12.dp))
        SelectedAppsStrip(
            mode = mode,
            packages = if (mode == AppRoutingMode.Deny) denied else allowed,
            onManage = onManage,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.height(12.dp))
        RioluSegmented(
            options = AppRoutingMode.entries.map { it.title },
            selectedIndex = AppRoutingMode.entries.indexOf(mode),
            onSelect = { onModeChange(AppRoutingMode.entries[it]) },
        )
        Spacer(modifier = Modifier.height(12.dp))
        RioluButton(
            text = "选择应用",
            onClick = onManage,
            modifier = Modifier.fillMaxWidth(),
            style = RioluButtonStyle.Secondary,
        )
    }
}

/**
 * 卡片中段的已选应用：可上下滑动的小列表，一眼看到清单里到底有谁。
 *
 * 名单只存包名，这里按包名补显示名与图标；读不到就退回包名，
 * 单个应用卸载后不会让整块空掉。点一下进二级页调整。
 */
@Composable
private fun SelectedAppsStrip(
    mode: AppRoutingMode,
    packages: Set<String>,
    onManage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val context = LocalContext.current
    val sorted = remember(packages) { packages.sorted() }
    val labels by produceState(emptyMap<String, String>(), sorted) {
        value = if (sorted.isEmpty()) emptyMap() else AppCatalog.labels(context, sorted)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(t.bgFill)
            .clickable(onClick = onManage),
    ) {
        when {
            mode == AppRoutingMode.Global -> StrippedHint("全局模式下所有应用都走隧道，无需挑选")
            sorted.isEmpty() -> StrippedHint(
                if (mode == AppRoutingMode.Allow) "还没选应用，点这里挑几个" else "还没排除应用，点这里挑几个",
            )
            else -> Column(modifier = Modifier.fillMaxSize()) {
                if (sorted.size > 3) {
                    Text(
                        text = "上下滑动查看 ${sorted.size} 个",
                        style = TextStyle(fontSize = 11.sp, color = t.textTertiary),
                        modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 12.dp),
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = if (sorted.size > 3) 4.dp else 8.dp,
                        bottom = 8.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(sorted, key = { it }) { packageName ->
                        SelectedAppRow(
                            packageName = packageName,
                            label = labels[packageName] ?: packageName,
                        )
                    }
                }
            }
        }
    }
}

/** 名单里的一行：小图标加名字，名字过长省略 */
@Composable
private fun SelectedAppRow(packageName: String, label: String) {
    val t = LocalTokens.current
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, packageName) {
        value = AppCatalog.icon(context, packageName)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        val image = icon
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                modifier = Modifier
                    .size(18.dp)
                    .clip(RoundedCornerShape(5.dp)),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(t.bgSurface),
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = TextStyle(fontSize = 12.sp, color = t.textSecondary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 名单为空或全局模式时的一句说明，居中铺满整块 */
@Composable
private fun StrippedHint(text: String) {
    val t = LocalTokens.current
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = TextStyle(fontSize = 12.sp, color = t.textTertiary),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

/**
 * 使用记录卡：最近几条扣费明细摊在首页，看一眼就知道今天用了多少。
 *
 * 只放最近三条，更多记录交给整页；整张卡可点，和「查看全部」是同一个去处。
 */
@Composable
private fun UsageCard(
    records: List<FlowRecord>,
    onOpenAll: () -> Unit,
) {
    val t = LocalTokens.current
    val recent = remember(records) { records.take(3) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(20.dp))
            .background(t.bgSurface)
            .clickable(onClick = onOpenAll)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text = "使用记录", style = RioluType.headline, color = t.textPrimary)
            Spacer(modifier = Modifier.weight(1f))
            RioluTag(text = if (records.isEmpty()) "暂无" else "${records.size} 条")
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (recent.isEmpty()) "连上节点用一会儿，这里会出现每次的扣费明细" else "最近三次的上下行与合计",
            style = RioluType.caption,
            color = t.textSecondary,
            maxLines = 2,
        )
        Spacer(modifier = Modifier.height(14.dp))

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            recent.forEach { record ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = record.date,
                            style = RioluType.bodyStrong,
                            color = t.textPrimary,
                            maxLines = 1,
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            RioluMetric(icon = RioluIcons.upload, text = record.upload)
                            RioluMetric(icon = RioluIcons.download, text = record.download)
                        }
                    }
                    Text(
                        text = record.total,
                        style = RioluType.label,
                        color = t.textPrimary,
                        maxLines = 1,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.weight(1f))
        RioluButton(
            text = if (records.isEmpty()) "看看怎么用" else "查看全部记录",
            onClick = onOpenAll,
            modifier = Modifier.fillMaxWidth(),
            style = RioluButtonStyle.Secondary,
        )
    }
}

private val HomeHelp = HelpContent(
    title = "首页",
    sections = listOf(
        HelpSection(
            heading = "连接与分流",
            body = "点连接按钮即可开始或断开隧道。左右滑动顶部卡片可切换连接、分应用代理与使用记录；连接中改动分流模式会重建隧道，节点保持不变。",
        ),
        HelpSection(
            heading = "套餐余量",
            body = "登录后显示剩余流量、到期时间与套餐名。「同步」会同时刷新套餐与节点订阅。",
        ),
        HelpSection(
            heading = "推荐节点",
            body = "只列出最值得用的几个节点，按在线状态与延迟排序，完整列表在节点页。",
        ),
        HelpSection(
            heading = "游客模式",
            body = "未登录时不会同步套餐与节点，登录账号后自动恢复。",
        ),
    ),
)
