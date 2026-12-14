package com.riolu.vpn.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.riolu.vpn.ui.AppCategory
import com.riolu.vpn.ui.AppEntry
import com.riolu.vpn.ui.components.GlassActionBar
import com.riolu.vpn.ui.components.GlassBarCanvas
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.glassActionBarReserve
import com.riolu.vpn.ui.components.rememberGlassBarTokens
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
import com.riolu.vpn.ui.theme.warningColor
import com.riolu.vpn.vpn.AppRoutingMode
import com.riolu.vpn.vpn.RioluVpnService
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/** 类别筛选项：-1 表示全部，其余对应 AppCategory 的下标 */
private const val CATEGORY_ALL = -1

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
    var category by remember { mutableIntStateOf(CATEGORY_ALL) }

    var entries by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var restricted by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var reloadKey by remember { mutableIntStateOf(0) }
    LaunchedEffect(reloadKey) {
        loading = true
        val result = AppCatalog.load(context)
        entries = result.entries
        restricted = result.restricted
        loading = false
    }

    val dirty = edit != mode || allow != savedAllow || deny != savedDeny
    val chosen = if (edit == AppRoutingMode.Deny) deny else allow
    val visible = remember(entries, keyword, category) {
        entries.filter { entry ->
            (category == CATEGORY_ALL || entry.category.ordinal == category) &&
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

    val hazeState = rememberHazeState()
    val barTokens = rememberGlassBarTokens()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val reserve = glassActionBarReserve(barTokens, navBottom)

    Box(
        modifier = Modifier
            .fillMaxSize()
            // 本页盖在主界面之上，状态栏区域要自己让出来
            .background(t.bgBase)
            .statusBarsPadding(),
    ) {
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

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .hazeSource(hazeState),
        ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = ScreenPadding,
                end = ScreenPadding,
                top = 4.dp,
                // 列表末尾给浮动操作条让位，最后一项不会被胶囊压住
                bottom = reserve + 8.dp,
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

                item(key = "categories") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CategoryChip(
                            text = "全部 ${entries.size}",
                            selected = category == CATEGORY_ALL,
                            onClick = { category = CATEGORY_ALL },
                        )
                        AppCategory.entries.forEach { item ->
                            CategoryChip(
                                text = "${item.title} ${entries.count { it.category == item }}",
                                selected = category == item.ordinal,
                                onClick = { category = item.ordinal },
                            )
                        }
                    }
                }

                item(key = "count") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val scopeText = if (category == CATEGORY_ALL) {
                            "全部"
                        } else {
                            AppCategory.entries[category].title
                        }
                        Text(
                            text = if (loading) {
                                "正在读取应用列表…"
                            } else {
                                "已选 ${chosen.size} 个 · $scopeText ${visible.size} 个"
                            },
                            style = RioluType.caption,
                            color = t.textTertiary,
                            modifier = Modifier.weight(1f),
                        )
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
                }

                if (restricted && !loading) {
                    item(key = "restricted") {
                        EmptyStateCard(
                            title = "读不到已装应用",
                            lines = listOf(
                                "这个应用可能被放进了安全环境、隐私空间或工作资料，那里面的应用列表对普通应用不可见。",
                                "也可能被系统的应用列表管控挡住了。把应用装回主空间，或在系统设置里给它放开应用列表权限后再试。",
                            ),
                            onRetry = { reloadKey++ },
                            onOpenSettings = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:${context.packageName}"),
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            },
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

                if (!restricted && !loading && visible.isEmpty()) {
                    item(key = "emptyApps") {
                        Text(
                            text = "这一类里没有匹配的应用，换个关键词或类别试试",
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
                            text = "外部程序是你自己安装的，内部程序是厂商预装的，系统程序是没有桌面图标的系统组件。",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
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
                            text = "勾选系统程序后它们的流量同样进隧道，可能影响推送与系统服务，谨慎勾选。",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                    }
                }
            }
        }
        }
        }

        // 和主界面底栏同一层画布：胶囊下方收成设计色，胶囊背后透明渐浓
        GlassBarCanvas(tokens = barTokens)

        // 操作条常驻：没选应用时按钮灰掉，选了才可点
        val needPick = edit != AppRoutingMode.Global && chosen.isEmpty()
        // 有改动才允许点：选好应用或换了模式都算改动
        val canSave = !needPick && dirty
        GlassActionBar(
            hazeState = hazeState,
            modifier = Modifier.align(Alignment.BottomCenter),
            tokens = barTokens,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        needPick -> "还没选应用"
                        edit == AppRoutingMode.Global -> "全局模式"
                        edit == AppRoutingMode.Deny -> "排除 ${chosen.size} 个"
                        else -> "已选 ${chosen.size} 个"
                    },
                    style = RioluType.captionLarge,
                    color = if (needPick) t.textTertiary else t.textPrimary,
                    maxLines = 1,
                )
                if (!needPick) {
                    Text(
                        text = if (dirty) "改动待保存" else "已是最新",
                        style = RioluType.footnote,
                        color = t.textTertiary,
                        maxLines = 1,
                    )
                }
            }
            RioluButton(
                text = when {
                    needPick -> "先选一个应用"
                    !dirty -> "已保存"
                    status is VpnStatus.Connected -> "保存并重连"
                    else -> "保存"
                },
                onClick = { save() },
                enabled = canSave,
            )
        }
    }
}

@Composable
private fun CategoryChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(modifier = Modifier.padding(end = 6.dp)) {
        RioluChip(text = text, selected = selected, onClick = onClick)
    }
}

/** 读不到应用时的说明卡：讲清原因，给出重试与去设置的出口 */
@Composable
private fun EmptyStateCard(
    title: String,
    lines: List<String>,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val t = LocalTokens.current
    RioluCard {
        Column(modifier = Modifier.padding(RioluSpace.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = RioluIcons.warning,
                    contentDescription = null,
                    tint = t.warningColor,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = title, style = RioluType.headline, color = t.textPrimary)
            }
            lines.forEach { line ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = line, style = RioluType.caption, color = t.textSecondary)
            }
            Spacer(modifier = Modifier.height(14.dp))
            Row {
                RioluButton(
                    text = "重试",
                    onClick = onRetry,
                    modifier = Modifier.weight(1f),
                    style = RioluButtonStyle.Primary,
                )
                Spacer(modifier = Modifier.width(10.dp))
                RioluButton(
                    text = "应用设置",
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f),
                    style = RioluButtonStyle.Secondary,
                )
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
            Text(
                text = entry.label,
                style = RioluType.body,
                color = t.textPrimary,
                maxLines = 1,
            )
            // 名称就是包名时不再重复同一串字，改显示类别
            if (entry.label != entry.packageName) {
                Text(
                    text = entry.packageName,
                    style = RioluType.caption,
                    color = t.textTertiary,
                    maxLines = 1,
                )
            } else {
                Text(
                    text = entry.category.title,
                    style = RioluType.caption,
                    color = t.textTertiary,
                    maxLines = 1,
                )
            }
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