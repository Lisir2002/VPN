package com.riolu.vpn.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 设置行：左侧标题（可带一行说明），右侧一句状态值，末尾箭头表示可进入下一页。
 * 不给箭头时用于只读信息，不给点击时不响应触摸。
 */
@Composable
fun RioluNavRow(
    title: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    valueColor: androidx.compose.ui.graphics.Color? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    val t = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interaction,
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                }
            )
            .padding(horizontal = RioluSpace.md, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = t.textSecondary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = RioluType.body, color = t.textPrimary)
            subtitle?.let {
                Spacer(modifier = Modifier.size(2.dp))
                Text(text = it, style = RioluType.caption, color = t.textTertiary)
            }
        }
        value?.let {
            Text(
                text = it,
                style = RioluType.captionLarge,
                color = valueColor ?: t.textSecondary,
            )
        }
        if (onClick != null) {
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = RioluIcons.chevronRight,
                contentDescription = null,
                tint = t.textTertiary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * 开关设置行：左侧标题与说明，右侧开关。
 */
@Composable
fun RioluSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    val t = LocalTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = RioluSpace.md, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = RioluType.body, color = t.textPrimary)
            subtitle?.let {
                Spacer(modifier = Modifier.size(2.dp))
                Text(text = it, style = RioluType.caption, color = t.textTertiary)
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        RioluSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
