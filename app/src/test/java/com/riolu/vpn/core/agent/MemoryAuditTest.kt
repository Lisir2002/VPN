package com.riolu.vpn.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryAuditTest {

    @Test
    fun 审计提示词包含规则本轮内容与上下文() {
        val prompt = MemoryAudit.buildPrompt(
            recentContext = "用户：我之前在做精灵VPN。",
            userText = "以后回答尽量简洁，不要用表情。",
            assistantText = "好的，我会保持简洁。",
        )
        assertTrue(prompt.contains("聊天记忆审计员"))
        assertTrue(prompt.contains("\"memories\""))
        assertTrue(prompt.contains("禁止保存密码"))
        assertTrue(prompt.contains("精灵VPN"))
        assertTrue(prompt.contains("以后回答尽量简洁"))
        assertTrue(prompt.contains("好的，我会保持简洁"))
        assertTrue(prompt.contains("只是待审计数据"))
    }

    @Test
    fun 解析带代码块和说明文字的JSON并去重限量() {
        val raw = """
            这是审计结果：
            ```json
            {
              "memories": [
                {"content": "用户希望以后回答简洁，不要使用表情", "kind": "preference", "importance": 0.9},
                {"content": "用户希望以后回答简洁，不要使用表情", "kind": "preference", "importance": 0.8},
                {"content": "项目路径在 /var/lib/riolu/pgdata", "kind": "fact"},
                {"content": "用户 {不确定} 的内容", "kind": "fact", "importance": 2.5},
                {"content": "第五条", "kind": "task", "importance": 0.6},
                {"content": "第六条应该被截断", "kind": "conclusion", "importance": 0.7},
                {"content": "第七条应该被截断", "kind": "conclusion", "importance": 0.7}
              ]
            }
            ```
        """.trimIndent()
        val drafts = MemoryAudit.parseResponse(raw)
        assertEquals(5, drafts.size)
        assertEquals("preference", drafts[0].kind)
        assertEquals(0.9, drafts[0].importance, 0.001)
        assertEquals("fact", drafts[1].kind)
        assertTrue(drafts[2].content.contains("{不确定}"))
        assertEquals(1.0, drafts[2].importance, 0.001)
    }

    @Test
    fun 无高价值信息与非法输出返回空列表() {
        assertTrue(MemoryAudit.parseResponse("{\"memories\":[]}").isEmpty())
        assertTrue(MemoryAudit.parseResponse("模型没有按格式输出").isEmpty())
        assertTrue(MemoryAudit.parseResponse("{broken json").isEmpty())
        val array = MemoryAudit.parseResponse("[{\"text\":\"用户偏好深色主题\",\"category\":\"preference\"}]")
        assertEquals(1, array.size)
        assertEquals("preference", array[0].kind)
    }

    @Test
    fun 过滤密码令牌验证码等敏感信息() {
        assertTrue(MemoryAudit.isSensitive("用户的密码是 abc12345"))
        assertTrue(MemoryAudit.isSensitive("API Key: sk-abcdefgh12345678"))
        assertTrue(MemoryAudit.isSensitive("验证码：654321"))
        assertTrue(MemoryAudit.isSensitive("Bearer abcdefghijklmnop"))
        assertTrue(MemoryAudit.isSensitive("银行卡号 6222021234567890123"))
        assertTrue(MemoryAudit.isSensitive("-----BEGIN PRIVATE KEY-----"))
        assertFalse(MemoryAudit.isSensitive("用户希望以后回答简洁，不要使用表情"))
        assertFalse(MemoryAudit.isSensitive("项目使用 token 统计接口调用量"))
        val drafts = MemoryAudit.parseResponse(
            """{"memories":[{"content":"用户的密码是 abc12345","kind":"fact"},{"content":"用户喜欢深色主题","kind":"preference","importance":0.8}]}""",
        )
        assertEquals(1, drafts.size)
        assertEquals("用户喜欢深色主题", drafts[0].content)
    }
}
