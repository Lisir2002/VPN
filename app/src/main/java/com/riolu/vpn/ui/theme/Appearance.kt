package com.riolu.vpn.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * 内置字体：系统黑体与系统等宽都随系统提供，不需要下载。
 *
 * 其余字体由发布页的资源包目录下发，装不装、装哪个都由用户决定，
 * 所以字体选项用字符串 id 记录，不写死成枚举。
 */
enum class AppFont(val id: String, val label: String) {
    System("system", "黑体"),
    Mono("mono", "等宽"),
}

/** 资源包字体的 id 前缀，后面接包名 */
const val FONT_PACK_PREFIX = "pack:"

/** 字号比例：全局等比缩放，标题与正文一起变，不改层级关系 */
enum class FontScale(val label: String, val factor: Float) {
    Compact("紧凑", 0.9f),
    Standard("标准", 1.0f),
    Large("较大", 1.14f),
    XLarge("特大", 1.28f),
}

/** 外观设置：深浅模式 + 主题家族 + 字体 + 字号 */
data class Appearance(
    val mode: ThemeMode = ThemeMode.System,
    val palette: ThemePalette = ThemePalette.Plain,
    val fontId: String = AppFont.System.id,
    val scale: FontScale = FontScale.Standard,
)

private const val PREFS = "riolu_theme"
private const val KEY_MODE = "mode"
private const val KEY_PALETTE = "palette"
private const val KEY_FONT = "font"
private const val KEY_SCALE = "scale"

private fun readAppearance(context: Context): Appearance {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val mode = prefs.getString(KEY_MODE, ThemeMode.System.name)
        ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
        ?: ThemeMode.System
    val palette = prefs.getString(KEY_PALETTE, ThemePalette.Plain.name)
        ?.let { runCatching { ThemePalette.valueOf(it) }.getOrNull() }
        ?: ThemePalette.Plain
    val fontId = migrateFontId(prefs.getString(KEY_FONT, null))
    val scale = prefs.getString(KEY_SCALE, FontScale.Standard.name)
        ?.let { runCatching { FontScale.valueOf(it) }.getOrNull() }
        ?: FontScale.Standard
    return Appearance(mode = mode, palette = palette, fontId = fontId, scale = scale)
}

/** 早期版本把字体存成枚举名，这里转成 id，老用户的设置不会丢 */
private fun migrateFontId(raw: String?): String = when (raw) {
    null, "", "System" -> AppFont.System.id
    "Mono" -> AppFont.Mono.id
    "Serif" -> FONT_PACK_PREFIX + "serif"
    else -> raw
}

private fun Appearance.persist(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putString(KEY_MODE, mode.name)
        .putString(KEY_PALETTE, palette.name)
        .putString(KEY_FONT, fontId)
        .putString(KEY_SCALE, scale.name)
        .apply()
}

/** 读取外观设置并提供整份更新回调，写入本地持久化 */
@Composable
fun rememberAppearance(): Pair<Appearance, (Appearance) -> Unit> {
    val context = LocalContext.current
    var appearance by remember { mutableStateOf(readAppearance(context)) }
    val update: (Appearance) -> Unit = { next ->
        appearance = next
        next.persist(context)
    }
    return appearance to update
}

/** 按模式与系统深浅色解析当前令牌 */
@Composable
fun Appearance.resolveTokens(): ColorTokens {
    val systemDark = isSystemInDarkTheme()
    val dark = when (mode) {
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
        ThemeMode.System -> systemDark
    }
    return palette.tokens(dark)
}

/** 当前是否落在暗色底上，供预览与文案使用 */
@Composable
fun Appearance.isDarkNow(): Boolean {
    val systemDark = isSystemInDarkTheme()
    return when (mode) {
        ThemeMode.Dark -> true
        ThemeMode.Light -> false
        ThemeMode.System -> systemDark
    }
}

/** 一行式摘要：朱砂 · 宋体 · 标准。字体名由资源包目录给出，这里只负责拼接 */
fun Appearance.summary(fontLabel: String): String =
    "${palette.label} · $fontLabel · ${scale.label}"
