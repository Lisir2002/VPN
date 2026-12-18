package com.riolu.vpn.core.agent.grounding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryRewriterTest {

    @Test
    fun 清理寒暄前缀与句末语气词() {
        assertEquals("Rust 闭包", QueryRewriter.clean("请问帮我搜索一下 Rust 闭包呢？"))
        assertEquals("Python 列表推导", QueryRewriter.clean("查一下 Python 列表推导。"))
    }

    @Test
    fun 复杂问题拆分去重并截断数量() {
        val queries = QueryRewriter.rewrite("A 和 B 有什么区别；各自优缺点是什么？")
        assertTrue(queries.isNotEmpty())
        assertTrue(queries.size <= 3)
        assertEquals(queries.size, queries.distinct().size)
    }

    @Test
    fun 短查询只保留自身() {
        val queries = QueryRewriter.rewrite("Rust")
        assertEquals(listOf("Rust"), queries)
    }

    @Test
    fun 空查询返回空列表() {
        assertTrue(QueryRewriter.rewrite("   ").isEmpty())
    }

    @Test
    fun 识别私密信息不适合外发关键词() {
        assertTrue(QueryRewriter.looksPrivate("我的密码是 123456"))
        assertTrue(QueryRewriter.looksPrivate("帮我查一下这个 token"))
        assertFalse(QueryRewriter.looksPrivate("Rust 闭包用法"))
    }
}
