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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/** 顶栏基准高度：各主页面共用，切换标签时标题不会上下跳 */
val ScreenHeaderHeight = 56.dp

/** 页面左右留白：顶栏标题与正文卡片左边缘对齐 */
val ScreenPadding = 20.dp

/**
 * 页面顶栏：一条固定高度的槽位，滚动内容从它下面开始，不跟着列表走。
 *
 * 标题左侧可放图标或返回，右侧留给页面自己的动作（搜索、筛选、刷新）。
 * 标题后的副标题用来放数量、状态这类一句话信息。
 */
@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val t = LocalTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            // 大字号的标题加副标题会比基准高度高，允许撑开但不塌陷
            .heightIn(min = ScreenHeaderHeight)
            .padding(horizontal = ScreenPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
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

/** 顶栏与正文之间的间距，让固定槽位和滚动内容之间有呼吸 */
@Composable
fun HeaderGap() {
    Spacer(modifier = Modifier.height(RioluSpace.xs))
}
