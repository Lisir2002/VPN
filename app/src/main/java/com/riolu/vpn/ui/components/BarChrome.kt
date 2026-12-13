package com.riolu.vpn.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 底栏显隐：底栏只属于四个主菜单页，子页面与弹层打开时要让出底部空间。
 *
 * 用计数而不是布尔，避免页面与弹层同时请求隐藏时互相覆盖。
 */
class BarChrome {
    private var holders by mutableStateOf(0)

    val hidden: Boolean
        get() = holders > 0

    internal fun acquire() {
        holders++
    }

    internal fun release() {
        holders = (holders - 1).coerceAtLeast(0)
    }
}

val LocalBarChrome = compositionLocalOf<BarChrome> {
    error("底栏显隐没有初始化")
}

/** 条件为真期间隐藏底栏，离开组合或条件转假时恢复 */
@Composable
fun HideBottomBar(active: Boolean) {
    val chrome = LocalBarChrome.current
    DisposableEffect(active) {
        if (active) chrome.acquire()
        onDispose { if (active) chrome.release() }
    }
}
