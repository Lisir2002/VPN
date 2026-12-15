package com.riolu.vpn.data

import com.riolu.vpn.core.model.AiProtocol
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.core.model.HeaderEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiProviderCodecTest {

    @Test
    fun 编解码往返保留全部字段() {
        val list = listOf(
            AiProvider(
                id = "a",
                name = "中转站",
                apiKey = "sk-123",
                baseUrl = "https://gateway.example.com/v1",
                headers = listOf(HeaderEntry("X-Org", "riolu")),
                protocol = AiProtocol.Anthropic,
                enabled = false,
                maxConcurrency = 3,
                fullUrl = true,
                responseApi = true,
                cacheBreakpoints = false,
                interactionsApi = true,
            ),
            AiProvider(id = "b", name = "本地", protocol = AiProtocol.Gemini),
        )
        val decoded = AiProviderCodec.decode(AiProviderCodec.encode(list))
        assertEquals(list, decoded)
    }

    @Test
    fun 字段缺失时回落默认值() {
        val raw = """[{"id":"x","name":"最简"}]"""
        val decoded = AiProviderCodec.decode(raw)
        assertEquals(1, decoded.size)
        val p = decoded.first()
        assertEquals(AiProtocol.OpenAi, p.protocol)
        assertTrue(p.enabled)
        assertEquals(0, p.maxConcurrency)
        assertTrue(p.cacheBreakpoints)
        assertTrue(p.headers.isEmpty())
    }

    @Test
    fun 损坏记录跳过其余照常解析() {
        val raw = """[{"name":"没有 id"},{"id":"ok","name":"正常"}]"""
        val decoded = AiProviderCodec.decode(raw)
        assertEquals(1, decoded.size)
        assertEquals("ok", decoded.first().id)
        assertEquals(emptyList<AiProvider>(), AiProviderCodec.decode("not json"))
    }

    @Test
    fun 规整去掉空白与无名请求头() {
        val messy = AiProvider(
            id = "id",
            name = "  名称  ",
            apiKey = " key ",
            baseUrl = " https://example.com ",
            headers = listOf(HeaderEntry("  ", "drop"), HeaderEntry(" X-A ", " v ")),
            maxConcurrency = -2,
        )
        val clean = AiProviderCodec.normalize(messy)
        assertEquals("名称", clean.name)
        assertEquals("key", clean.apiKey)
        assertEquals("https://example.com", clean.baseUrl)
        assertEquals(listOf(HeaderEntry("X-A", "v")), clean.headers)
        assertEquals(0, clean.maxConcurrency)
    }
}
