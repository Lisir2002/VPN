package com.riolu.vpn.net

/**
 * 订阅里节点条目的解析：只取测速需要的服务器与端口。
 *
 * 订阅的 proxies 段是每行一条的流式写法，字段顺序不固定，
 * 所以按字段名逐个匹配，不依赖顺序。
 */
object SubscriptionParser {

    data class Endpoint(val name: String, val server: String, val port: Int)

    private val nameRegex =
        Regex("""(?:^|[\s,{])name:\s*(?:'([^']*)'|"([^"]*)"|([^,}]+?))\s*(?:,|\})""")
    private val serverRegex = Regex("""(?:^|[\s,{])server:\s*([^,}\s]+)""")
    private val portRegex = Regex("""(?:^|[\s,{])port:\s*(\d+)""")

    fun endpoints(yaml: String): List<Endpoint> {
        val result = mutableListOf<Endpoint>()
        var inProxies = false

        yaml.lineSequence().forEach { line ->
            if (line.isNotBlank() && !line.first().isWhitespace()) {
                inProxies = line.startsWith("proxies:")
                return@forEach
            }
            if (!inProxies || !line.trimStart().startsWith("- {")) return@forEach

            val name = nameRegex.find(line)?.let { match ->
                match.groupValues[1].ifEmpty { match.groupValues[2].ifEmpty { match.groupValues[3] } }
            }?.trim().orEmpty()
            val server = serverRegex.find(line)?.groupValues?.get(1)?.trim()?.trim('\'', '"').orEmpty()
            val port = portRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
            if (name.isEmpty() || server.isEmpty() || port == null) return@forEach

            result.add(Endpoint(name, server, port))
        }
        return result
    }
}
