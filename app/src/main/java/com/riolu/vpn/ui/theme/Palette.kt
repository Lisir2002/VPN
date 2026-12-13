package com.riolu.vpn.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * 主题家族：以中国传统色谱为底，同一套颜色在亮、暗两种底上各有一份。
 *
 * 亮色取宣纸、月白、藕荷这类低饱和纸底，暗色把同一色相压到近黑，
 * 保证层级仍然靠明度建立，颜色只用来定调。
 */
enum class ThemePalette(val label: String, val caption: String) {
    Plain("素笺", "灰阶 · 克制"),
    Celadon("天青", "汝窑 · 月白"),
    Cinnabar("朱砂", "宣纸 · 朱砂"),
    Bamboo("竹青", "竹影 · 松花"),
    Jilan("霁蓝", "霁色 · 宝蓝"),
    Rouge("胭脂", "胭脂 · 藕荷"),
    InkJade("墨玉", "玄墨 · 鎏金"),
}

/** 一套主题的六个关键色：亮/暗各自的底、纸、墨 */
internal data class PaletteSpec(
    val lightBg: Long,
    val lightPaper: Long,
    val lightInk: Long,
    val darkBg: Long,
    val darkPaper: Long,
    val darkInk: Long,
)

internal val ThemePalette.spec: PaletteSpec
    get() = when (this) {
        ThemePalette.Plain -> PaletteSpec(
            lightBg = 0xFFF2F3F5,
            lightPaper = 0xFFFFFFFF,
            lightInk = 0xFF111315,
            darkBg = 0xFF0A0B0D,
            darkPaper = 0xFF14161A,
            darkInk = 0xFFF2F4F7,
        )
        // 月白底配黛青字，接近汝窑开片的冷调
        ThemePalette.Celadon -> PaletteSpec(
            lightBg = 0xFFE9EFEF,
            lightPaper = 0xFFFBFDFC,
            lightInk = 0xFF1D3233,
            darkBg = 0xFF0E1515,
            darkPaper = 0xFF151E1E,
            darkInk = 0xFFE7EFEE,
        )
        // 宣纸底配赭墨字，朱砂作警示
        ThemePalette.Cinnabar -> PaletteSpec(
            lightBg = 0xFFF4ECE3,
            lightPaper = 0xFFFFFBF4,
            lightInk = 0xFF392A20,
            darkBg = 0xFF160F0C,
            darkPaper = 0xFF201612,
            darkInk = 0xFFF4E8DA,
        )
        // 竹影底色偏青绿，文字带一点松烟的灰
        ThemePalette.Bamboo -> PaletteSpec(
            lightBg = 0xFFEBF0E7,
            lightPaper = 0xFFFAFCF6,
            lightInk = 0xFF262F1F,
            darkBg = 0xFF0F140D,
            darkPaper = 0xFF171D12,
            darkInk = 0xFFE8EFDD,
        )
        // 霁蓝底冷而不艳，宝蓝作强调
        ThemePalette.Jilan -> PaletteSpec(
            lightBg = 0xFFE8EEF6,
            lightPaper = 0xFFFBFCFE,
            lightInk = 0xFF1A293C,
            darkBg = 0xFF0C1219,
            darkPaper = 0xFF141C26,
            darkInk = 0xFFE3EBF3,
        )
        // 胭脂偏暖偏粉，底色压到极浅藕荷
        ThemePalette.Rouge -> PaletteSpec(
            lightBg = 0xFFF7EDEE,
            lightPaper = 0xFFFFFBFB,
            lightInk = 0xFF3A2428,
            darkBg = 0xFF170F11,
            darkPaper = 0xFF211619,
            darkInk = 0xFFF3E3E6,
        )
        // 墨玉最沉：玄墨底，鎏金调，亮色也是旧纸配浓墨
        ThemePalette.InkJade -> PaletteSpec(
            lightBg = 0xFFF3EFE6,
            lightPaper = 0xFFFFFDF7,
            lightInk = 0xFF292722,
            darkBg = 0xFF121210,
            darkPaper = 0xFF1A1A17,
            darkInk = 0xFFEFE7D7,
        )
    }

/** 解析这套主题在指定明暗下的完整令牌 */
internal fun ThemePalette.tokens(dark: Boolean): ColorTokens {
    val s = spec
    return if (dark) {
        buildTokens(Color(s.darkBg), Color(s.darkPaper), Color(s.darkInk), true)
    } else {
        buildTokens(Color(s.lightBg), Color(s.lightPaper), Color(s.lightInk), false)
    }
}

/**
 * 由底、纸、墨三色推出全部层级：
 * 填充、分割、描边都是底与墨的中间值，只有明度差，不引入第二种色相。
 */
private fun buildTokens(bg: Color, paper: Color, ink: Color, dark: Boolean): ColorTokens {
    val fill = lerp(bg, ink, if (dark) 0.10f else 0.05f)
    val divider = lerp(bg, ink, if (dark) 0.12f else 0.09f)
    val border = lerp(bg, ink, if (dark) 0.24f else 0.18f)
    return ColorTokens(
        isDark = dark,
        bgBase = bg,
        bgSurface = paper,
        bgRaised = if (dark) lerp(paper, ink, 0.05f) else paper,
        bgFill = fill,
        overlay = if (dark) Color(0x99000000) else Color(0x66000000),
        divider = divider,
        border = border,
        borderStrong = lerp(ink, bg, 0.10f),
        textPrimary = ink,
        textSecondary = lerp(ink, bg, 0.32f),
        textTertiary = lerp(ink, bg, 0.52f),
        textDisabled = lerp(ink, bg, 0.72f),
        textInverse = paper,
        status = if (dark) DarkTokens.status else LightTokens.status,
        data = if (dark) DarkTokens.data else LightTokens.data,
    )
}

/** 主题卡上的四色预览：底、纸、墨、点缀 */
internal fun ThemePalette.previewSwatches(dark: Boolean): List<Color> {
    val s = spec
    val ink = Color(if (dark) s.darkInk else s.lightInk)
    return listOf(
        Color(if (dark) s.darkBg else s.lightBg),
        Color(if (dark) s.darkPaper else s.lightPaper),
        ink,
        accentOf(this, dark),
    )
}

/** 每套主题的点缀色，用作预览色块与强调 */
internal fun accentOf(palette: ThemePalette, dark: Boolean): Color = when (palette) {
    ThemePalette.Plain -> if (dark) Color(0xFF1FA35F) else Color(0xFF17854C)
    ThemePalette.Celadon -> if (dark) Color(0xFF6FB7AE) else Color(0xFF3F7F78)
    ThemePalette.Cinnabar -> if (dark) Color(0xFFC4553F) else Color(0xFFA63B2C)
    ThemePalette.Bamboo -> if (dark) Color(0xFF8FAE63) else Color(0xFF5C7A3F)
    ThemePalette.Jilan -> if (dark) Color(0xFF6E9BC9) else Color(0xFF3A6493)
    ThemePalette.Rouge -> if (dark) Color(0xFFC06680) else Color(0xFF94405A)
    ThemePalette.InkJade -> if (dark) Color(0xFFC4A15A) else Color(0xFF8A6A33)
}
