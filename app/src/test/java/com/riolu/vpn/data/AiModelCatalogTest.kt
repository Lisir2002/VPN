package com.riolu.vpn.data

import com.riolu.vpn.core.model.AiModel
import com.riolu.vpn.core.model.AiProtocol
import com.riolu.vpn.core.model.AiProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiModelCatalogTest {

    private fun provider(
        protocol: AiProtocol,
        baseUrl: String = "",
        fullUrl: Boolean = false,
    ) = AiProvider(
        id = "p1",
        name = "测试",
        apiKey = "sk-test",
        baseUrl = baseUrl,
        protocol = protocol,
        fullUrl = fullUrl,
    )

    @Test
    fun OpenAI解析data数组并兼容直接数组() {
        val body = """{"object":"list","data":[{"id":"gpt-4o"},{"id":"gpt-4.1-mini","display_name":"GPT 4.1 Mini"},{"id":""}]}"""
        val page = AiModelCatalog.parsePage(AiProtocol.OpenAi, body)
        assertEquals(
            listOf(AiModel("gpt-4o"), AiModel("gpt-4.1-mini", "GPT 4.1 Mini")),
            page.models,
        )
        assertNull(page.nextToken)

        val bare = AiModelCatalog.parsePage(AiProtocol.OpenAi, """[{"id":"local-model"}]""")
        assertEquals(listOf(AiModel("local-model")), bare.models)
    }

    @Test
    fun Anthropic解析display_name与翻页游标() {
        val body = """{"data":[{"id":"claude-sonnet-4-5","display_name":"Claude Sonnet 4.5"}],"has_more":true,"last_id":"claude-sonnet-4-5"}"""
        val page = AiModelCatalog.parsePage(AiProtocol.Anthropic, body)
        assertEquals(listOf(AiModel("claude-sonnet-4-5", "Claude Sonnet 4.5")), page.models)
        assertEquals("claude-sonnet-4-5", page.nextToken)

        val done = AiModelCatalog.parsePage(
            AiProtocol.Anthropic,
            """{"data":[{"id":"claude-haiku-4-5"}],"has_more":false,"last_id":"claude-haiku-4-5"}""",
        )
        assertNull(done.nextToken)
    }

    @Test
    fun Gemini去掉models前缀并过滤不能生成的模型() {
        val body = """{"models":[{"name":"models/gemini-2.5-pro","displayName":"Gemini 2.5 Pro","supportedGenerationMethods":["generateContent","countTokens"]},{"name":"models/text-embedding-004","supportedGenerationMethods":["embedContent"]},{"name":"models/gemini-2.5-flash"}],"nextPageToken":"tok"}"""
        val page = AiModelCatalog.parsePage(AiProtocol.Gemini, body)
        assertEquals(
            listOf(
                AiModel("gemini-2.5-pro", "Gemini 2.5 Pro"),
                AiModel("gemini-2.5-flash"),
            ),
            page.models,
        )
        assertEquals("tok", page.nextToken)
    }

    @Test
    fun 分页地址带上各协议的翻页参数() {
        val openAi = provider(AiProtocol.OpenAi)
        assertEquals(
            "https://api.openai.com/v1/models",
            AiModelCatalog.pageUrl(openAi, null),
        )
        assertEquals(
            "https://api.openai.com/v1/models",
            AiModelCatalog.pageUrl(openAi, "ignored"),
        )

        val anthropic = provider(AiProtocol.Anthropic)
        assertEquals(
            "https://api.anthropic.com/v1/models?limit=1000",
            AiModelCatalog.pageUrl(anthropic, null),
        )
        assertEquals(
            "https://api.anthropic.com/v1/models?limit=1000&after_id=claude-sonnet-4-5",
            AiModelCatalog.pageUrl(anthropic, "claude-sonnet-4-5"),
        )

        val gemini = provider(AiProtocol.Gemini)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000",
            AiModelCatalog.pageUrl(gemini, null),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000&pageToken=tok",
            AiModelCatalog.pageUrl(gemini, "tok"),
        )
    }

    @Test
    fun 完整URL的模型列表地址也带上翻页参数() {
        val anthropic = provider(
            AiProtocol.Anthropic,
            baseUrl = "https://gateway.example.com/v1/messages",
            fullUrl = true,
        )
        assertEquals(
            "https://gateway.example.com/v1/models?limit=1000&after_id=abc",
            AiModelCatalog.pageUrl(anthropic, "abc"),
        )
        val gemini = provider(
            AiProtocol.Gemini,
            baseUrl = "https://gateway.example.com/custom/v1beta/interactions",
            fullUrl = true,
        )
        assertEquals(
            "https://gateway.example.com/custom/v1beta/models?pageSize=1000",
            AiModelCatalog.pageUrl(gemini, null),
        )
    }

    @Test
    fun 非JSON响应解析为空页() {
        assertTrue(AiModelCatalog.parsePage(AiProtocol.OpenAi, "<html>502</html>").models.isEmpty())
        assertTrue(AiModelCatalog.parsePage(AiProtocol.Gemini, "").models.isEmpty())
        assertTrue(AiModelCatalog.parsePage(AiProtocol.Anthropic, "{}").models.isEmpty())
    }
}
