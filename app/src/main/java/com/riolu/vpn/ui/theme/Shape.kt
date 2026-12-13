package com.riolu.vpn.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/** 8dp 栅格：间距只取 8 / 16 / 24 / 32 / 48 */
object RioluSpace {
    val xs = 8.dp
    val sm = 16.dp
    val md = 24.dp
    val lg = 32.dp
    val xl = 48.dp
}

/**
 * 单屏最多出现三种圆角：卡片 20、商品图 16、胶囊按钮。
 * 底部弹层的 28 只在弹层出现时使用。
 */
object RioluShape {
    val card = RoundedCornerShape(20.dp)
    val image = RoundedCornerShape(16.dp)
    val pill = CircleShape
    val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
}
