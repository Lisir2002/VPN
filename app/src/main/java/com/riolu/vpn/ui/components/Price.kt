package com.riolu.vpn.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextDecoration
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 价格行：数字用衬线并放大一号、主文字色，¥ 符号小一号且为次要文字色。
 * 划线原价跟在右侧，用辅助字号。
 */
@Composable
fun RioluPrice(
    price: String,
    modifier: Modifier = Modifier,
    originalPrice: String? = null,
) {
    val t = LocalTokens.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(text = "¥", style = RioluType.priceSymbol, color = t.textSecondary)
        Text(text = price, style = RioluType.price, color = t.textPrimary)
        if (originalPrice != null) {
            Spacer(modifier = Modifier.width(RioluSpace.xs))
            Text(
                text = "¥$originalPrice",
                style = RioluType.caption,
                color = t.textTertiary,
                textDecoration = TextDecoration.LineThrough,
            )
        }
    }
}
