package com.riolu.vpn.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluMotion
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.infoColor
import com.riolu.vpn.ui.theme.successColor

/** 衬线小标题，用于分组 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    Text(
        text = text,
        style = RioluType.headline,
        color = t.textPrimary,
        modifier = modifier,
    )
}

/** 1dp 分割线，颜色统一用分割线令牌 */
@Composable
fun RioluDivider(modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    HorizontalDivider(
        modifier = modifier,
        thickness = 1.dp,
        color = t.divider,
    )
}

/**
 * 胶囊输入框。聚焦时描边换成聚焦灰，其余保持组件边框灰。
 */
@Composable
fun RioluTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    enabled: Boolean = true,
    /** 输入框右侧的附加按钮，例如显示 / 隐藏密钥 */
    trailing: (@Composable () -> Unit)? = null,
) {
    val t = LocalTokens.current
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val border by animateColorAsState(
        targetValue = if (focused) t.borderStrong else t.border,
        animationSpec = RioluMotion.springSpec(),
        label = "fieldBorder",
    )

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = true,
        textStyle = RioluType.body.copy(color = t.textPrimary),
        cursorBrush = SolidColor(t.textPrimary),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = visualTransformation,
        interactionSource = interactionSource,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RioluShape.pill)
            .background(t.bgSurface)
            .border(1.dp, border, RioluShape.pill)
            .padding(horizontal = RioluSpace.md),
        decorationBox = { inner ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(text = placeholder, style = RioluType.body, color = t.textTertiary)
                    }
                    inner()
                }
                if (trailing != null) trailing()
            }
        },
    )
}

/** 勾选框：描边圆 + 选中时主文字色勾 */
@Composable
fun RioluCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RioluSpace.xs),
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(RioluShape.pill)
                .border(
                    width = 1.5.dp,
                    color = if (checked) t.textPrimary else t.textSecondary,
                    shape = RioluShape.pill,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    imageVector = RioluIcons.check,
                    contentDescription = null,
                    tint = t.textPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        Text(text = label, style = RioluType.body, color = t.textPrimary)
    }
}

/**
 * 错误提示：危险色描边 + 危险色图标 + 主文字色文案，不靠颜色单独传递。
 */
@Composable
fun RioluErrorBanner(text: String, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RioluShape.card)
            .border(1.dp, t.dangerColor, RioluShape.card)
            .padding(RioluSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RioluSpace.xs),
    ) {
        Icon(
            imageVector = RioluIcons.warning,
            contentDescription = null,
            tint = t.dangerColor,
            modifier = Modifier.size(20.dp),
        )
        Text(text = text, style = RioluType.body, color = t.textPrimary)
    }
}

/** 顶部轻提示：中性底、信息色描边胶囊，完成态图标用成功色 */
@Composable
fun RioluNotice(text: String, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    Row(
        modifier = modifier
            .clip(RioluShape.pill)
            .background(t.bgSurface)
            .border(1.dp, t.infoColor, RioluShape.pill)
            .padding(horizontal = RioluSpace.sm, vertical = RioluSpace.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RioluSpace.xs),
    ) {
        Icon(
            imageVector = RioluIcons.check,
            contentDescription = null,
            tint = t.successColor,
            modifier = Modifier.size(16.dp),
        )
        Text(text = text, style = RioluType.captionLarge, color = t.textPrimary)
    }
}

/** 一行键值：左次要标签，右主文字值，用留白分隔 */
@Composable
fun RioluInfoRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: androidx.compose.ui.graphics.Color = LocalTokens.current.textPrimary,
) {
    val t = LocalTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = RioluSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = RioluType.body,
            color = t.textSecondary,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = value,
            style = RioluType.body,
            color = valueColor,
            maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}

/** 图标 + 文字的横向小项，用于流量明细 */
@Composable
fun RioluMetric(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = t.textSecondary,
            modifier = Modifier.size(14.dp),
        )
        Text(text = text, style = RioluType.caption, color = t.textSecondary)
    }
}

@Composable
fun RioluSpacerHeight(height: androidx.compose.ui.unit.Dp) {
    Spacer(modifier = Modifier.height(height))
}

@Composable
fun RioluSpacerWidth(width: androidx.compose.ui.unit.Dp) {
    Spacer(modifier = Modifier.width(width))
}
