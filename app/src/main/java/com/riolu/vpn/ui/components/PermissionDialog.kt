package com.riolu.vpn.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import com.riolu.vpn.system.PermissionKind
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 权限申请弹窗：先说清楚用途，再让用户决定是否去开启。
 * 主动作是去开启，放弃是描边次要按钮，不拦用户继续用。
 */
@Composable
fun PermissionDialog(
    kind: PermissionKind,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        val t = LocalTokens.current
        RioluCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
            Column(
                modifier = Modifier.padding(RioluSpace.md),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(text = kind.title, style = RioluType.headline, color = t.textPrimary)
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Text(
                    text = kind.description,
                    style = RioluType.body,
                    color = t.textSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(RioluSpace.md))
                RioluButton(
                    text = kind.actionText,
                    onClick = onConfirm,
                    modifier = Modifier.fillMaxWidth(),
                    style = RioluButtonStyle.Primary,
                )
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                RioluButton(
                    text = "暂不开启",
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    style = RioluButtonStyle.Outline,
                )
            }
        }
    }
}
