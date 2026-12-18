package com.riolu.vpn.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluType

/**
 * 最终回复正文下方的快捷操作栏：第一版只提供复制与系统分享。
 *
 * 复制内容为已提取的可读纯文本；分享走系统 ACTION_SEND。操作栏的显隐由
 * [com.riolu.vpn.core.model.ReplyActionsPolicy] 判定，本组件只负责展示与动作。
 */
@Composable
internal fun ReplyActionBar(
    plainText: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    AnimatedVisibility(
        visible = plainText.isNotBlank(),
        enter = fadeIn(animationSpec = fadeSpec) + slideInVertically(
            animationSpec = slideSpec,
            initialOffsetY = { (it * 0.25f).toInt() },
        ),
        exit = fadeOut(animationSpec = fadeSpec),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            ReplyActionChip(
                icon = RioluIcons.copy,
                label = "复制",
                onClick = { copyReply(context, plainText) },
            )
            ReplyActionChip(
                icon = RioluIcons.share,
                label = "分享",
                onClick = { shareReply(context, plainText) },
            )
        }
    }
}

private val fadeSpec = tween<Float>(200)
private val slideSpec = tween<IntOffset>(200)

@Composable
private fun ReplyActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(t.bgFill)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = t.textSecondary,
            modifier = Modifier.size(14.dp),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(text = label, style = RioluType.caption, color = t.textSecondary)
    }
}

private fun copyReply(context: Context, text: String) {
    runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("回复", text))
        Toast.makeText(context, "已复制回复", Toast.LENGTH_SHORT).show()
    }
}

private fun shareReply(context: Context, text: String) {
    runCatching {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(send, "分享回复"))
    }
}
