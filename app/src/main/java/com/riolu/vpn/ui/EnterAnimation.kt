package com.riolu.vpn.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.theme.RioluMotion
import kotlinx.coroutines.delay

/**
 * 列表进场：上浮 12dp + 淡入，按序号逐项错开 0.04s。
 * 统一使用全站的 spring，只在首次进入组合时播放一次。
 */
@Composable
fun Modifier.enterUp(index: Int): Modifier {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay((index * RioluMotion.StaggerSeconds * 1000).toLong())
        visible = true
    }
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = RioluMotion.springSpec(),
        label = "enterUp",
    )
    val offsetPx = with(LocalDensity.current) { RioluMotion.EnterOffsetDp.dp.toPx() }
    return this.graphicsLayer {
        alpha = progress.coerceIn(0f, 1f)
        translationY = (1f - progress) * offsetPx
    }
}
