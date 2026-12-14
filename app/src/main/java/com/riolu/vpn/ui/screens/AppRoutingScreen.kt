package com.riolu.vpn.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.riolu.vpn.data.Repository
import com.riolu.vpn.data.VpnStatus
import com.riolu.vpn.ui.AppCatalog
import com.riolu.vpn.ui.AppEntry
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluChip
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluIconButton
import com.riolu.vpn.ui.components.RioluSegmented
import com.riolu.vpn.ui.components.RioluTextField
import com.riolu.vpn.ui.components.ScreenHeader
import com.riolu.vpn.ui.components.ScreenPadding
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.reconnectVpn
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.vpn.AppRoutingMode
import com.riolu.vpn.vpn.RioluVpnService

/**
 * 分应用代理设置。
 *
 * 顶部先选模式，选定「仅选定 / 排除选定」后才出应用列表；
 * 勾选只是编辑态，点底部保存才落盘，避免每勾一下就把隧道重建一次。
 */
@Composable
internal fun AppRoutingScreen(repo: Repository, onBack: () -> Unit) {
    val t = LocalTokens.current
    val context = LocalContext.current
    val status by RioluVpnService.statusFlow.collectAsState()
    val mode by repo.routingMode.collectAsState()
    val savedAllow by repo.routingAllowed.collectAsState()
    val savedDeny by repo.routingDenied.collectAsState()

    var edit by remember(mode) { mutableStateOf(mode) }
    var allow by remember(savedAllow) { mutableStateOf(savedAllow) }
    var deny by remember(savedDeny) { mutableStateOf(savedDeny) }
    var keyword by remember { mutableStateOf("") }
    var userOnly by remember { mutableStateOf(false) }

    var entries by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        entries = AppCatalog.entries(context)
        loading = false
    }

    val dirty = edit != mode || allow != savedAllow || deny != savedDeny
    val chosen = if (edit == AppRoutingMode.Deny) deny else allow
    val visible = remember(entries, keyword, userOnly) {
        entries.filter { entry ->
            (!userOnly || !entry.system) &&
                (keyword.isBlank() ||
                    entry.label.contains(keyword, ignoreCase = true) ||
                    entry.packageName.contains(keyword, ignoreCase = true))
        }
    }

    fun toggle(pkg: String) {
        if (edit == AppRoutingMode.Deny) {
            deny = if (pkg in deny) deny - pkg else deny + pkg
        } else {
            allow = if (pkg in allow) allow - pkg else allow + pkg
        }
    }

    fun save() {
        repo.saveRouting(edit, allow, deny)
        val connected = status as? VpnStatus.Connected
        if (connected != null) {
            context.reconnectVpn(connected.node)
            repo.postNotice("已保存，正在重建隧道")
        } else {
            repo.postNotice("已保存，下次连接时生效")
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ScreenHeader(
            title = "分应用代理",
            leading = {
                RioluIconButton(
                    icon = RioluIcons.back,
                    contentDescription = "返回",
                    onClick = onBack,
                )
            },
        )

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(
                start = ScreenPadding,
                end = ScreenPadding,
                top = 4.dp,
                bottom = 24.dp + LocalBarReserve.current,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "mode") {
                Column {
                    RioluSegmented(
                        options = AppRoutingMode.entries.map { it.title },
                        selectedIndex = AppRoutingMode.entries.indexOf(edit),
                        onSelect = { edit = AppRoutingMode.entries[it] },
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    Text(
                        text = edit.summary,
                        style = RioluType.body,
                        color = t.textSecondary,
                    )
                }
            }

            if (edit == AppRoutingMode.Global) {
                item(key = "globalHint") {
                    RioluCard {
                        Column(modifier = Modifier.padding(RioluSpace.md)) {
                            Text(
                                text = "现在所有应用的数据都会进入隧道",
                                style = RioluType.headline,
                                color = t.textPrimary,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "想只让某几个应用走隧道，选「仅选定」；想给银行、支付这类应用放行，选「排除选定」。",
                                style = RioluType.caption,
                                color = t.textSecondary,
                            )
                        }
                    }
                }
            } else {
                item(key = "search") {
                    RioluTextField(
                        value = keyword,
                        onValueChange = { keyword = it },
                        placeholder = "搜索应用名称或包名",
                    )
                }

                item(key = "count") {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RioluChip(
                                text = "只看用户应用",
                                selected = userOnly,
                                onClick = { userOnly = !userOnly },
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            if (chosen.isNotEmpty()) {
                                Text(
                                    text = "清空",
                                    style = RioluType.caption,
                                    color = t.textSecondary,
                                    modifier = Modifier
                                        .clip(RioluShape.pill)
                                        .clickable {
                                            if (edit == AppRoutingMode.Deny) {
                                                deny = emptySet()
                                            } else {
                                                allow = emptySet()
                                            }
                                        }
                                        .padding(horizontal = RioluSpace.xs, vertical = 6.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (loading) {
                                "正在读取应用列表…"
                            } else {
                                "已选 ${chosen.size} 个 / 共 ${entries.size} 个，含系统组件"
                            },
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                    }
                }

                items(visible, key = { it.packageName }) { entry ->
                    AppRow(
                        entry = entry,
                        checked = entry.packageName in chosen,
                        onToggle = { toggle(entry.packageName) },
                    )
                }

                if (!loading && visible.isEmpty()) {
                    item(key = "emptyApps") {
                        Text(
                            text = "没有匹配的应用，换个关键词试试",
                            style = RioluType.caption,
                            color = t.textTertiary,
                            modifier = Modifier.padding(vertical = RioluSpace.md),
                        )
                    }
                }

                item(key = "tailNote") {
                    Column {
                        RioluDivider()
                        Spacer(modifier = Modifier.height(RioluSpace.sm))
                        Text(
                            text = "进入隧道的应用仍按订阅里的规则分流，国内站点照常直连。",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "改动名单会重建隧道，正在连接时会短暂断流。",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "系统组件也在列表内，勾选后它们的流量同样进隧道，可能影响推送与系统服务，谨慎勾选。",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                    }
                }
            }
        }

        if (dirty) {
            Column(modifier = Modifier.fillMaxWidth().background(t.bgSurface)) {
                RioluDivider()
                Box(
                    modifier = Modifier.padding(
                        start = ScreenPadding,
                        end = ScreenPadding,
                        top = 10.dp,
                        bottom = 10.dp + LocalBarReserve.current,
                    ),
                ) {
                    val needPick = edit != AppRoutingMode.Global && chosen.isEmpty()
                    RioluButton(
                        text = when {
                            needPick -> "先选一个应用"
                            status is VpnStatus.Connected -> "保存并重连"
                            else -> "保存"
                        },
                        onClick = { save() },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !needPick,
                    )
                }
            }
        }
    }
}

@Composable
private fun AppRow(entry: AppEntry, checked: Boolean, onToggle: () -> Unit) {
    val t = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RioluShape.card)
            .clickable(interactionSource = interaction, indication = null) { onToggle() }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(packageName = entry.packageName, size = 38.dp)
        Spacer(modifier = Modifier.width(RioluSpace.sm))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.label,
                    style = RioluType.body,
                    color = t.textPrimary,
                    maxLines = 1,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (entry.system) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "系统",
                        style = RioluType.footnote,
                        color = t.textTertiary,
                    )
                }
            }
            Text(
                text = entry.packageName,
                style = RioluType.caption,
                color = t.textTertiary,
                maxLines = 1,
            )
        }
        Spacer(modifier = Modifier.width(RioluSpace.xs))
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RioluShape.pill)
                .background(if (checked) t.textPrimary else t.bgFill),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    imageVector = RioluIcons.check,
                    contentDescription = null,
                    tint = t.textInverse,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/** 应用图标：解码在后台，失败时画一个中性占位 */
@Composable
private fun AppIcon(packageName: String, size: Dp) {
    val t = LocalTokens.current
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(initialValue = null, packageName) {
        value = AppCatalog.icon(context, packageName)
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RioluShape.pill)
            .background(t.bgFill),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = image
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = RioluIcons.globe,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier.size(size / 2),
            )
        }
    }
}
