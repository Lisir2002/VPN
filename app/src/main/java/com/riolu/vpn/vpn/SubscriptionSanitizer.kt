package com.riolu.vpn.vpn

/**
 * 订阅配置净化。
 *
 * 订阅内容属于外部输入：只保留与代理、规则相关的顶层段，
 * 其余顶层段（监听端口、控制面、外部 UI、DNS、hosts 等）一律丢弃，
 * 防止被篡改的订阅在本机打开监听端口、替换控制接口或劫持域名解析；
 * 隧道需要的 DNS 段由 CoreManager 写入受控配置。
 *
 * 判定规则以「行首是否顶格」为准：顶格且不是注释的行一律视为新的顶层键，
 * 只有键名（允许被引号包裹）命中白名单才继续保留后续内容，
 * 因此 `"listeners":`、`'hosts':` 这类带引号的写法与不带引号一样会被拦下。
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

    /** 顶格顶层键：键名可带单/双引号，冒号前允许空白；任何其它顶格行都按未知键处理 */
    private val TOP_LEVEL_KEY = Regex("""^(?:"([A-Za-z0-9_-]+)"|'([A-Za-z0-9_-]+)'|([A-Za-z0-9_-]+))\s*:(?:\s|$)""")

    /** 去掉可能存在的 BOM，再按顶格行切分顶层段 */
    fun sanitize(text: String): String {
        val out = StringBuilder()
        var keeping = false
        for (line in text.removePrefix(BOM).lineSequence()) {
            val topLevel = line.isNotEmpty() && !line[0].isWhitespace() && !line.startsWith("#")
            if (topLevel) {
                val key = topLevelKey(line)
                keeping = key != null && key in ALLOWED_TOP_LEVEL_KEYS
            }
            if (keeping) out.appendLine(line)
        }
        return out.toString()
    }

    private fun topLevelKey(line: String): String? {
        val match = TOP_LEVEL_KEY.find(line) ?: return null
        val groups = match.groupValues
        return groups[1].ifEmpty { groups[2].ifEmpty { groups[3] } }
    }

    private const val BOM = "\uFEFF"
}