package com.riolu.vpn.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluMotion
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 分类胶囊。选中反色底反色字，未选中中性底主文字色。
 * 视觉高度 36dp，触摸区域 48dp。
 */
@Composable
fun RioluChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val container by animateColorAsState(
        targetValue = if (selected) t.textPrimary else t.bgFill,
        animationSpec = RioluMotion.springSpec(),
        label = "chipContainer",
    )

    Box(
        modifier = modifier
            .height(48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .height(36.dp)
                .clip(RioluShape.pill)
                .background(container)
                .padding(horizontal = RioluSpace.sm),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = RioluType.label,
                color = if (selected) t.textInverse else t.textPrimary,
            )
        }
    }
}

/** 只读标签：中性底、次要文字色，用于展示规格，不响应点击 */
@Composable
fun RioluTag(text: String, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(RioluShape.pill)
            .background(t.bgFill)
            .padding(horizontal = RioluSpace.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = RioluType.captionLarge, color = t.textSecondary)
    }
}
