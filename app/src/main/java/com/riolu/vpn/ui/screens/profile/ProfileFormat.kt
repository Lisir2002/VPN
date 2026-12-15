package com.riolu.vpn.ui.screens.profile

import com.riolu.vpn.core.model.UserSummary
import com.riolu.vpn.core.model.VpnStatus
import com.riolu.vpn.core.model.toTrafficGb
import java.text.SimpleDateFormat
import java.util.Locale
import com.riolu.vpn.core.model.formatBytes

internal fun expiryText(user: UserSummary?): String {
    val raw = user?.expiredAt?.trim().orEmpty()
    if (raw.isEmpty() || raw == "-") return "不限时"
    val parsed = runCatching {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(raw)
    }.getOrNull()
    return parsed?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(it) } ?: raw
}

internal fun trafficTag(user: UserSummary?): String {
    val used = user?.usedGb.toTrafficGb() ?: return "流量未知"
    val total = user?.totalGb.toTrafficGb() ?: return "流量未知"
    return if (used >= total) "流量已用尽" else "流量可用"
}

/** 已用比例，算不出返回 null */
internal fun trafficFraction(user: UserSummary?): Float? {
    val used = user?.usedGb.toTrafficGb() ?: return null
    val total = user?.totalGb.toTrafficGb() ?: return null
    if (total <= 0) return null
    return (used / total).toFloat().coerceIn(0f, 1f)
}

internal fun statusText(status: VpnStatus): String = when (status) {
    is VpnStatus.Connected -> "已连接"
    is VpnStatus.Connecting -> "正在连接"
    is VpnStatus.Failed -> "连接失败"
    VpnStatus.Disconnected -> "未连接"
}

internal fun themeModeLabel(mode: com.riolu.vpn.ui.theme.ThemeMode): String = when (mode) {
    com.riolu.vpn.ui.theme.ThemeMode.System -> "跟随系统"
    com.riolu.vpn.ui.theme.ThemeMode.Dark -> "暗色"
    com.riolu.vpn.ui.theme.ThemeMode.Light -> "亮色"
}

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = listOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    return String.format(Locale.US, "%.1f %s", value, units[index])
}

internal fun formatSpeed(bps: Long): String =
    if (bps <= 0) "—" else "${formatBytes(bps)}/s"
