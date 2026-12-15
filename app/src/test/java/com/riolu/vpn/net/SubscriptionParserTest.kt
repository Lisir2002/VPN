package com.riolu.vpn.net

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.junit.runners.Parameterized.Parameters

/**
 * SubscriptionParser 单元测试：proxies 段的流式条目解析。
 *
 * 边界关注点：字段顺序不固定、三种写法的 name（单引号/双引号/裸值）、
 * 缺字段条目整条跳过、port 的取值边界，以及区块外条目不解析。
 */

class SubscriptionParserTest {

    @Test
    fun 流式多条目逐行解析() {
        val yaml = """
            proxies:
              - {name: "日本01", server: jp.example.com, port: 443}
              - {name: '新加坡', server: sg.example.com, port: 8443}
              - {name: 东京01, server: tok.example.com, port: 2053}
        """.trimIndent()
        val endpoints = SubscriptionParser.endpoints(yaml)
        assertEquals(3, endpoints.size)
        assertEquals(SubscriptionParser.Endpoint("日本01", "jp.example.com", 443), endpoints[0])
        assertEquals(SubscriptionParser.Endpoint("新加坡", "sg.example.com", 8443), endpoints[1])
        assertEquals(SubscriptionParser.Endpoint("东京01", "tok.example.com", 2053), endpoints[2])
    }

    @Test
    fun 字段顺序打乱仍按字段名识别() {
        val yaml = """
            proxies:
              - {port: 2053, server: us.example.com, name: "美国02"}
        """.trimIndent()
        val endpoints = SubscriptionParser.endpoints(yaml)
        assertEquals(listOf(SubscriptionParser.Endpoint("美国02", "us.example.com", 2053)), endpoints)
    }

    @Test
    fun 名称支持单引号双引号与裸值() {
        val yaml = """
            proxies:
              - {name: '单引号', server: a.com, port: 1}
              - {name: "双引号", server: b.com, port: 2}
              - {name: 裸值01, server: c.com, port: 3}
        """.trimIndent()
        val endpoints = SubscriptionParser.endpoints(yaml)
        assertEquals(listOf("单引号", "双引号", "裸值01"), endpoints.map { it.name })
    }

    @Test
    fun 带引号的名称保留内部空格与逗号() {
        val yaml = """
            proxies:
              - {name: "日本 东京", server: x.com, port: 9}
              - {name: "a,b", server: y.com, port: 10}
        """.trimIndent()
        val endpoints = SubscriptionParser.endpoints(yaml)
        assertEquals("日本 东京", endpoints[0].name)
        assertEquals("a,b", endpoints[1].name)
    }

    @Test
    fun 服务器地址两侧引号剥掉() {
        val yaml = """
            proxies:
              - {name: "引号服", server: "hk.example.com", port: 443}
        """.trimIndent()
        val endpoints = SubscriptionParser.endpoints(yaml)
        assertEquals("hk.example.com", endpoints[0].server)
    }

    @Test
    fun 缺字段的条目整条跳过不影响后续() {
        val yaml = """
            proxies:
              - {name: "缺端口", server: a.com}
              - {name: "", server: b.com, port: 1}
              - {name: "缺服务器", port: 2}
              - {name: "正常", server: c.com, port: 3}
        """.trimIndent()
        val endpoints = SubscriptionParser.endpoints(yaml)
        assertEquals(listOf(SubscriptionParser.Endpoint("正常", "c.com", 3)), endpoints)
    }

    @Test
    fun proxies区块外的条目不解析() {
        val yaml = """
            rules:
              - {name: "块外", server: out.com, port: 1}
            proxies:
              - {name: "块内", server: in.com, port: 2}
            rules:
              - {name: "块外2", server: out2.com, port: 3}
        """.trimIndent()
        val endpoints = SubscriptionParser.endpoints(yaml)
        assertEquals(listOf(SubscriptionParser.Endpoint("块内", "in.com", 2)), endpoints)
    }

    @Test
    fun 顶格的条目行会被当成顶层键并重置区块() {
        // 顶格行不带缩进，被当成新的顶层键，proxies 区块随之结束
        val yaml = "proxies:\n- {name: \"顶格\", server: a.com, port: 1}\n"
        assertTrue(SubscriptionParser.endpoints(yaml).isEmpty())
    }

    @Test
    fun 协程测试调度器下解析结果不变() {
        // 解析是纯函数，放在 runTest 里验证与同步调用等价
        runTest {
            val yaml = "proxies:\n  - {name: \"a\", server: a.com, port: 1}\n"
            val endpoints = SubscriptionParser.endpoints(yaml)
            assertEquals(1, endpoints.size)
            assertEquals(1, endpoints[0].port)
        }
    }
}

/** port 字段的边界值表：0/上界/溢出/负数/带引号/缺失 */
@RunWith(Parameterized::class)
class PortBoundaryTest(
    private val entry: String,
    private val expectedPort: Int?,
) {
    companion object {
        @JvmStatic
        @Parameters(name = "{index}: {0} -> port={1}")
        fun data(): Array<Array<Any?>> = arrayOf(
            // 端口 0 按数字 0 接受
            arrayOf<Any?>("- {name: \"零\", server: s.com, port: 0}", 0),
            arrayOf<Any?>("- {name: \"一\", server: s.com, port: 1}", 1),
            arrayOf<Any?>("- {name: \"常规\", server: s.com, port: 443}", 443),
            // 无范围校验，16 位上下都照收
            arrayOf<Any?>("- {name: \"上界\", server: s.com, port: 65535}", 65535),
            arrayOf<Any?>("- {name: \"越界\", server: s.com, port: 65536}", 65536),
            // 超出 Int 范围转数字失败，整条跳过
            arrayOf<Any?>("- {name: \"溢出\", server: s.com, port: 99999999999}", null),
            // 负号不满足 \d+ 匹配，整条跳过
            arrayOf<Any?>("- {name: \"负\", server: s.com, port: -1}", null),
            // 带引号的端口不满足 \d+ 匹配，整条跳过
            arrayOf<Any?>("- {name: \"引号\", server: s.com, port: \"443\"}", null),
            // 缺 port 字段，整条跳过
            arrayOf<Any?>("- {name: \"缺\", server: s.com}", null),
        )
    }

    @Test
    fun 端口边界按整数解析或跳过() {
        val yaml = "proxies:\n  $entry\n"
        val endpoints = SubscriptionParser.endpoints(yaml)
        if (expectedPort == null) {
            assertTrue("条目应被跳过: $entry", endpoints.isEmpty())
        } else {
            assertEquals(1, endpoints.size)
            assertEquals(expectedPort, endpoints[0].port)
        }
    }
}
