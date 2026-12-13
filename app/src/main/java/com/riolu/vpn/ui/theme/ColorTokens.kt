package com.riolu.vpn.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 全站配色令牌。
 *
 * 灰阶负责建立层次，彩色只承担信号职责：状态指示、数据含义、交互反馈。
 * 每一处彩色都必须能用一句话说清「这里为什么有色」。
 * 暗色为主场景，亮色为可选映射。
 */
data class ColorTokens(
    /** 是否暗色主题 */
    val isDark: Boolean,
    /** 页面底 */
    val bgBase: Color,
    /** 卡片、列表行、输入框底 */
    val bgSurface: Color,
    /** 弹窗、抽屉、浮层 */
    val bgRaised: Color,
    /** 胶囊、标签、未选控件底 */
    val bgFill: Color,
    /** 抽屉与弹窗遮罩 */
    val overlay: Color,
    /** 极弱分割线 */
    val divider: Color,
    /** 组件边框、选中态描边 */
    val border: Color,
    /** 聚焦环、强描边 */
    val borderStrong: Color,
    /** 标题、正文、关键数字 */
    val textPrimary: Color,
    /** 次要说明、副标题 */
    val textSecondary: Color,
    /** 辅助信息、时间戳、未测速占位 */
    val textTertiary: Color,
    /** 禁用态 */
    val textDisabled: Color,
    /** 反色按钮上的文字 */
    val textInverse: Color,
    /** 语义状态色 */
    val status: StatusColors,
    /** 数据色阶：延迟、丢包、吞吐共用 */
    val data: DataRamp,
)

/** 语义状态色：base 用于亮色场景，dark 用于暗色场景，fill 为 8%~12% 透明度的弱化填充底 */
data class StatusColors(
    val success: Color,
    val successDark: Color,
    val successFill: Color,
    val progress: Color,
    val progressDark: Color,
    val progressFill: Color,
    val warning: Color,
    val warningDark: Color,
    val warningFill: Color,
    val danger: Color,
    val dangerDark: Color,
    val dangerFill: Color,
    val info: Color,
    val infoDark: Color,
    val infoFill: Color,
)

/**
 * 数据色阶，从冷到暖四档。
 * 必须与数字或尺寸同时出现，不允许只靠颜色表达档位。
 */
data class DataRamp(
    /** 优：延迟 < 50ms */
    val good: Color,
    /** 良：延迟 50~149ms */
    val fair: Color,
    /** 中：延迟 150~299ms */
    val poor: Color,
    /** 差：延迟 ≥ 300ms 或超时 */
    val bad: Color,
)

/** 暗色令牌：主场景 */
val DarkTokens = ColorTokens(
    isDark = true,
    bgBase = Color(0xFF0A0B0D),
    bgSurface = Color(0xFF14161A),
    bgRaised = Color(0xFF1C1F24),
    bgFill = Color(0xFF1E2024),
    overlay = Color(0x99000000),
    divider = Color(0xFF1C1E22),
    border = Color(0xFF2A2D33),
    borderStrong = Color(0xFF6B7078),
    textPrimary = Color(0xFFF2F4F7),
    textSecondary = Color(0xFFA8ADB7),
    textTertiary = Color(0xFF7A8089),
    textDisabled = Color(0xFF4A4F57),
    textInverse = Color(0xFF0A0B0D),
    status = StatusColors(
        success = Color(0xFF17854C),
        successDark = Color(0xFF1FA35F),
        successFill = Color(0x1F1FA35F),
        progress = Color(0xFF1F6FD0),
        progressDark = Color(0xFF2F8FF0),
        progressFill = Color(0x1F2F8FF0),
        warning = Color(0xFFA8650D),
        warningDark = Color(0xFFC97B16),
        warningFill = Color(0x1FC97B16),
        danger = Color(0xFFC62F33),
        dangerDark = Color(0xFFE5484D),
        dangerFill = Color(0x1FE5484D),
        info = Color(0xFF5B6E86),
        infoDark = Color(0xFF7C8EA6),
        infoFill = Color(0x1F7C8EA6),
    ),
    data = DataRamp(
        good = Color(0xFF1EA7B8),
        fair = Color(0xFFB79A1E),
        poor = Color(0xFFD97E1F),
        bad = Color(0xFFE5484D),
    ),
)

/** 亮色令牌 */
val LightTokens = ColorTokens(
    isDark = false,
    bgBase = Color(0xFFF2F3F5),
    bgSurface = Color(0xFFFFFFFF),
    bgRaised = Color(0xFFFFFFFF),
    bgFill = Color(0xFFECEEF1),
    overlay = Color(0x66000000),
    divider = Color(0xFFE6E8EB),
    border = Color(0xFFD5D8DD),
    borderStrong = Color(0xFF111315),
    textPrimary = Color(0xFF111315),
    textSecondary = Color(0xFF4A4F57),
    textTertiary = Color(0xFF666B73),
    textDisabled = Color(0xFFA8ADB7),
    textInverse = Color(0xFFFFFFFF),
    status = StatusColors(
        success = Color(0xFF17854C),
        successDark = Color(0xFF1FA35F),
        successFill = Color(0x1A17854C),
        progress = Color(0xFF1F6FD0),
        progressDark = Color(0xFF2F8FF0),
        progressFill = Color(0x1A1F6FD0),
        warning = Color(0xFFA8650D),
        warningDark = Color(0xFFC97B16),
        warningFill = Color(0x1AA8650D),
        danger = Color(0xFFC62F33),
        dangerDark = Color(0xFFE5484D),
        dangerFill = Color(0x1AC62F33),
        info = Color(0xFF5B6E86),
        infoDark = Color(0xFF7C8EA6),
        infoFill = Color(0x1A5B6E86),
    ),
    data = DataRamp(
        good = Color(0xFF178C9B),
        fair = Color(0xFF8F7B18),
        poor = Color(0xFFB3660F),
        bad = Color(0xFFC62F33),
    ),
)

/** 当前主题使用的令牌，默认暗色 */
val LocalTokens = staticCompositionLocalOf { DarkTokens }

/** 当前主题下的语义色：暗色用 dark 变体，亮色用 base */
val ColorTokens.successColor: Color get() = if (isDark) status.successDark else status.success
val ColorTokens.progressColor: Color get() = if (isDark) status.progressDark else status.progress
val ColorTokens.warningColor: Color get() = if (isDark) status.warningDark else status.warning
val ColorTokens.dangerColor: Color get() = if (isDark) status.dangerDark else status.danger
val ColorTokens.infoColor: Color get() = if (isDark) status.infoDark else status.info

/**
 * 延迟配色：绿 → 橘黄 → 棕 → 最深色 → 红，五档递进。
 * 分档口径固定为 80 / 200 / 800ms，超过 800ms 但能连通用正文色，
 * 测速超时用危险色，未测速用三级文字色。
 */
fun ColorTokens.latencyColor(delay: Int?, timeout: Boolean = false): Color = when {
    timeout -> dangerColor
    delay == null -> textTertiary
    delay <= 80 -> if (isDark) Color(0xFF35C77B) else Color(0xFF16A34A)
    delay <= 200 -> if (isDark) Color(0xFFE2A83A) else Color(0xFFE08A00)
    delay <= 800 -> if (isDark) Color(0xFFC08245) else Color(0xFF8B4513)
    else -> textPrimary
}
