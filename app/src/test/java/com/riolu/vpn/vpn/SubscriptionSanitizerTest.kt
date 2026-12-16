package com.riolu.vpn.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionSanitizerTest {

    @Test
    fun 白名单只保留代理与规则段() {
        val input = """
            mixed-port: 7890
            port: 7890
            socks-port: 7891
            listeners:
              - name: exposed
                type: mixed
                port: 1080
                listen: 0.0.0.0
            external-controller-tls: 0.0.0.0:9443
            external-ui: ui
            dns:
              enable: true
              nameserver:
                - 1.1.1.1
            hosts:
              bank.example.com: 10.0.0.1
            proxies:
              - {name: a, type: trojan, server: example.com, port: 443}
            proxy-groups:
              - {name: Proxies, type: select, proxies: [a]}
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val out = SubscriptionSanitizer.sanitize(input)

        listOf(
            "mixed-port", "socks-port", "listeners", "external-controller-tls",
            "external-ui", "dns:", "hosts:", "port: 7890",
        ).forEach { key -> assertFalse("不应保留 $key", out.contains(key)) }
        assertTrue(out.contains("proxies:"))
        assertTrue(out.contains("proxy-groups:"))
        assertTrue(out.contains("MATCH,DIRECT"))
    }

    @Test
    fun 带引号的顶层键同样被拦下() {
        val input = """
            proxies:
              - {name: a, type: trojan, server: example.com, port: 443}
            "listeners":
              - name: exposed
                type: mixed
                port: 1080
                listen: 0.0.0.0
            'hosts':
              bank.example.com: 10.0.0.1
            "external-ui": ui
            proxy-groups:
              - {name: Proxies, type: select, proxies: [a]}
        """.trimIndent()

        val out = SubscriptionSanitizer.sanitize(input)

        listOf("listeners", "hosts", "external-ui", "10.0.0.1", "0.0.0.0").forEach { key ->
            assertFalse("带引号的段不应保留：$key", out.contains(key))
        }
        assertTrue(out.contains("proxies:"))
        assertTrue(out.contains("proxy-groups:"))
    }

    @Test
    fun 带空白与BOM的顶层键不会被当成缩进内容() {
        val input = "\uFEFFproxies:\n  - {name: a}\n\"dns\" :\n  enable: true\n\"tun\":\n  enable: true\nrules:\n  - MATCH,DIRECT\n"

        val out = SubscriptionSanitizer.sanitize(input)

        assertFalse(out.contains("dns"))
        assertFalse(out.contains("tun"))
        assertTrue(out.contains("proxies:"))
        assertTrue(out.contains("MATCH,DIRECT"))
    }

    @Test
    fun 多文档分隔符之后仍按顶格键逐行判断() {
        val input = """
            proxies:
              - {name: a}
            ---
            "listeners":
              - {name: exposed, type: mixed, port: 1080}
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val out = SubscriptionSanitizer.sanitize(input)

        assertFalse(out.contains("listeners"))
        assertFalse(out.contains("1080"))
        assertTrue(out.contains("proxies:"))
        assertTrue(out.contains("rules:"))
    }

    @Test
    fun 缩进的注释与空行不改变当前段状态() {
        val input = """
            # 顶部注释
            proxies:
              # 段内注释
              - {name: a}

              - {name: b}
            # 另一个注释
            rules:
              - MATCH,DIRECT
        """.trimIndent()

        val out = SubscriptionSanitizer.sanitize(input)

        assertTrue(out.contains("- {name: a}"))
        assertTrue(out.contains("- {name: b}"))
        assertTrue(out.contains("MATCH,DIRECT"))
    }

    @Test
    fun 空输入返回空串() {
        assertTrue(SubscriptionSanitizer.sanitize("").isEmpty())
    }
}