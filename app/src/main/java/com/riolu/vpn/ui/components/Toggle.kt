package com.riolu.vpn.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluMotion
import com.riolu.vpn.ui.theme.RioluShape

/**
 * 开关：48dp 触控区里画一颗 44×26 的胶囊轨道与 20dp 圆钮，
 * 打开时轨道用主文字色、圆钮用反色；关闭时轨道用中性填充色、圆钮用次要文字色。
 * 圆钮位移用弹簧动画，点按区域与视觉尺寸分开，不会因为轨道小就难点。
 */
@Composable
fun RioluSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val t = LocalTokens.current
    val travel by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = RioluMotion.springSpec(),
        label = "switchTravel",
    )
    val track by animateColorAsState(
        targetValue = if (checked) t.textPrimary else t.bgFill,
        animationSpec = RioluMotion.springSpec(),
        label = "switchTrack",
    )
    val thumb by animateColorAsState(
        targetValue = if (checked) t.textInverse else t.textSecondary,
        animationSpec = RioluMotion.springSpec(),
        label = "switchThumb",
    )
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(RioluShape.pill)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = 44.dp, height = 26.dp)
                .clip(RioluShape.pill)
                .background(track),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 3.dp)
                    .size(20.dp)
                    .graphicsLayer { translationX = travel * 18.dp.toPx() }
                    .clip(RioluShape.pill)
                    .background(thumb),
            )
        }
    }
}
