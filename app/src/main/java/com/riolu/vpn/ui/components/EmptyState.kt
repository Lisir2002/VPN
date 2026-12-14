package com.riolu.vpn.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riolu.vpn.R
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 空状态：线条插画 + 标题 + 一句说明，可选一个次要行动。
 */
@Composable
fun RioluEmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    @DrawableRes illustration: Int = R.drawable.ic_empty_basket,
    actionText: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val t = LocalTokens.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = RioluSpace.lg, vertical = RioluSpace.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(
            painter = painterResource(illustration),
            contentDescription = null,
            // 插画是单色矢量，按当前主题着色，深浅两套底上都能看清
            colorFilter = ColorFilter.tint(t.textTertiary, BlendMode.SrcIn),
            modifier = Modifier.size(120.dp),
        )
        Spacer(modifier = Modifier.height(RioluSpace.md))
        Text(
            text = title,
            style = RioluType.headline,
            color = t.textPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Text(
            text = description,
            style = RioluType.captionLarge,
            color = t.textSecondary,
            textAlign = TextAlign.Center,
        )
        if (actionText != null && onAction != null) {
            Spacer(modifier = Modifier.height(RioluSpace.md))
            RioluButton(
                text = actionText,
                onClick = onAction,
                style = RioluButtonStyle.Secondary,
            )
        }
    }
}
