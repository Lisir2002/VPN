package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.RioluIconButton
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/** 我的页里可独立打开的二级页面 */
internal enum class ProfilePage(val title: String) {
    Account("账号与套餐"),
    Kernel("内核组件"),
    Permissions("权限管理"),
    Appearance("主题"),
    Logs("运行日志"),
}

/**
 * 二级页的统一外壳：顶部返回 + 页面标题，正文顺序往下排，
 * 末尾按底栏高度留白，保证最后一项不会被玻璃胶囊压住。
 */
@Composable
internal fun ProfileSubPage(
    title: String,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val t = LocalTokens.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RioluSpace.sm),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = RioluSpace.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RioluIconButton(
                icon = RioluIcons.back,
                contentDescription = "返回",
                onClick = onBack,
            )
            Text(
                text = title,
                style = RioluType.title,
                color = t.textPrimary,
                modifier = Modifier.padding(start = RioluSpace.xs),
            )
        }
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        content()
        Spacer(modifier = Modifier.height(RioluSpace.xl + LocalBarReserve.current))
    }
}
