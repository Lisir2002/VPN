package com.riolu.vpn.vpn

/**
 * 订阅配置净化。
 *
 * 订阅内容属于外部输入：只保留与代理、规则相关的顶层段，
 * 其余顶层段（监听端口、控制面、外部 UI、DNS、hosts 等）一律丢弃，
 * 防止被篡改的订阅在本机打开监听端口、替换控制接口或劫持域名解析；
 * 隧道需要的 DNS 段由 CoreManager 写入受控配置。
 */
internal object SubscriptionSanitizer {

    /** 允许保留的顶层段：均为节点、分组与规则数据，不含任何监听或控制面配置 */
    private val ALLOWED_TOP_LEVEL_KEYS = setOf(
        "proxies",
        "proxy-groups",
        "proxy-providers",
        "rules",
        "rule-providers",
        "sub-rules",
        "sniffer",
        "unified-delay",
        "tcp-concurrent",
    )

    private val TOP_LEVEL_KEY = Regex("""^([A-Za-z0-9_-]+):""")

    fun sanitize(text: String): String {
        val out = StringBuilder()
        var keeping = false
        for (line in text.lineSequence()) {
            val topKey = TOP_LEVEL_KEY.find(line)?.groupValues?.get(1)
            if (topKey != null) keeping = topKey in ALLOWED_TOP_LEVEL_KEYS
            if (keeping) out.appendLine(line)
        }
        return out.toString()
    }
}
