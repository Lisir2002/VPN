package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.mutableStateOf
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.vm.ProfileViewModel
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.fonts.FontPack
import com.riolu.vpn.ui.fonts.FontPackState
import com.riolu.vpn.ui.fonts.FontCatalog
import com.riolu.vpn.ui.fonts.FontStore
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.AppFont
import com.riolu.vpn.ui.theme.Appearance
import com.riolu.vpn.ui.theme.FontScale
import com.riolu.vpn.ui.theme.LocalAppFont
import com.riolu.vpn.ui.theme.LocalFontScale
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.ThemeMode
import com.riolu.vpn.ui.theme.ThemePalette
import com.riolu.vpn.ui.theme.accentOf
import com.riolu.vpn.ui.theme.appFontFamily
import com.riolu.vpn.ui.theme.tokens
import com.riolu.vpn.ui.theme.isDarkNow

/**
 * 主题页：深浅模式、取自传统色谱的多套配色、三种字体、四档字号。
 *
 * 所有选项点一下立即生效并落盘，页面本身就在用这套主题，
 * 相当于所见即所得的预览。
 */
@Composable
internal fun AppearanceScreen(
    repo: Repository,
    appearance: Appearance,
    onAppearance: (Appearance) -> Unit,
    onBack: () -> Unit,
) {
    val t = LocalTokens.current
    val dark = appearance.isDarkNow()
    val context = LocalContext.current
    // T-Profile：4 处 collectAsState 聚合为单一 ProfileUiState，交互与视觉零变化
    val vm: ProfileViewModel = viewModel(factory = ProfileViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    // 订阅安装状态与字体目录：下载进度、完成、目录更新都要实时反映到卡面
    val packStates = state.packStates
    val packs = state.fontPacks
    val catalogHint = state.catalogHint
    var pending by remember { mutableStateOf<FontPack?>(null) }
    val pendingState = pending?.let { packState(context, it, packStates) }

    // 打开页面时顺手拉一次目录，发布页加了新字体不用更新应用
    LaunchedEffect(Unit) {
        vm.refreshFonts(context)
    }

    // 下载完成时把字体切过去，用户点的那一下不该白点
    LaunchedEffect(pendingState, pending) {
        val pack = pending
        if (pack != null && pendingState is FontPackState.Installed) {
            onAppearance(appearance.copy(fontId = pack.fontId))
            pending = null
        }
    }

    ProfileSubPage(title = ProfilePage.Appearance.title, onBack = onBack, help = AppearanceHelp) {
        SectionTitle(text = "深浅")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        ModeSegment(
            current = appearance.mode,
            onSelect = { onAppearance(appearance.copy(mode = it)) },
        )

        Spacer(modifier = Modifier.height(RioluSpace.md))

        SectionTitle(text = "主题")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ThemePalette.entries.forEach { palette ->
                PaletteCard(
                    palette = palette,
                    selected = palette == appearance.palette,
                    dark = dark,
                    onClick = { onAppearance(appearance.copy(palette = palette)) },
                    modifier = Modifier.width(150.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.md))

        SectionTitle(text = "字体")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        if (catalogHint != null) {
            Text(text = catalogHint.orEmpty(), style = RioluType.footnote, color = t.textTertiary)
            Spacer(modifier = Modifier.height(6.dp))
        }
        val options = remember(packs) { fontOptions(packs) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            options.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { option ->
                        val state = option.pack?.let { packState(context, it, packStates) }
                            ?: FontPackState.Installed
                        FontCard(
                            option = option,
                            selected = option.fontId == appearance.fontId,
                            state = state,
                            onClick = {
                                when {
                                    // 内置字体随点随用；已下载的资源包直接切
                                    option.pack == null || state is FontPackState.Installed ->
                                        onAppearance(appearance.copy(fontId = option.fontId))
                                    else -> pending = option.pack
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                }
            }
        }

        // 已下载的资源包逐个列出，占了多少空间、删不删一目了然
        val installed = options.mapNotNull { option -> option.pack }
            .filter { packState(context, it, packStates) is FontPackState.Installed }
        if (installed.isNotEmpty()) {
            Spacer(modifier = Modifier.height(RioluSpace.sm))
            Text(
                text = "已下载",
                style = RioluType.caption,
                color = t.textTertiary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                installed.forEach { pack ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(t.bgSurface)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${pack.label}资源包",
                                style = RioluType.bodyStrong,
                                color = t.textPrimary,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${FontCatalog.sizeText(pack.sizeBytes)} · 删除后想用再下",
                                style = RioluType.caption,
                                color = t.textTertiary,
                            )
                        }
                        Text(
                            text = "删除",
                            style = RioluType.caption,
                            color = t.textSecondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    if (appearance.fontId == pack.fontId) {
                                        onAppearance(appearance.copy(fontId = AppFont.System.id))
                                    }
                                    vm.removeFont(context, pack)
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.md))

        SectionTitle(text = "字号比例")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FontScale.entries.forEach { scale ->
                ScaleChip(
                    scale = scale,
                    selected = scale == appearance.scale,
                    onClick = { onAppearance(appearance.copy(scale = scale)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.sm))

        // 预览：显示当前主题、字体、字号下的真实排版
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(t.bgSurface)
                .padding(RioluSpace.sm),
        ) {
            Text(text = "精灵VPN", style = RioluType.title, color = t.textPrimary)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "月白为底，黛青为字。连接不断线，换节点也不用先断开。",
                style = RioluType.body,
                color = t.textSecondary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "字体 · ${fontLabel(appearance.fontId, packs)}　字号 · ${appearance.scale.label}",
                style = RioluType.caption,
                color = t.textTertiary,
            )
        }

    }

    pending?.let { pack ->
        FontPackDialog(
            pack = pack,
            state = pendingState ?: FontPackState.Missing,
            onDownload = { vm.installFont(context, pack) },
            onPause = { vm.pauseFont(pack) },
            onResume = { vm.resumeFont(pack) },
            onDismiss = { pending = null },
        )
    }
}

/**
 * 字体资源包的下载确认与进度。
 *
 * 体积、用途、存放位置一次讲清；下载中可以暂停或继续，也可以关掉对话框，
 * 进度留在字体卡上继续走。
 */
@Composable
private fun FontPackDialog(
    pack: FontPack,
    state: FontPackState,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalTokens.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = t.bgSurface,
        titleContentColor = t.textPrimary,
        textContentColor = t.textSecondary,
        title = {
            Text(
                text = when (state) {
                    is FontPackState.Installed -> "${pack.label}已就绪"
                    is FontPackState.Paused -> "${pack.label}已暂停"
                    else -> "下载${pack.label}资源包"
                },
                style = RioluType.headline,
                color = t.textPrimary,
            )
        },
        text = {
            Column {
                when (state) {
                    is FontPackState.Downloading -> {
                        val percent = if (state.total > 0) state.bytes * 100 / state.total else 0L
                        Text(
                            text = "已下载 ${FontCatalog.sizeText(state.bytes)} / " +
                                FontCatalog.sizeText(state.total) + "（$percent%）",
                            style = RioluType.caption,
                            color = t.textSecondary,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { if (state.total > 0) state.bytes.toFloat() / state.total else 0f },
                            modifier = Modifier.fillMaxWidth(),
                            color = t.textPrimary,
                            trackColor = t.bgFill,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "线路 ${state.source.ifBlank { "探测中" }} · " +
                                "${FontCatalog.sizeText(state.speedBps)}/s",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                    }

                    is FontPackState.Paused -> {
                        val percent = if (state.total > 0) state.bytes * 100 / state.total else 0L
                        Text(
                            text = "已下载 ${FontCatalog.sizeText(state.bytes)} / " +
                                FontCatalog.sizeText(state.total) + "（$percent%）",
                            style = RioluType.caption,
                            color = t.textSecondary,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { if (state.total > 0) state.bytes.toFloat() / state.total else 0f },
                            modifier = Modifier.fillMaxWidth(),
                            color = t.textPrimary,
                            trackColor = t.bgFill,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "已保存当前进度，点「继续下载」接着下",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                    }

                    is FontPackState.Failed -> {
                        Text(text = state.message, style = RioluType.body, color = t.textSecondary)
                    }

                    else -> {
                        Text(
                            text = "${pack.note}，约 ${FontCatalog.sizeText(pack.sizeBytes)}。",
                            style = RioluType.body,
                            color = t.textSecondary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (state) {
                is FontPackState.Downloading -> TextButton(onClick = onPause) {
                    Text(text = "暂停下载", color = t.textPrimary)
                }

                is FontPackState.Paused -> TextButton(onClick = onResume) {
                    Text(text = "继续下载", color = t.textPrimary)
                }

                is FontPackState.Failed -> TextButton(onClick = onDownload) {
                    Text(text = "重试", color = t.textPrimary)
                }

                else -> TextButton(onClick = onDownload) {
                    Text(text = "下载", color = t.textPrimary)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = if (state is FontPackState.Downloading || state is FontPackState.Paused) {
                        "关闭"
                    } else {
                        "取消"
                    },
                    color = t.textSecondary,
                )
            }
        },
    )
}

/** 深浅模式三段选择 */
@Composable
private fun ModeSegment(current: ThemeMode, onSelect: (ThemeMode) -> Unit) {
    val t = LocalTokens.current
    val options = listOf(
        ThemeMode.System to "跟随系统",
        ThemeMode.Light to "亮色",
        ThemeMode.Dark to "暗色",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(t.bgFill)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { (mode, label) ->
            val on = mode == current
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (on) t.textPrimary else Color.Transparent)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onSelect(mode) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = RioluType.captionLarge,
                    color = if (on) t.textInverse else t.textSecondary,
                )
            }
        }
    }
}

/** 主题卡：上半是这套配色的底、纸、墨、点缀四色，下半是名称与出处 */
@Composable
private fun PaletteCard(
    palette: ThemePalette,
    selected: Boolean,
    dark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val preview = remember(palette, dark) { palette.tokens(dark) }
    val accent = accentOf(palette, dark)
    val shape = RoundedCornerShape(16.dp)

    Column(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        if (t.isDark) lerp(t.bgSurface, Color.White, 0.035f) else t.bgSurface,
                        t.bgSurface,
                    ),
                ),
            )
            .then(if (selected) Modifier.border(1.5.dp, accent, shape) else Modifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .background(preview.bgBase),
        ) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Swatch(color = preview.bgSurface, border = preview.border)
                Swatch(color = preview.textPrimary)
                Swatch(color = accent)
            }
            if (selected) {
                Icon(
                    imageVector = RioluIcons.check,
                    contentDescription = "已选",
                    tint = accent,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(16.dp),
                )
            }
        }
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(text = palette.label, style = RioluType.bodyStrong, color = t.textPrimary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = palette.caption, style = RioluType.caption, color = t.textTertiary)
        }
    }
}

