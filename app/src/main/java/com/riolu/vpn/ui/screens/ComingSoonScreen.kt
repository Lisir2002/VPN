package com.riolu.vpn.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.ScreenPadding
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 待开发页。
 *
 * 这一栏还没做，与其留个空页面，不如说清楚它以后会放什么、
 * 现在该去哪儿找同样的信息，顺手给一个回到首页的入口。
 */
@Composable
fun ComingSoonScreen(
    title: String,
    description: String,
    hint: String,
    actionText: String,
    onAction: () -> Unit,
) {
    val t = LocalTokens.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bgBase),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = ScreenPadding)
                .padding(bottom = LocalBarReserve.current),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = RioluIcons.clock,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier.size(48.dp),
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
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            Text(
                text = hint,
                style = RioluType.footnote,
                color = t.textTertiary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(RioluSpace.lg))
            RioluButton(
                text = actionText,
                onClick = onAction,
                style = RioluButtonStyle.Secondary,
            )
        }
    }
}
