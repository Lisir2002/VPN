package com.riolu.vpn.core.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class UrlGuardTest {

    private fun publicIp(ip: String): Boolean = UrlGuard.isPublicAddress(InetAddress.getByName(ip))

    @Test
    fun 回环私网与保留地址一律拒绝() {
        listOf(
            "127.0.0.1",
            "10.0.0.1",
            "172.16.0.1",
            "172.31.255.255",
            "192.168.1.1",
            "169.254.1.1",
            "100.64.0.1",
            "100.127.255.255",
            "0.0.0.0",
            "198.18.0.1",
            "240.0.0.1",
            "224.0.0.1",
            "255.255.255.255",
            "::1",
            "::",
            "fe80::1",
            "fc00::1",
            "fd12:3456::1",
            "::ffff:127.0.0.1",
            "::ffff:10.0.0.1",
        ).forEach { ip ->
            assertFalse("应拒绝 $ip", publicIp(ip))
        }
    }

    @Test
    fun 公网地址正常放行() {
        listOf("8.8.8.8", "1.1.1.1", "140.82.112.3", "2606:4700:4700::1111").forEach { ip ->
            assertTrue("应允许 $ip", publicIp(ip))
        }
    }

    @Test
    fun 地址里的内网字面量被识别() {
        listOf("127.0.0.1", "10.0.0.1", "192.168.1.5", "169.254.169.254", "::1", "[::1]").forEach { host ->
            assertTrue("应拦截 $host", UrlGuard.isBlockedLiteralHost(host))
        }
        listOf("8.8.8.8", "example.com", "api.github.com").forEach { host ->
            assertFalse("不应拦截 $host", UrlGuard.isBlockedLiteralHost(host))
        }
    }

    @Test
    fun 本机域名与内网后缀被识别() {
        listOf("localhost", "LOCALHOST.", "a.localhost", "printer.local", "nas.lan", "x.internal", "y.home.arpa")
            .forEach { host -> assertTrue("应拦截 $host", UrlGuard.isBlockedHostName(host)) }
        listOf("example.com", "api.github.com", "localhost.example.com").forEach { host ->
            assertFalse("不应拦截 $host", UrlGuard.isBlockedHostName(host))
        }
    }
}