@Composable
private fun Swatch(color: Color, border: Color? = null) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(color)
            .then(
                if (border != null) Modifier.border(1.dp, border, RoundedCornerShape(6.dp))
                else Modifier,
            ),
    )
}

/** 页面里的一个字体选项：内置字体没有资源包，需要下载的带包信息 */
private data class FontOption(
    val fontId: String,
    val label: String,
    val pack: FontPack?,
)

private fun fontOptions(packs: List<FontPack>): List<FontOption> = buildList {
    AppFont.entries.forEach { add(FontOption(fontId = it.id, label = it.label, pack = null)) }
    packs.forEach { add(FontOption(fontId = it.fontId, label = it.label, pack = it)) }
}

private fun fontLabel(fontId: String, packs: List<FontPack>): String {
    AppFont.entries.firstOrNull { it.id == fontId }?.let { return it.label }
    return packs.firstOrNull { it.fontId == fontId }?.label ?: "黑体"
}

/** 某个资源包当前处于哪一档状态：内存里的进度优先，其次看磁盘 */
private fun packState(
    context: android.content.Context,
    pack: FontPack,
    states: Map<String, FontPackState>,
): FontPackState = states[pack.id]
    ?: if (FontStore.isInstalled(context, pack)) FontPackState.Installed else FontPackState.Missing

