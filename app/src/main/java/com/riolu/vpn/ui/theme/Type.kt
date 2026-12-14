package com.riolu.vpn.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.riolu.vpn.ui.fonts.FontCatalog
import com.riolu.vpn.ui.fonts.FontPackState
import com.riolu.vpn.ui.fonts.FontStore

/**
 * 全站字体族与字号比例。
 *
 * 字体只换字族，不换字形内容：黑体、内置宋体、等宽三档都由系统或内置资源提供，
 * 缺字时回退由系统决定。字号比例是等比缩放，层级关系（标题 / 正文 / 注释）不变。
 */

val LocalAppFont = staticCompositionLocalOf { AppFont.System.id }
val LocalFontScale = staticCompositionLocalOf { FontScale.Standard }

/**
 * 当前字体族。
 *
 * 安装包里只有系统字体，宋体这类需要下载的字体从资源包目录按文件读取，
 * 没装或装坏时退回系统字体，界面不会因为缺字而空白。
 */
@Composable
fun appFontFamily(fontId: String = LocalAppFont.current): FontFamily {
    val context = LocalContext.current
    // 订阅安装状态与资源包目录：下载完成或目录更新时，页面要立刻换成新字形
    val packStates by FontStore.states.collectAsState()
    val packs by FontCatalog.packs.collectAsState()
    if (fontId == AppFont.System.id) return FontFamily.Default
    if (fontId == AppFont.Mono.id) return FontFamily.Monospace

    val pack = packs.firstOrNull { it.fontId == fontId } ?: return FontFamily.Default
    val state = packStates[pack.id]
    val ready = state is FontPackState.Installed || FontStore.isInstalled(context, pack)
    if (!ready) return FontFamily.Default
    return remember(state, pack.sha256) { FontStore.family(context, pack) } ?: FontFamily.Default
}

/**
 * 排版层级：字号、字重、字距、斜体四件事建立层级，不再靠字体家族区分。
 * 每个样式都是可组合属性，跟随主题里的字体与比例变化。
 */
object RioluType {

    @Composable
    private fun style(
        size: Int,
        weight: FontWeight,
        lineHeightRatio: Float = 1.5f,
        italic: Boolean = false,
        tracking: Float = 0.02f,
    ): TextStyle {
        val factor = LocalFontScale.current.factor
        val scaled = size * factor
        return TextStyle(
            fontFamily = appFontFamily(),
            fontSize = scaled.sp,
            fontWeight = weight,
            letterSpacing = (scaled * tracking).sp,
            lineHeight = (scaled * lineHeightRatio).sp,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
        )
    }

    /** 页面主标题，28sp 加粗 */
    val display: TextStyle
        @Composable get() = style(28, FontWeight.Bold, 1.28f)

    /** 页面标题，24sp 半粗 */
    val title: TextStyle
        @Composable get() = style(24, FontWeight.SemiBold, 1.33f)

    /** 区块标题，19sp 半粗 */
    val headline: TextStyle
        @Composable get() = style(19, FontWeight.SemiBold, 1.37f)

    /** 正文，15sp 常规 */
    val body: TextStyle
        @Composable get() = style(15, FontWeight.Normal, 1.6f)

    /** 强调正文：同字号中粗 */
    val bodyStrong: TextStyle
        @Composable get() = style(15, FontWeight.Medium, 1.6f)

    /** 按钮与标签文字 */
    val label: TextStyle
        @Composable get() = style(15, FontWeight.Medium, 1.33f)

    /** 辅助信息，12sp */
    val caption: TextStyle
        @Composable get() = style(12, FontWeight.Normal, 1.5f, tracking = 0.01f)

    /** 辅助信息，13sp */
    val captionLarge: TextStyle
        @Composable get() = style(13, FontWeight.Normal, 1.54f, tracking = 0.01f)

    /** 注释文字：12sp 斜体 */
    val footnote: TextStyle
        @Composable get() = style(12, FontWeight.Normal, 1.5f, italic = true, tracking = 0.01f)

    /** 价格数字 */
    val price: TextStyle
        @Composable get() = style(22, FontWeight.SemiBold, 1.18f)

    /** 货币符号 */
    val priceSymbol: TextStyle
        @Composable get() = style(14, FontWeight.Normal, 1.85f)
}
