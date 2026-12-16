package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MemoryRankingTest {

    private val now = 1_800_000_000_000L

    @Test
    fun 内容指纹忽略大小写与空白差异() {
        val a = MemoryRanking.contentHash("  用户 喜欢 \n 美式咖啡  ")
        val b = MemoryRanking.contentHash("用户 喜欢 美式咖啡")
        val c = MemoryRanking.contentHash("用户 喜欢 拿铁")
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertEquals("用户 喜欢 美式咖啡", MemoryRanking.normalizeContent("  用户   喜欢\t美式咖啡\n"))
    }

    @Test
    fun 关键词与关键标识命中可以超过略高的纯向量相似度() {
        val exact = MemoryRecord(
            id = 1L,
            content = "Alpine 镜像源地址是 https://mirrors.tuna.tsinghua.edu.cn/alpine ，配置文件 /etc/apk/repositories",
            vectorScore = 0.78,
            kind = "fact",
            importance = 0.5,
            createdAtMillis = now,
        )
        val unrelated = MemoryRecord(
            id = 2L,
            content = "晚餐准备吃火锅和烧烤",
            vectorScore = 0.84,
            kind = "fact",
            importance = 0.5,
            createdAtMillis = now,
        )
        val hits = MemoryRanking.rank(
            "清华 alpine 镜像源 /etc/apk/repositories",
            listOf(unrelated, exact),
            limit = 2,
            nowMillis = now,
        )
        assertEquals(exact.id, hits.first().record.id)
        assertTrue(hits.first().anchorScore > 0.9)
        assertTrue(hits.first().lexicalScore > 0.5)
    }

    @Test
    fun 时间衰减软重排且历史问题不惩罚旧记忆() {
        val old = MemoryRecord(1L, "用户喜欢喝美式咖啡", 0.8, createdAtMillis = now - 180L * 86_400_000L)
        val fresh = MemoryRecord(2L, "用户喜欢喝美式咖啡", 0.8, createdAtMillis = now)
        val normal = MemoryRanking.rank("用户喜欢喝什么", listOf(old.copy(accessCount = 50), fresh), 2, now)
        assertEquals(2L, normal.first().record.id)
        assertTrue(normal.last().recencyFactor in 0.3..0.33)
        val temporal = MemoryRanking.rank("之前用户喜欢喝什么", listOf(old, fresh), 2, now)
        assertEquals(1.0, temporal.first().recencyFactor, 0.0001)
        assertTrue(abs(temporal[0].finalScore - temporal[1].finalScore) < 0.05)
    }

    @Test
    fun 记忆类型推断与最低得分过滤() {
        assertEquals("preference", MemoryRanking.normalizeKind("", "用户希望以后回答简洁一点"))
        assertEquals("task", MemoryRanking.normalizeKind("", "下一步继续修复容器"))
        assertEquals("conclusion", MemoryRanking.normalizeKind("", "已经完成登录模块，结论是通过"))
        assertEquals("fact", MemoryRanking.normalizeKind("unknown", "容器路径是 /var/lib/riolu"))
        assertEquals("preference", MemoryRanking.normalizeKind("偏好", "随便"))
        assertEquals("conclusion", MemoryRanking.normalizeKind("结论", "随便"))
        assertEquals("preference", MemoryRanking.normalizeKindFilter("preference"))
        assertEquals("", MemoryRanking.normalizeKindFilter("all"))
        assertTrue(MemoryRanking.inferImportance("必须记住这个关键偏好", "preference") > 0.8)
        val hit = MemoryRecord(1L, "Alpine 镜像源", 0.9, createdAtMillis = now)
        assertTrue(MemoryRanking.rank("完全无关的问题", listOf(hit), 5, now, minScore = 0.95).isEmpty())
        assertEquals(1, MemoryRanking.rank("Alpine 镜像源", listOf(hit), 5, now, minScore = 0.1).size)
    }
}
