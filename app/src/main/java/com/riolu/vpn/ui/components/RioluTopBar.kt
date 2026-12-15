package com.riolu.vpn.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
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
 * 顶栏图标按钮的外扩量：48dp 触控区里 24dp 图标居中，两侧各有 12dp 空白。
 * 顶栏把整行左右留白收窄 12dp，让图标边缘正好落在 20dp 的内容边距上。
 */
internal val TopBarIconOverhang = 12.dp

/** 顶栏整行留白：内容边距减去图标外扩量 */
internal val TopBarSidePadding = ScreenPadding - TopBarIconOverhang

/**
 * 全站唯一的页面顶栏。
 *
 * 位置、高度、内边距、状态栏留白都固定在这里，页面只交代标题、返回动作和右侧按钮，
 * 不再各自写一遍顶栏，也就不会再出现这页高一点、那页压到状态栏的问题。
 *
 * 顶栏自己让出状态栏：调用方的根布局不要再加状态栏内边距，否则会叠成两倍。
 * 标题槽只放文字，不接受图标前缀；左右图标按钮的图标边缘与 20dp 内容边距对齐。
 *
 * @param title 标题，单行，过长省略
 * @param subtitle 标题下的一句话，放数量、状态这类信息
 * @param onBack 传了就在左侧画返回键，二级页与覆盖页都用这个
 * @param help 传了就在右侧画问号按钮，点击弹出页面说明
 * @param search 传了就在右侧放搜索按钮，点开时标题行整行换成输入框，收起时清空关键词
 * @param actions 右侧动作，按钮顺序即书写顺序
 */
@Composable
fun RioluTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    help: HelpContent? = null,
    search: SearchState? = null,
    searchHint: String = "搜索",
    actions: @Composable RowScope.() -> Unit = {},
) {
    val t = LocalTokens.current
    val searching = search?.active == true
    val keyboard = LocalSoftwareKeyboardController.current
    // 搜索展开时返回键先收起搜索，不直接退页面
    BackHandler(enabled = searching) {
        search?.close()
        keyboard?.hide()
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ScreenHeaderHeight)
                .padding(horizontal = TopBarSidePadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            // 标题行与搜索行共用一个槽位，切换时淡入淡出并轻微横移，各页面观感一致
            AnimatedContent(
                targetState = searching,
                transitionSpec = {
                    (fadeIn(tween(160)) + slideInHorizontally(tween(160)) { it / 10 }) togetherWith
                        (fadeOut(tween(120)) + slideOutHorizontally(tween(120)) { -it / 10 })
                },
                label = "topBarSearch",
            ) { inSearch ->
                if (inSearch && search != null) {
                    SearchRow(state = search, hint = searchHint)
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onBack != null) {
                            RioluIconButton(
                                icon = RioluIcons.back,
                                contentDescription = "返回",
                                onClick = onBack,
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                // 没有返回键时把标题推回 20dp 内容边距，与下方正文对齐
                                .padding(start = if (onBack == null) TopBarIconOverhang else 0.dp),
                        ) {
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
                        if (help != null) {
                            HelpIconButton(content = help)
                        }
                        if (search != null) {
                            RioluIconButton(
                                icon = RioluIcons.search,
                                contentDescription = "搜索",
                                tint = if (search.engaged) t.textPrimary else t.textSecondary,
                                onClick = { search.toggle() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 顶栏里的搜索输入行。
 *
 * 与标题行同一高度、同一圆角、同一底色，展开后自动抢焦点弹键盘，
 * 关闭时清空关键词，列表随之恢复全量。
 */
@Composable
private fun SearchRow(state: SearchState, hint: String) {
    val t = LocalTokens.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    // 等切换动画跑一小段再抢焦点，键盘弹起不会打断过渡
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(140)
        runCatching { focusRequester.requestFocus() }
        keyboard?.show()
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TopBarIconOverhang),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(40.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(t.bgFill)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = RioluIcons.search,
                contentDescription = null,
                tint = t.textSecondary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (state.query.isEmpty()) {
                    Text(text = hint, style = RioluType.body, color = t.textTertiary, maxLines = 1)
                }
                BasicTextField(
                    value = state.query,
                    onValueChange = { state.query = it },
                    singleLine = true,
                    textStyle = RioluType.body.copy(color = t.textPrimary),
                    cursorBrush = SolidColor(t.textPrimary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
            if (state.query.isNotEmpty()) {
                Icon(
                    imageVector = RioluIcons.close,
                    contentDescription = "清空搜索",
                    tint = t.textTertiary,
                    modifier = Modifier
                        .size(18.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { state.query = "" },
                )
            }
        }
        Text(
            text = "取消",
            style = RioluType.body,
            color = t.textSecondary,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable {
                    keyboard?.hide()
                    state.close()
                }
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

/** 顶栏与正文之间的间距，让固定槽位和滚动内容之间有呼吸 */
@Composable
fun HeaderGap() {
    Spacer(modifier = Modifier.height(RioluSpace.xs))
}
