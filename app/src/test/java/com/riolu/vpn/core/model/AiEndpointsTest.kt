package com.riolu.vpn.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AiEndpointsTest {

    private fun provider(
        protocol: AiProtocol = AiProtocol.OpenAi,
        baseUrl: String = "",
        apiKey: String = "sk-test",
        headers: List<HeaderEntry> = emptyList(),
        fullUrl: Boolean = false,
        responseApi: Boolean = false,
        interactionsApi: Boolean = false,
    ) = AiProvider(
        id = "p1",
        name = "测试",
        apiKey = apiKey,
        baseUrl = baseUrl,
        headers = headers,
        protocol = protocol,
        fullUrl = fullUrl,
        responseApi = responseApi,
        interactionsApi = interactionsApi,
    )

    @Test
    fun OpenAI默认走chat_completions并可切到responses() {
        assertEquals("https://api.openai.com/v1/chat/completions", AiEndpoints.endpoint(provider()))
        assertEquals(
            "https://api.openai.com/v1/responses",
            AiEndpoints.endpoint(provider(responseApi = true)),
        )
        // Base URL 末尾带斜杠时不拼出双斜杠
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            AiEndpoints.endpoint(provider(baseUrl = "https://api.openai.com/v1/")),
        )
    }

    @Test
    fun Anthropic固定走v1_messages并要求版本头() {
        val p = provider(protocol = AiProtocol.Anthropic)
        assertEquals("https://api.anthropic.com/v1/messages", AiEndpoints.endpoint(p))
        val headers = AiEndpoints.defaultHeaders(p)
        assertEquals("sk-test", headers["x-api-key"])
        assertEquals("2023-06-01", headers["anthropic-version"])
        assertFalse(headers.containsKey("Authorization"))
    }

    @Test
    fun Gemini普通生成保留模型占位符并可切到interactions() {
        val p = provider(protocol = AiProtocol.Gemini)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent",
            AiEndpoints.endpoint(p),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            AiEndpoints.endpoint(p, model = "gemini-2.5-flash"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/interactions",
            AiEndpoints.endpoint(provider(protocol = AiProtocol.Gemini, interactionsApi = true)),
        )
        assertEquals("sk-test", AiEndpoints.defaultHeaders(p)["x-goog-api-key"])
    }

    @Test
    fun 完整URL不再拼接默认路径() {
        val p = provider(baseUrl = "https://gateway.example.com/custom/chat", fullUrl = true)
        assertEquals("https://gateway.example.com/custom/chat", AiEndpoints.endpoint(p))
    }

    @Test
    fun 自定义请求头同名时完全覆盖默认头() {
        val p = provider(
            headers = listOf(
                HeaderEntry("authorization", "Bearer custom"),
                HeaderEntry("X-Trace", "1"),
            ),
        )
        val headers = AiEndpoints.defaultHeaders(p)
        assertEquals(1, headers.keys.count { it.equals("Authorization", ignoreCase = true) })
        val auth = headers.entries.first { it.key.equals("authorization", ignoreCase = true) }
        assertEquals("Bearer custom", auth.value)
        assertEquals("1", headers["X-Trace"])
    }

    @Test
    fun 密钥为空时不写鉴权头() {
        val p = provider(apiKey = "")
        assertFalse(AiEndpoints.defaultHeaders(p).containsKey("Authorization"))
    }

    @Test
    fun 模型列表地址按协议推导() {
        assertEquals(
            "https://api.openai.com/v1/models",
            AiEndpoints.modelsEndpoint(provider()),
        )
        assertEquals(
            "https://api.anthropic.com/v1/models",
            AiEndpoints.modelsEndpoint(provider(protocol = AiProtocol.Anthropic)),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models",
            AiEndpoints.modelsEndpoint(provider(protocol = AiProtocol.Gemini)),
        )
    }

    @Test
    fun 完整URL时模型列表地址从操作段回推() {
        assertEquals(
            "https://gateway.example.com/v1/models",
            AiEndpoints.modelsEndpoint(
                provider(baseUrl = "https://gateway.example.com/v1/chat/completions", fullUrl = true),
            ),
        )
        assertEquals(
            "https://gateway.example.com/v1/models",
            AiEndpoints.modelsEndpoint(
                provider(baseUrl = "https://gateway.example.com/v1/responses", fullUrl = true),
            ),
        )
        assertEquals(
            "https://gateway.example.com/v1/models",
            AiEndpoints.modelsEndpoint(
                provider(
                    protocol = AiProtocol.Anthropic,
                    baseUrl = "https://gateway.example.com/v1/messages",
                    fullUrl = true,
                ),
            ),
        )
        assertEquals(
            "https://gateway.example.com/custom/v1beta/models",
            AiEndpoints.modelsEndpoint(
                provider(
                    protocol = AiProtocol.Gemini,
                    baseUrl = "https://gateway.example.com/custom/v1beta/interactions",
                    fullUrl = true,
                ),
            ),
        )
        assertEquals(
            "https://gateway.example.com/v1beta/models",
            AiEndpoints.modelsEndpoint(
                provider(
                    protocol = AiProtocol.Gemini,
                    baseUrl = "https://gateway.example.com/v1beta/models/{model}:generateContent",
                    fullUrl = true,
                ),
            ),
        )
    }
}
