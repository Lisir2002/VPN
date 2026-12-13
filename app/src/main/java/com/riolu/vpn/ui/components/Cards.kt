package com.riolu.vpn.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape

/**
 * 卡片：圆角 20，1dp 描边优先于阴影。
 * 阴影只有一种极轻规格（y=2、blur=8、黑 5%），仅在卡片浮在其他内容之上时开启。
 */
@Composable
fun RioluCard(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    content: @Composable () -> Unit,
) {
    val t = LocalTokens.current
    val shape = RioluShape.card
    Box(
        modifier = modifier
            .then(
                if (elevated) {
                    Modifier.shadow(
                        elevation = 2.dp,
                        shape = shape,
                        ambientColor = Color.Black.copy(alpha = 0.05f),
                        spotColor = Color.Black.copy(alpha = 0.05f),
                    )
                } else {
                    Modifier
                }
            )
            .clip(shape)
            .background(t.bgSurface)
            .border(1.dp, t.border, shape),
    ) {
        content()
    }
}
