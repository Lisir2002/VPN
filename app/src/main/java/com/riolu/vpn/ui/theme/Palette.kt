package com.riolu.vpn.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb

/**
 * 主题家族：以中国传统色谱为底，同一套颜色在亮、暗两种底上各有一份。
 *
 * 亮色取宣纸、月白、藕荷这类低饱和纸底，暗色把同一色相压到近黑，
 * 保证层级仍然靠明度建立，颜色只用来定调。
 *
 * 每套主题给一个传统色作锚色：手工调校过的七套直接写死令牌；
 * 其余主题由锚色按固定比例推出亮暗底、纸、墨，新增一套只需加一行。
 */
enum class ThemePalette(
    val label: String,
    val caption: String,
    val anchor: Long,
    internal val handTuned: PaletteSpec? = null,
) {
    Plain("素笺", "灰阶 · 克制", 0xFF1FA35F, PaletteSpec(
        lightBg = 0xFFF2F3F5,
        lightPaper = 0xFFFFFFFF,
        lightInk = 0xFF111315,
        darkBg = 0xFF0A0B0D,
        darkPaper = 0xFF14161A,
        darkInk = 0xFFF2F4F7,
    )),
    // 月白底配黛青字，接近汝窑开片的冷调
    Celadon("天青", "汝窑 · 月白", 0xFF6FB7AE, PaletteSpec(
        lightBg = 0xFFE9EFEF,
        lightPaper = 0xFFFBFDFC,
        lightInk = 0xFF1D3233,
        darkBg = 0xFF0E1515,
        darkPaper = 0xFF151E1E,
        darkInk = 0xFFE7EFEE,
    )),
    // 宣纸底配赭墨字，朱砂作警示
    Cinnabar("朱砂", "宣纸 · 朱砂", 0xFFC4553F, PaletteSpec(
        lightBg = 0xFFF4ECE3,
        lightPaper = 0xFFFFFBF4,
        lightInk = 0xFF392A20,
        darkBg = 0xFF160F0C,
        darkPaper = 0xFF201612,
        darkInk = 0xFFF4E8DA,
    )),
    // 竹影底色偏青绿，文字带一点松烟的灰
    Bamboo("竹青", "竹影 · 松花", 0xFF8FAE63, PaletteSpec(
        lightBg = 0xFFEBF0E7,
        lightPaper = 0xFFFAFCF6,
        lightInk = 0xFF262F1F,
        darkBg = 0xFF0F140D,
        darkPaper = 0xFF171D12,
        darkInk = 0xFFE8EFDD,
    )),
    // 霁蓝底冷而不艳，宝蓝作强调
    Jilan("霁蓝", "霁色 · 宝蓝", 0xFF6E9BC9, PaletteSpec(
        lightBg = 0xFFE8EEF6,
        lightPaper = 0xFFFBFCFE,
        lightInk = 0xFF1A293C,
        darkBg = 0xFF0C1219,
        darkPaper = 0xFF141C26,
        darkInk = 0xFFE3EBF3,
    )),
    // 胭脂偏暖偏粉，底色压到极浅藕荷
    Rouge("胭脂", "胭脂 · 藕荷", 0xFFC06680, PaletteSpec(
        lightBg = 0xFFF7EDEE,
        lightPaper = 0xFFFFFBFB,
        lightInk = 0xFF3A2428,
        darkBg = 0xFF170F11,
        darkPaper = 0xFF211619,
        darkInk = 0xFFF3E3E6,
    )),
    // 墨玉最沉：玄墨底，鎏金调，亮色也是旧纸配浓墨
    InkJade("墨玉", "玄墨 · 鎏金", 0xFFC4A15A, PaletteSpec(
        lightBg = 0xFFF3EFE6,
        lightPaper = 0xFFFFFDF7,
        lightInk = 0xFF292722,
        darkBg = 0xFF121210,
        darkPaper = 0xFF1A1A17,
        darkInk = 0xFFEFE7D7,
    )),

    // 以下由传统色谱锚色推出
    Shidai("石青", "石青 · 苍山", 0xFF1685A9),
    Dianqing("靛青", "靛蓝 · 江天", 0xFF177CB0),
    Xueqing("雪青", "雪青 · 紫棠", 0xFF9C8FD4),
    Daizi("黛紫", "黛紫 · 暮山", 0xFF7A6290),
    Songlv("松绿", "松柏 · 夏木", 0xFF21A675),
    Shilv("石绿", "石绿 · 春山", 0xFF4FAE6B),
    Xinghuang("杏黄", "杏黄 · 新麦", 0xFFE89A3B),
    Tenghuang("藤黄", "藤黄 · 秋篱", 0xFFE8B04A),
    Zheshi("赭石", "赭石 · 土墙", 0xFF845A33),
    Tanse("檀色", "檀木 · 旧香", 0xFFB36D61),
    Chaye("茶色", "茶色 · 晚窗", 0xFFB35C44),
    Ouhe("藕荷", "藕荷 · 罗衣", 0xFFC78CA0),
    DaiLan("黛蓝", "黛蓝 · 远岫", 0xFF5E7390),
    Taoyao("桃夭", "桃夭 · 春枝", 0xFFE89AA8),

    // 高赞国风视频文案中反复出现的传统色
    TianshuiBi("天水碧", "天水 · 染罗", 0xFF7FBFAE),
    Qunqing("群青", "群青 · 空蒙", 0xFF4C8DAE),
    Zhuyin("朱殷", "朱殷 · 绛纱", 0xFFB83A3E),
    Huaqing("花青", "花青 · 远山", 0xFF2E5E8C),
    Gongqiang("宫墙", "宫墙 · 红墙", 0xFF9E2B25),
    Songshi("松石", "松石 · 碧潭", 0xFF46A094),
    Changrong("昌荣紫", "昌荣 · 紫绶", 0xFF7A5C9E),
    Shiyangjin("十样锦", "十样锦 · 群芳", 0xFFC98BA6),
    Meiran("梅染", "梅染 · 疏枝", 0xFF9A6B5F),
    Yangfei("杨妃", "杨妃 · 海棠", 0xFFE06A4E),
    Kujin("库金", "库金 · 织锦", 0xFFC9A24B),
    Puhui("蒲灰", "蒲灰 · 素笺", 0xFFA8A29A),
    Feiquan("飞泉绿", "飞泉 · 新竹", 0xFF5FA88B),
    Haitian("海天蓝", "海天 · 辽阔", 0xFF6E9FB8),
    Ehuang("鹅黄", "鹅黄 · 嫩柳", 0xFFD9C94A),
    Yingge("鹦哥绿", "鹦哥 · 翠羽", 0xFF5C9A6E),
    Yanzhishui("胭脂水", "胭脂水 · 薄施", 0xFFC77A86),
    Facui("法翠", "法翠 · 炉钧", 0xFF3E8E8E),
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
    get() = handTuned ?: deriveSpec(Color(anchor))

/**
 * 由锚色推出亮暗两套令牌：底和纸只染进一点点色相，墨仍贴近中性，
 * 保证阅读层级靠明度，色相只负责定调。
 */
private fun deriveSpec(anchor: Color): PaletteSpec {
    val lightInk = lerp(Color(0xFF111315), anchor, 0.18f)
    val darkInk = lerp(Color(0xFFF2F4F7), anchor, 0.06f)
    return PaletteSpec(
        lightBg = lerp(Color(0xFFF2F3F5), anchor, 0.10f).argb(),
        lightPaper = 0xFFFFFFFF,
        lightInk = lightInk.argb(),
        darkBg = lerp(Color(0xFF0A0B0D), anchor, 0.10f).argb(),
        darkPaper = lerp(Color(0xFF14161A), anchor, 0.14f).argb(),
        darkInk = darkInk.argb(),
    )
}

private fun Color.argb(): Long = toArgb().toLong() and 0xFFFFFFFFL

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
internal fun accentOf(palette: ThemePalette, dark: Boolean): Color {
    val anchor = Color(palette.anchor)
    if (palette.handTuned == null) {
        return if (dark) anchor else lerp(anchor, Color.Black, 0.20f)
    }
    return when (palette) {
        ThemePalette.Plain -> if (dark) Color(0xFF1FA35F) else Color(0xFF17854C)
        ThemePalette.Celadon -> if (dark) Color(0xFF6FB7AE) else Color(0xFF3F7F78)
        ThemePalette.Cinnabar -> if (dark) Color(0xFFC4553F) else Color(0xFFA63B2C)
        ThemePalette.Bamboo -> if (dark) Color(0xFF8FAE63) else Color(0xFF5C7A3F)
        ThemePalette.Jilan -> if (dark) Color(0xFF6E9BC9) else Color(0xFF3A6493)
        ThemePalette.Rouge -> if (dark) Color(0xFFC06680) else Color(0xFF94405A)
        ThemePalette.InkJade -> if (dark) Color(0xFFC4A15A) else Color(0xFF8A6A33)
        else -> anchor
    }
}
