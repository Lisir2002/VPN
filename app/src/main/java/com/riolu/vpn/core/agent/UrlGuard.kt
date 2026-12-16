package com.riolu.vpn.core.agent

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * 模型发起网络请求前的地址校验。
 *
 * 只允许访问公网 http/https 地址：回环、私网、链路本地、组播、保留段
 * 以及只在局域网内有意义的域名一律拒绝，防止请求被用来探测本机或内网服务。
 * 连接时的 DNS 解析还会再校验一次解析结果，避免解析后指向内网。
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
     * 直接写 IP 字面量时检查是否指向内网；域名返回 false，由容器内解析。
     * 这里不做域名 DNS 查询，避免回到应用主进程联网。
     */
    fun isBlockedLiteralHost(host: String): Boolean {
        val normalized = host.trim().trimEnd('.').removeSurrounding("[", "]")
        val v4 = parseIPv4(normalized)
        if (v4 != null) return !isPublicV4(v4)
        if (normalized.contains(':')) {
            val address = runCatching { InetAddress.getByName(normalized) }.getOrNull() ?: return true
            return !isPublicAddress(address)
        }
        return false
    }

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