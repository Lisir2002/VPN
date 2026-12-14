package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.fonts.FontPack
import com.riolu.vpn.ui.fonts.FontPackState
import com.riolu.vpn.ui.fonts.FontPacks
import com.riolu.vpn.ui.fonts.FontStore
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.AppFont
import com.riolu.vpn.ui.theme.Appearance
import com.riolu.vpn.ui.theme.FontScale
import com.riolu.vpn.ui.theme.LocalAppFont
import com.riolu.vpn.ui.theme.LocalFontScale
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.ThemeMode
import com.riolu.vpn.ui.theme.ThemePalette
import com.riolu.vpn.ui.theme.accentOf
import com.riolu.vpn.ui.theme.appFontFamily
import com.riolu.vpn.ui.theme.tokens
import com.riolu.vpn.ui.theme.isDarkNow
import kotlinx.coroutines.launch

/**
 * 主题页：深浅模式、七套取自传统色谱的配色、三种字体、四档字号。
 *
 * 所有选项点一下立即生效并落盘，页面本身就在用这套主题，
 * 相当于所见即所得的预览。
 */
@Composable
internal fun AppearanceScreen(
    appearance: Appearance,
    onAppearance: (Appearance) -> Unit,
    onBack: () -> Unit,
) {
    val t = LocalTokens.current
    val dark = appearance.isDarkNow()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 订阅安装状态：下载进度与完成都要实时反映到卡面和对话框
    val packStates by FontStore.states.collectAsState()
    val serifState = packStates[FontPacks.serif.id]
        ?: if (FontStore.isInstalled(context, FontPacks.serif)) {
            FontPackState.Installed
        } else {
            FontPackState.Missing
        }
    val serifInstalled = serifState is FontPackState.Installed
    var pending by remember { mutableStateOf<FontPack?>(null) }

    // 下载完成时把字体切过去，用户点的那一下不该白点
    LaunchedEffect(serifState, pending) {
        if (serifState is FontPackState.Installed && pending != null) {
            onAppearance(appearance.copy(font = AppFont.Serif))
            pending = null
        }
    }

    ProfileSubPage(title = ProfilePage.Appearance.title, onBack = onBack) {

        Text(
            text = "配色取自传统色谱，背景、卡片、文字都由同一色相推出，状态色保持不变。",
            style = RioluType.captionLarge,
            color = t.textSecondary,
        )

        Spacer(modifier = Modifier.height(RioluSpace.sm))

        SectionTitle(text = "深浅")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        ModeSegment(
            current = appearance.mode,
            onSelect = { onAppearance(appearance.copy(mode = it)) },
        )

        Spacer(modifier = Modifier.height(RioluSpace.md))

        SectionTitle(text = "主题")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        val rows = ThemePalette.entries.chunked(2)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { palette ->
                        PaletteCard(
                            palette = palette,
                            selected = palette == appearance.palette,
                            dark = dark,
                            onClick = { onAppearance(appearance.copy(palette = palette)) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                }
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.md))

        SectionTitle(text = "字体")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppFont.entries.forEach { font ->
                val pack = FontPacks.of(font)
                val state = pack?.let {
                    packStates[it.id] ?: if (FontStore.isInstalled(context, it)) {
                        FontPackState.Installed
                    } else {
                        FontPackState.Missing
                    }
                } ?: FontPackState.Installed
                FontCard(
                    font = font,
                    selected = font == appearance.font,
                    state = state,
                    onClick = {
                        when {
                            // 系统字体与系统等宽随点随用
                            pack == null -> onAppearance(appearance.copy(font = font))
                            state is FontPackState.Installed -> onAppearance(appearance.copy(font = font))
                            state is FontPackState.Downloading -> scope.launch {
                                pending = pack
                            }
                            else -> {
                                pending = pack
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (serifInstalled) {
            Spacer(modifier = Modifier.height(RioluSpace.sm))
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
                        text = "宋体资源包已下载",
                        style = RioluType.bodyStrong,
                        color = t.textPrimary,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${FontPacks.sizeText(FontPacks.serif.sizeBytes)} · 删除后想用再下",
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
                            if (appearance.font == AppFont.Serif) {
                                onAppearance(appearance.copy(font = AppFont.System))
                            }
                            scope.launch { FontStore.remove(context, FontPacks.serif) }
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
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
                text = "字体 · ${appearance.font.label}　字号 · ${appearance.scale.label}",
                style = RioluType.caption,
                color = t.textTertiary,
            )
        }

        Spacer(modifier = Modifier.height(RioluSpace.md))

        Text(
            text = "安装包里只有系统字体，宋体这类字体做成资源包放在发布页，需要时下载完整字形，占的空间随时能删。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
    }

    pending?.let { pack ->
        FontPackDialog(
            pack = pack,
            state = serifState,
            onDownload = { scope.launch { FontStore.install(context, pack) } },
            onDismiss = { pending = null },
        )
    }
}

/**
 * 字体资源包的下载确认与进度。
 *
 * 体积、用途、存放位置一次讲清；下载中可以关掉对话框，进度留在字体卡上继续走。
 */
@Composable
private fun FontPackDialog(
    pack: FontPack,
    state: FontPackState,
    onDownload: () -> Unit,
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
                text = if (state is FontPackState.Installed) "${pack.label}已就绪" else "下载${pack.label}资源包",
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
                            text = "已下载 ${FontPacks.sizeText(state.bytes)} / " +
                                FontPacks.sizeText(state.total) + "（$percent%）",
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
                                "${FontPacks.sizeText(state.speedBps)}/s",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                    }

                    is FontPackState.Failed -> {
                        Text(text = state.message, style = RioluType.body, color = t.textSecondary)
                    }

                    else -> {
                        Text(
                            text = "${pack.note}，约 ${FontPacks.sizeText(pack.sizeBytes)}。",
                            style = RioluType.body,
                            color = t.textSecondary,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "下载后存在应用私有目录，不占相册也不上传任何数据，随时可以在这里删掉。",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (state) {
                is FontPackState.Downloading -> TextButton(onClick = onDismiss) {
                    Text(text = "后台下载", color = t.textSecondary)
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
                    text = if (state is FontPackState.Downloading) "关闭" else "取消",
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
            .background(t.bgSurface)
            .border(if (selected) 1.5.dp else 1.dp, if (selected) accent else t.border, shape)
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

/** 字体卡：用「永」字自证字形，字族本身随选项变化 */
@Composable
private fun FontCard(
    font: AppFont,
    selected: Boolean,
    state: FontPackState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val scale = LocalFontScale.current.factor
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .height(100.dp)
            .clip(shape)
            .background(if (selected) t.textPrimary else t.bgSurface)
            .border(1.dp, if (selected) t.textPrimary else t.border, shape)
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
                fontFamily = appFontFamily(font),
                fontSize = (26 * scale).sp,
                fontWeight = FontWeight.SemiBold,
                color = if (selected) t.textInverse else t.textPrimary,
            ),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = font.label,
            style = RioluType.caption,
            color = if (selected) t.textInverse.copy(alpha = 0.7f) else t.textTertiary,
        )
        // 需要下载的字体在卡面下方标出状态，不用再进二级页猜
        val hint = when (state) {
            FontPackState.Missing -> "资源包 ${FontPacks.sizeText(FontPacks.serif.sizeBytes)}"
            is FontPackState.Downloading -> {
                val percent = if (state.total > 0) state.bytes * 100 / state.total else 0L
                "下载中 $percent%"
            }
            FontPackState.Installed -> null
            is FontPackState.Failed -> "下载失败，重试"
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
