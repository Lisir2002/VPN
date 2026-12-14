package com.riolu.vpn.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * 顶栏搜索的状态。
 *
 * 页面只持有这一份状态：顶栏自己画按钮、展开输入框、收起时清空关键词，
 * 列表用 [query] 过滤即可，不用各页再写一遍开关逻辑。
 */
@Stable
class SearchState(initialQuery: String = "") {

    var query by mutableStateOf(initialQuery)

    /** 输入框是否展开 */
    var active by mutableStateOf(false)
        private set

    /** 有内容没内容都用这个判断按钮高亮 */
    val engaged: Boolean get() = active || query.isNotBlank()

    fun open() {
        active = true
    }

    fun close() {
        active = false
        query = ""
    }

    fun toggle() {
        if (active) close() else open()
    }
}

@Composable
fun rememberSearchState(): SearchState = remember { SearchState() }