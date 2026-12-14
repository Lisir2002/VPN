package com.riolu.vpn.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.theme.ColorTokens
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape

/**
 * 卡片：圆角 20，靠面本身的明度分层，不描边。
 *
 * 描边会在深色底上勾出一圈比卡片内容还亮的线，视觉上像贴纸边缘；
 * 卡片改用自上而下的极轻渐变（顶部抬亮 3.5%）表达厚度，
 * 光从上方落到卡面上，比一圈等宽的生长线自然。
 * 阴影仍然只有一种极轻规格，只在卡片浮在其他内容之上时开启。
 */
/**
 * 卡面填充：上方抬亮一点、下方回到面本色。
 * 深色主题靠这点明度差表达卡片的厚度，浅色主题保持纯白不加噪。
 */
fun cardFill(t: ColorTokens): Brush =
    Brush.verticalGradient(
        listOf(
            if (t.isDark) lerp(t.bgSurface, Color.White, 0.035f) else t.bgSurface,
            t.bgSurface,
        ),
    )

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
            .background(cardFill(t)),
    ) {
        content()
    }
}
