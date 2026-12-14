package com.riolu.vpn.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/** 顶栏正文高度：所有页面同一数值，切页时标题不会上下跳 */
val ScreenHeaderHeight = 56.dp

/** 页面左右留白：顶栏标题与正文卡片左边缘对齐 */
val ScreenPadding = 20.dp

/**
 * 全站唯一的页面顶栏。
 *
 * 位置、高度、内边距、状态栏留白都固定在这里，页面只交代标题、返回动作和右侧按钮，
 * 不再各自写一遍顶栏，也就不会再出现这页高一点、那页压到状态栏的问题。
 *
 * 顶栏自己让出状态栏：调用方的根布局不要再加状态栏内边距，否则会叠成两倍。
 *
 * @param title 标题，单行，过长省略
 * @param subtitle 标题下的一句话，放数量、状态这类信息
 * @param onBack 传了就在左侧画返回键，二级页与覆盖页都用这个
 * @param leading 需要别的左侧内容时用，与 onBack 二选一
 * @param actions 右侧动作，按钮顺序即书写顺序
 */
@Composable
fun RioluTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val t = LocalTokens.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ScreenHeaderHeight)
                .padding(horizontal = ScreenPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            if (onBack != null) {
                RioluIconButton(
                    icon = RioluIcons.back,
                    contentDescription = "返回",
                    onClick = onBack,
                )
                Spacer(modifier = Modifier.width(10.dp))
            }
            if (leading != null) {
                leading()
                Spacer(modifier = Modifier.width(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = RioluType.title,
                    color = t.textPrimary,
                    maxLines = 1,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = RioluType.caption,
                        color = t.textTertiary,
                        maxLines = 1,
                    )
                }
            }
            actions()
        }
    }
}

/** 顶栏与正文之间的间距，让固定槽位和滚动内容之间有呼吸 */
@Composable
fun HeaderGap() {
    Spacer(modifier = Modifier.height(RioluSpace.xs))
}
