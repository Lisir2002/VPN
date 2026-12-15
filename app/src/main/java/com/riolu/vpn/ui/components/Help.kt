package com.riolu.vpn.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/** 一条说明：可选的加粗小标题与正文 */
data class HelpSection(val heading: String? = null, val body: String)

/** 页面帮助内容：点顶栏问号后以弹窗展示，页面上不再堆大段说明文字 */
data class HelpContent(val title: String, val sections: List<HelpSection>)

/** 顶栏专用的帮助按钮：图标是圆圈里的问号，点击弹出说明 */
@Composable
fun HelpIconButton(content: HelpContent, modifier: Modifier = Modifier) {
    val t = LocalTokens.current
    var open by remember { mutableStateOf(false) }
    RioluIconButton(
        icon = RioluIcons.help,
        contentDescription = "页面说明",
        onClick = { open = true },
        modifier = modifier,
        tint = t.textSecondary,
    )
    if (open) {
        HelpDialog(content = content, onDismiss = { open = false })
    }
}

/** 帮助弹窗：标题 + 可滚动的说明分段 + 底部确认 */
@Composable
fun HelpDialog(content: HelpContent, onDismiss: () -> Unit) {
    val t = LocalTokens.current
    Dialog(onDismissRequest = onDismiss) {
        RioluCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
            Column(modifier = Modifier.padding(RioluSpace.md)) {
                Text(
                    text = content.title,
                    style = RioluType.headline,
                    color = t.textPrimary,
                )
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    content.sections.forEachIndexed { index, section ->
                        if (index > 0) Spacer(modifier = Modifier.height(RioluSpace.sm))
                        section.heading?.let { heading ->
                            Text(
                                text = heading,
                                style = RioluType.bodyStrong,
                                color = t.textPrimary,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                        }
                        Text(
                            text = section.body,
                            style = RioluType.captionLarge,
                            color = t.textSecondary,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(RioluSpace.md))
                RioluButton(
                    text = "知道了",
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
