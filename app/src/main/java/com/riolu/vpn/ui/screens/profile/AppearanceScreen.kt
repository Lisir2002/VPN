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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.ui.components.SectionTitle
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
                FontCard(
                    font = font,
                    selected = font == appearance.font,
                    onClick = { onAppearance(appearance.copy(font = font)) },
                    modifier = Modifier.weight(1f),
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
            text = "宋体取自开源思源宋体，仅打包常用字，暗色与亮色共用一套配色骨架。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
    }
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
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val scale = LocalFontScale.current.factor
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .height(84.dp)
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
