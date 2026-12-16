package com.riolu.vpn.vpn

import org.json.JSONObject

/**
 * 节点选择分组的规划。
 *
 * 订阅里的分组名与层级由订阅决定，不能假设一定叫「Proxies」：这里根据内核
 * 控制接口返回的分组结构，从主分组向下找到真正包含该节点的选择分组，
 * 返回需要依次写入的链路（外层分组 -> ... -> 直接承载节点的分组）。
 */
internal object NodeGroupPlanner {

    data class ProxyInfo(
        val name: String,
        val type: String,
        val all: List<String>,
    )

    /** 解析控制接口 /proxies 的返回；格式异常返回 null */
    fun parseProxies(json: String): Map<String, ProxyInfo>? = runCatching {
        val root = JSONObject(json).optJSONObject("proxies") ?: return null
        val result = LinkedHashMap<String, ProxyInfo>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val item = root.optJSONObject(key) ?: continue
            val all = item.optJSONArray("all")?.let { array ->
                buildList {
                    for (index in 0 until array.length()) {
                        val value = array.optString(index)
                        if (value.isNotEmpty()) add(value)
                    }
                }
            }.orEmpty()
            result[key] = ProxyInfo(
                name = item.optString("name").ifEmpty { key },
                type = item.optString("type"),
                all = all,
            )
        }
        result
    }.getOrNull()

    /**
     * 规划选中节点的分组链路：优先订阅兜底 MATCH 规则指向的主分组，
     * 再依次尝试「Proxies」、其余选择分组与内核内置的 GLOBAL。
     * 没有任何选择分组能到达该节点时返回 null。
     */
    fun plan(proxies: Map<String, ProxyInfo>, mainGroup: String?, node: String): List<String>? {
        if (node.isBlank() || proxies.isEmpty()) return null
        val roots = buildList {
            if (!mainGroup.isNullOrBlank()) add(mainGroup)
            add(DEFAULT_GROUP)
            proxies.values
                .filter { it.type.equals(SELECTOR, ignoreCase = true) }
                .forEach { add(it.name) }
            add("GLOBAL")
        }.distinct()
        for (root in roots) {
            pathTo(proxies, root, node, emptySet())?.let { return it }
        }
        return null
    }

    private fun pathTo(
        proxies: Map<String, ProxyInfo>,
        groupName: String,
        node: String,
        visiting: Set<String>,
    ): List<String>? {
        if (groupName in visiting) return null
        val group = proxies[groupName] ?: return null
        if (!group.type.equals(SELECTOR, ignoreCase = true)) return null
        if (group.all.contains(node)) return listOf(groupName)
        val next = visiting + groupName
        for (child in group.all) {
            val childInfo = proxies[child] ?: continue
            if (!childInfo.type.equals(SELECTOR, ignoreCase = true)) continue
            val sub = pathTo(proxies, child, node, next)
            if (sub != null) return listOf(groupName) + sub
        }
        return null
    }

    private const val SELECTOR = "Selector"
    private const val DEFAULT_GROUP = "Proxies"
}
