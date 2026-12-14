package com.riolu.vpn.ui.fonts

import com.riolu.vpn.ui.theme.AppFont
import java.util.Locale

/** 资源包里的一个字形文件：文件名与它对应的字重 */
data class FontPackFile(val fileName: String, val weight: Int)

/**
 * 字体资源包。
 *
 * 安装包里只留系统字体，其余字体做成资源包放在发布页，用户按需下载，
 * 这样安装包不会被十几兆的字形撑大，也不用为了瘦身把字形裁掉。
 */
data class FontPack(
    val id: String,
    val label: String,
    val note: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    val files: List<FontPackFile>,
)

object FontPacks {

    const val SERIF_ID = "serif"

    /** 完整思源宋体：常规与中粗两档，覆盖全字集 */
    val serif = FontPack(
        id = SERIF_ID,
        label = "宋体",
        note = "完整思源宋体，含常规与中粗两档",
        url = "https://github.com/Lisir2002/VPN/releases/download/v0.0.1-fonts/serif.zip",
        sizeBytes = 19_938_784L,
        sha256 = "84629d7be4e01c9d96c7d258536aa54fb5f4f95be3afecb744e3ade76ba5bf90",
        files = listOf(
            FontPackFile(fileName = "noto_serif_sc_regular.otf", weight = 400),
            FontPackFile(fileName = "noto_serif_sc_semibold.otf", weight = 600),
        ),
    )

    val all = listOf(serif)

    /** 某个字体选项对应的资源包；系统字体与系统等宽不需要下载 */
    fun of(font: AppFont): FontPack? = when (font) {
        AppFont.Serif -> serif
        AppFont.System, AppFont.Mono -> null
    }

    /** 体积文案，例如 19.9 MB */
    fun sizeText(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
}