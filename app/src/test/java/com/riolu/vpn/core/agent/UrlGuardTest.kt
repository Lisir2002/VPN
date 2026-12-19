package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.URI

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
    fun 解析结果包含内网地址时拒绝() {
        val public = InetAddress.getByName("93.184.216.34")
        val private = InetAddress.getByName("10.0.0.1")
        assertFalse(UrlGuard.isBlockedResolved(listOf(public)))
        assertTrue(UrlGuard.isBlockedResolved(listOf(private)))
        assertTrue(UrlGuard.isBlockedResolved(listOf(public, private)))
        assertTrue(UrlGuard.isBlockedResolved(emptyList()))
    }

    @Test
    fun DoH响应解析只接受目标记录类型() {
        val json = """{"Status":0,"Answer":[
            {"name":"example.com.","type":5,"data":"example.net."},
            {"name":"example.com.","type":1,"data":"93.184.216.34"},
            {"name":"sneaky.example.","type":1,"data":"127.0.0.1"}]}"""
        val parsed = UrlGuard.parseDoHJson(json, 1)
        assertNotNull(parsed)
        assertEquals(0, parsed!!.status)
        assertEquals(2, parsed.addresses.size)
        assertTrue(UrlGuard.isBlockedResolved(parsed.addresses))
        assertNull(UrlGuard.parseDoHJson("not json", 1))
        assertNull(UrlGuard.parseDoHJson("{}", 1))
        val nxdomain = UrlGuard.parseDoHJson("""{"Status":3}""", 1)
        assertEquals(3, nxdomain!!.status)
    }

    @Test
    fun curl地址固定参数包含端口与IPv6() {
        val public = InetAddress.getByName("93.184.216.34")
        assertEquals(
            "example.com:443:93.184.216.34",
            UrlGuard.curlResolveArg(URI("https://example.com/a"), listOf(public)),
        )
        assertEquals(
            "example.com:8080:93.184.216.34",
            UrlGuard.curlResolveArg(URI("http://example.com:8080/a"), listOf(public)),
        )
        val ipv6 = InetAddress.getByName("2606:4700:4700::1111")
        assertEquals(
            "example.com:443:[${ipv6.hostAddress}]",
            UrlGuard.curlResolveArg(URI("https://example.com/"), listOf(ipv6)),
        )
        assertNull(UrlGuard.curlResolveArg(URI("http://127.0.0.1/"), listOf(public)))
        assertNull(UrlGuard.curlResolveArg(URI("https://example.com/"), emptyList()))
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