/** 字体卡：用「永」字自证字形，需要下载的字体在卡面标出体积与进度 */
@Composable
private fun FontCard(
    option: FontOption,
    selected: Boolean,
    state: FontPackState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val scale = LocalFontScale.current.factor
    val shape = RoundedCornerShape(14.dp)
    // 只有装好的资源包才能用它的字形预览，没装时先用系统字体占位
    val family = if (option.pack == null || state is FontPackState.Installed) {
        appFontFamily(option.fontId)
    } else {
        FontFamily.Default
    }
    Column(
        modifier = modifier
            .height(104.dp)
            .clip(shape)
            .background(if (selected) t.textPrimary else t.bgSurface)
            .then(if (selected) Modifier.border(1.dp, t.textPrimary, shape) else Modifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "永",
            style = TextStyle(
                fontFamily = family,
                fontSize = (26 * scale).sp,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) t.textInverse else t.textPrimary,
            ),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = option.label,
            style = RioluType.caption,
            color = if (selected) t.textInverse.copy(alpha = 0.7f) else t.textTertiary,
            maxLines = 1,
        )
        val hint = when (state) {
            FontPackState.Missing -> "资源包 ${FontCatalog.sizeText(option.pack?.sizeBytes ?: 0L)}"
            is FontPackState.Downloading -> {
                val percent = if (state.total > 0) state.bytes * 100 / state.total else 0L
                "下载中 $percent%"
            }
            is FontPackState.Paused -> {
                val percent = if (state.total > 0) state.bytes * 100 / state.total else 0L
                "已暂停 $percent%"
            }
            is FontPackState.Failed -> "下载失败，点此重试"
            FontPackState.Installed -> null
        }
        if (hint != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = hint,
                style = RioluType.footnote,
                color = if (selected) t.textInverse.copy(alpha = 0.6f) else t.textTertiary,
                maxLines = 1,
            )
        }
    }
}

/** 字号档位：只改大小，四个档位等比缩放 */
@Composable
private fun ScaleChip(
    scale: FontScale,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(if (selected) t.textPrimary else t.bgFill)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = scale.label,
            style = RioluType.captionLarge,
            color = if (selected) t.textInverse else t.textPrimary,
        )
    }
}

private val AppearanceHelp = HelpContent(
    title = "主题与字体",
    sections = listOf(
        HelpSection(
            heading = "配色",
            body = "配色取自传统色谱，背景、卡片、文字都由同一色相推出，状态色保持不变；深浅模式可选跟随系统、亮色或暗色。",
        ),
        HelpSection(
            heading = "字体",
            body = "安装包里只有系统字体，其余字体放在发布页的字体目录里，应用只认清单，目录里加了新字体这里会多出一项，不用更新应用。",
        ),
        HelpSection(
            heading = "字体资源包",
            body = "资源包下载后存在应用私有目录，不占相册也不上传任何数据，随时可以在这里删掉；删除正在使用的字体会先切回系统字体。",
        ),
        HelpSection(
            heading = "字号比例",
            body = "字号只由应用内的比例设置决定，系统字体大小不会再次放大界面。",
        ),
    ),
)
