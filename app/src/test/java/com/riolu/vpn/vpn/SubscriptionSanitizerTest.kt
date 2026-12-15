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
    fun 空输入返回空串() {
        assertTrue(SubscriptionSanitizer.sanitize("").isEmpty())
    }
}
