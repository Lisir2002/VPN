package com.riolu.vpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NodeGroupPlannerTest {

    private val sample = """
        {"proxies":{
          "DIRECT":{"name":"DIRECT","type":"Direct"},
          "HK":{"name":"HK","type":"Vmess"},
          "SG":{"name":"SG","type":"Trojan"},
          "Proxies":{"name":"Proxies","type":"Selector","all":["HK","SG"],"now":"HK"},
          "自动选择":{"name":"自动选择","type":"URLTest","all":["HK","SG"]},
          "节点选择":{"name":"节点选择","type":"Selector","all":["自动选择","Proxies","DIRECT"],"now":"Proxies"},
          "手动":{"name":"手动","type":"Selector","all":["SG","HK"],"now":"SG"},
          "GLOBAL":{"name":"GLOBAL","type":"Selector","all":["DIRECT","节点选择"],"now":"DIRECT"}
        }}
    """.trimIndent()

    @Test
    fun 嵌套分组按外层到内层返回链路() {
        val proxies = NodeGroupPlanner.parseProxies(sample)!!
        val path = NodeGroupPlanner.plan(proxies, "节点选择", "SG")
        assertEquals(listOf("节点选择", "Proxies"), path)
    }

    @Test
    fun 主分组直接承载节点时只返回该分组() {
        val proxies = NodeGroupPlanner.parseProxies(sample)!!
        assertEquals(listOf("Proxies"), NodeGroupPlanner.plan(proxies, "Proxies", "HK"))
        assertEquals(listOf("手动"), NodeGroupPlanner.plan(proxies, "手动", "HK"))
    }

    @Test
    fun 主分组不存在或名字错误时回退到默认分组() {
        val proxies = NodeGroupPlanner.parseProxies(sample)!!
        assertEquals(listOf("Proxies"), NodeGroupPlanner.plan(proxies, null, "SG"))
        assertEquals(listOf("Proxies"), NodeGroupPlanner.plan(proxies, "旧分组名", "SG"))
    }

    @Test
    fun 节点不存在时返回空() {
        val proxies = NodeGroupPlanner.parseProxies(sample)!!
        assertNull(NodeGroupPlanner.plan(proxies, "节点选择", "不存在的节点"))
    }

    @Test
    fun 控制接口返回格式异常时解析为空() {
        assertNull(NodeGroupPlanner.parseProxies("not json"))
        assertNull(NodeGroupPlanner.parseProxies("{}"))
    }
}
