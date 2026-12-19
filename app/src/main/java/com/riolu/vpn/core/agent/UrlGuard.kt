package com.riolu.vpn.core.agent

import org.json.JSONObject
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * 模型发起网络请求前的地址校验。
 *
 * 只允许访问公网 http/https 地址：回环、私网、链路本地、组播、保留段
 * 以及只在局域网内有意义的域名一律拒绝，防止请求被用来探测本机或内网服务。
 * 域名由调用方通过受控 DoH 解析后交给 [isBlockedResolved] 校验，并在连接时固定
 * 到已校验的 IP（curl --resolve），避免解析后指向内网或 DNS rebinding。
 */
object UrlGuard {

    private val BLOCKED_HOST_SUFFIXES = listOf(
        ".localhost",
        ".local",
        ".internal",
        ".lan",
        ".home.arpa",
    )

    /** 主机名是否明显指向本机或局域网 */
    fun isBlockedHostName(host: String): Boolean {
        val normalized = host.trim().trimEnd('.').lowercase()
        if (normalized.isEmpty()) return true
        if (normalized == "localhost") return true
        return BLOCKED_HOST_SUFFIXES.any { normalized.endsWith(it) }
    }

    /**
     * 直接写 IP 字面量时检查是否指向内网；域名返回 false，由受控 DoH 解析后另做校验。
     * 这里不触发域名 DNS 查询。
     */
    fun isBlockedLiteralHost(host: String): Boolean {
        val normalized = host.trim().trimEnd('.').removeSurrounding("[", "]")
        val literal = parseLiteralHost(normalized)
        if (literal != null) return !isPublicAddress(literal)
        // 带冒号却不是合法 IPv6：按可疑输入拦截，避免后续解析产生歧义
        return normalized.contains(':')
    }

    /**
     * 把 IP 字面量解析成地址；域名或非法输入返回 null，绝不触发 DNS 查询。
     */
    fun parseLiteralHost(host: String): InetAddress? {
        val normalized = host.trim().trimEnd('.').removeSurrounding("[", "]")
        if (normalized.isEmpty()) return null
        val v4 = parseIPv4(normalized)
        if (v4 != null) return runCatching { InetAddress.getByAddress(v4) }.getOrNull()
        if (!normalized.contains(':')) return null
        // 只允许 IPv6 合法字符，防止把任意域名交给 InetAddress.getByName 触发解析
        if (!normalized.matches(Regex("^[0-9A-Fa-f:.]+$"))) return null
        return runCatching { InetAddress.getByName(normalized) }.getOrNull()
    }

    /**
     * 解析结果校验：必须非空，且所有地址都是公网单播地址（混合结果一律拒绝）。
     */
    fun isBlockedResolved(addresses: List<InetAddress>): Boolean =
        addresses.isEmpty() || addresses.any { !isPublicAddress(it) }

    private fun parseIPv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (index in parts.indices) {
            val part = parts[index]
            if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            bytes[index] = value.toByte()
        }
        return bytes
    }

    /** 地址是否属于允许访问的公网单播范围 */
    fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        if (address is Inet4Address) return isPublicV4(bytes)
        if (address is Inet6Address && bytes.size == 16) {
            // IPv4 映射地址（::ffff:a.b.c.d）按内嵌 IPv4 判断
            val mapped = (0..9).all { bytes[it] == 0.toByte() } &&
                bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()
            if (mapped) {
                return isPublicV4(byteArrayOf(bytes[12], bytes[13], bytes[14], bytes[15]))
            }
            // fc00::/7 唯一本地地址
            if ((bytes[0].toInt() and 0xfe) == 0xfc) return false
            return true
        }
        return false
    }

    /** DoH JSON 解析结果；status 非 0 表示上游返回了错误状态 */
    data class DoHResolution(val status: Int, val addresses: List<InetAddress>)

    /**
     * 解析 application/dns-json 响应，只收集指定类型（1=A，28=AAAA）的记录。
     * JSON 非法或缺少 Status 时返回 null，由调用方换线路或失败关闭。
     */
    fun parseDoHJson(raw: String, recordType: Int): DoHResolution? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (!root.has("Status")) return null
        val status = root.optInt("Status", -1)
        if (status != 0) return DoHResolution(status, emptyList())
        val answer = root.optJSONArray("Answer") ?: return DoHResolution(0, emptyList())
        val out = mutableListOf<InetAddress>()
        for (index in 0 until answer.length()) {
            val item = answer.optJSONObject(index) ?: continue
            if (item.optInt("type", -1) != recordType) continue
            val data = item.optString("data").trim()
            val address = parseLiteralHost(data) ?: continue
            val matchesType = when (recordType) {
                1 -> address is Inet4Address
                28 -> address is Inet6Address
                else -> false
            }
            if (matchesType && address !in out) out.add(address)
        }
        return DoHResolution(0, out)
    }

    /**
     * 构造 curl --resolve 的参数值：host:port:ip[,ip...]。
     * IP 字面量目标不需要固定解析结果，返回 null。
     */
    fun curlResolveArg(uri: URI, addresses: List<InetAddress>): String? {
        val rawHost = uri.host ?: return null
        val host = rawHost.removeSurrounding("[", "]")
        if (host.isEmpty() || parseLiteralHost(host) != null) return null
        if (addresses.isEmpty()) return null
        val port = when {
            uri.port > 0 -> uri.port
            (uri.scheme ?: "").equals("https", ignoreCase = true) -> 443
            else -> 80
        }
        val ips = addresses.joinToString(",") { address ->
            val ip = address.hostAddress?.substringBefore('%').orEmpty()
            if (ip.isEmpty()) "" else if (address is Inet6Address) "[$ip]" else ip
        }
        if (ips.isBlank()) return null
        return "$host:$port:$ips"
    }

    private fun isPublicV4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        val c = bytes[2].toInt() and 0xff
        if (a == 0 || a == 10 || a == 127) return false
        if (a == 100 && b in 64..127) return false // 100.64.0.0/10 运营商级 NAT
        if (a == 169 && b == 254) return false // 链路本地
        if (a == 172 && b in 16..31) return false
        if (a == 192 && b == 168) return false
        if (a == 192 && b == 0 && (c == 0 || c == 2)) return false // 特殊用途与文档段
        if (a == 198 && (b == 18 || b == 19)) return false // 基准测试段
        if (a == 198 && b == 51 && c == 100) return false // 文档段
        if (a == 203 && b == 0 && c == 113) return false // 文档段
        if (a >= 224) return false // 组播、广播与保留段
        return true
    }
}