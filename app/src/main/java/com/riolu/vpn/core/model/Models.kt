package com.riolu.vpn.core.model

import java.util.Locale

/** 用户摘要：来自每个已登录页面内嵌的同一份数据 */
data class UserSummary(
    val email: String,
    val balance: String,
    val plan: String,
    val expiredAt: String,
    val usedGb: String,
    val totalGb: String,
)

/**
 * 门户给的流量是带单位的文本，例如 "479.85GB"、"800 GB"。
 * 统一换算成 GB，解析不了返回 null。
 */
fun String?.toTrafficGb(): Double? {
    val raw = this?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val match = TRAFFIC_REGEX.find(raw) ?: return null
    val value = match.groupValues[1].toDoubleOrNull() ?: return null
    return when (match.groupValues[2].uppercase(Locale.US)) {
        "B" -> value / BYTES_PER_GB
        "KB" -> value / BYTES_PER_GB * 1024
        "MB" -> value / 1024
        "TB" -> value * 1024
        else -> value
    }
}

private val TRAFFIC_REGEX = Regex("""^([0-9]+(?:\.[0-9]+)?)\s*([KMGT]?B)?$""", RegexOption.IGNORE_CASE)
private const val BYTES_PER_GB = 1024.0 * 1024 * 1024

/** 流量数值展示：小于 100 保留一位小数 */
fun formatGb(value: Double): String =
    if (value >= 100) String.format(Locale.US, "%.0f", value)
    else String.format(Locale.US, "%.1f", value)

/** 「已用 / 总量」文本；数据缺失时给出占位 */
fun UserSummary?.trafficText(): String {
    val used = this?.usedGb.toTrafficGb()
    val total = this?.totalGb.toTrafficGb()
    return if (used != null && total != null) "${formatGb(used)} / ${formatGb(total)} GB" else "—"
}

/** 门户节点列表里的一条记录 */
data class NodeInfo(
    val id: Long,
    val type: String,
    val name: String,
    val rate: String,
    val online: Boolean,
) {
    /** 结构化后的展示信息，界面只从这里取文案 */
    val display: NodeDisplay by lazy { parseNodeDisplay(rawName = name, id = id) }

    /** 名称里的地区关键词，用于分组 */
    val region: String get() = display.region

    /** 国家或地区 */
    val country: String get() = display.region

    /** 所属大洲 */
    val continent: String
        get() = regionOfKeyword(name.plainName())?.continent ?: "其他"

    /**
     * 列表左侧旗帜的 ISO 两位代码：开头的旗帜优先，其次按地区关键词取，
     * 再退到名称里任意位置出现的旗帜；认不出时为空串，界面画地球占位。
     * 用代码而不是 emoji，旗帜由本地图片提供，不依赖系统字体。
     */
    val flagCode: String
        get() = (
            name.leadingFlag()?.let { regionOfFlag(it)?.code }
                ?: regionOfKeyword(name.plainName())?.code
                ?: name.anyFlag()?.let { regionOfFlag(it)?.code }
            ).orEmpty()

    /** 列表展示名：地区 + 编号，任何情况下都不会为空 */
    val displayName: String get() = display.title

    /** 名称里附带的其他说明 */
    val note: String get() = display.note

    /** 协议名，统一大写 */
    val protocolLabel: String get() = protocolLabelOf(type)

    /** 线路类型：只有节点名里写明时才给值 */
    val lineLabel: String? get() = name.lineLabelOrNull()

    /** 倍率标签 */
    val rateLabel: String get() = rateLabelOf(rate)
}

/** 流量明细一行 */
data class FlowRecord(
    val date: String,
    val upload: String,
    val download: String,
    val rate: String,
    val total: String,
)

/** 实时速率，单位字节每秒 */
data class Speed(val up: Long = 0L, val down: Long = 0L)

/** 全量测速的进度：done 为已测完的节点数，total 为参与测速的总数 */
data class TestProgress(val done: Int, val total: Int) {
    val fraction: Float
        get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
}

/** 隧道状态 */
sealed interface VpnStatus {
    data object Disconnected : VpnStatus
    data object Connecting : VpnStatus
    data class Connected(val node: String) : VpnStatus
    data class Failed(val message: String) : VpnStatus
}

/** 登录状态 */
sealed interface AuthState {
    data object Checking : AuthState
    data object LoggedOut : AuthState
    /** 游客模式：未登录也能进入应用使用本地设置，账号与订阅相关功能需要登录后才有 */
    data object Guest : AuthState
    data object LoggedIn : AuthState
}
