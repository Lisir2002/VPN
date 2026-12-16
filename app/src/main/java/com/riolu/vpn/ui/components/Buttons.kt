package com.riolu.vpn.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluMotion
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

enum class RioluButtonStyle {
    /** 反色底、反色字：页面唯一的主行动 */
    Primary,

    /** 中性底、主文字色：次要行动 */
    Secondary,

    /** 透明底、描边、主文字色：并列的弱行动 */
    Outline,
}

/**
 * 胶囊按钮。圆角等于高度的一半，可点区域不小于 48dp。
 * 按下反馈只保留 0.97 的缩放，不叠加涟漪。
 */
@Composable
fun RioluButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: RioluButtonStyle = RioluButtonStyle.Primary,
    enabled: Boolean = true,
) {
    val t = LocalTokens.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) RioluMotion.PressScale else 1f,
        animationSpec = RioluMotion.springSpec(),
        label = "buttonPressScale",
    )

    val container = when (style) {
        RioluButtonStyle.Primary -> t.textPrimary
        RioluButtonStyle.Secondary -> t.bgFill
        RioluButtonStyle.Outline -> Color.Transparent
    }
    val content = when (style) {
        RioluButtonStyle.Primary -> t.textInverse
        RioluButtonStyle.Secondary -> t.textPrimary
        RioluButtonStyle.Outline -> t.textPrimary
    }

    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RioluShape.pill)
            .background(if (enabled) container else t.bgFill)
            .then(
                if (style == RioluButtonStyle.Outline) {
                    Modifier.border(1.dp, if (enabled) t.borderStrong else t.border, RioluShape.pill)
                } else {
                    Modifier
                }
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = RioluSpace.md),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = RioluType.label,
            color = if (enabled) content else t.textDisabled,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 线性图标按钮：48dp 触摸区域，图标 24dp。
 * 图标统一用描边风格，不填色。
 */
@Composable
fun RioluIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalTokens.current.textPrimary,
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(RioluShape.pill)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(24.dp),
        )
    }
}
