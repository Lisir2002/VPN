package com.riolu.vpn.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** 外观模式：跟随系统 / 固定暗色 / 固定亮色 */
enum class ThemeMode { System, Dark, Light }

private const val PREFS = "riolu_theme"
private const val KEY_MODE = "mode"

private fun readMode(context: Context): ThemeMode {
    val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODE, ThemeMode.Dark.name)
        ?: ThemeMode.Dark.name
    return runCatching { ThemeMode.valueOf(raw) }.getOrDefault(ThemeMode.Dark)
}

private fun ThemeMode.persist(context: Context) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_MODE, name).apply()
}

/** 读取当前外观模式并提供切换回调，切换后写入本地持久化 */
@Composable
fun rememberThemeMode(): Pair<ThemeMode, (ThemeMode) -> Unit> {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(readMode(context)) }
    val set: (ThemeMode) -> Unit = { next ->
        mode = next
        next.persist(context)
    }
    return mode to set
}

/** 按模式与系统深浅色解析当前令牌 */
@Composable
fun ThemeMode.resolveTokens(): ColorTokens {
    val systemDark = isSystemInDarkTheme()
    return when (this) {
        ThemeMode.Dark -> DarkTokens
        ThemeMode.Light -> LightTokens
        ThemeMode.System -> if (systemDark) DarkTokens else LightTokens
    }
}
