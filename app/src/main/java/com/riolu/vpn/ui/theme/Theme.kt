package com.riolu.vpn.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val RioluScheme = lightColorScheme(
    primary = DarkTokens.textPrimary,
    onPrimary = DarkTokens.textInverse,
    primaryContainer = DarkTokens.bgFill,
    onPrimaryContainer = DarkTokens.textPrimary,
    secondary = DarkTokens.bgFill,
    onSecondary = DarkTokens.textPrimary,
    background = DarkTokens.bgBase,
    onBackground = DarkTokens.textPrimary,
    surface = DarkTokens.bgSurface,
    onSurface = DarkTokens.textPrimary,
    surfaceVariant = DarkTokens.bgFill,
    onSurfaceVariant = DarkTokens.textSecondary,
    outline = DarkTokens.border,
    outlineVariant = DarkTokens.divider,
)

@Composable
private fun rioluTypography(): Typography = Typography(
    displayLarge = RioluType.display,
    displayMedium = RioluType.title,
    displaySmall = RioluType.headline,
    headlineMedium = RioluType.headline,
    bodyLarge = RioluType.body,
    bodyMedium = RioluType.body,
    labelLarge = RioluType.label,
    labelSmall = RioluType.caption,
)

/**
 * 全站默认暗色令牌。状态色通过令牌层语义属性取用，MaterialTheme 色板只作兜底映射。
 */
@Composable
fun RioluTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RioluScheme,
        typography = rioluTypography(),
        content = content,
    )
}
