package com.riolu.vpn.data

import com.riolu.vpn.core.model.AiModel
import com.riolu.vpn.core.model.AiProtocol
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.core.model.HeaderEntry
import org.json.JSONArray
import org.json.JSONObject

/**
 * AI 供应商列表的本地存储格式：JSON 数组，一条记录对应一个供应商。
 *
 * 整份内容（含 API Key 与自定义请求头）写进加密存储，不落普通偏好文件；
 * 解析时只信任 id 非空，字段缺失用默认值补齐，坏记录跳过，不影响其余供应商。
 */
internal object AiProviderCodec {

    fun encode(list: List<AiProvider>): String {
        val array = JSONArray()
        list.forEach { provider ->
            array.put(
                JSONObject().apply {
                    put("id", provider.id)
                    put("name", provider.name)
                    put("apiKey", provider.apiKey)
                    put("baseUrl", provider.baseUrl)
                    put("headers", JSONArray().apply {
                        provider.headers.forEach { entry ->
                            put(
                                JSONObject().apply {
                                    put("name", entry.name)
                                    put("value", entry.value)
                                },
                            )
                        }
                    })
                    put("protocol", provider.protocol.name)
                    put("enabled", provider.enabled)
                    put("maxConcurrency", provider.maxConcurrency)
                    put("fullUrl", provider.fullUrl)
                    put("responseApi", provider.responseApi)
                    put("cacheBreakpoints", provider.cacheBreakpoints)
                    put("interactionsApi", provider.interactionsApi)
                    put("models", JSONArray().apply {
                        provider.models.forEach { model ->
                            put(
                                JSONObject().apply {
                                    put("id", model.id)
                                    put("displayName", model.displayName)
                                },
                            )
                        }
                    })
                    put("defaultModel", provider.defaultModel)
                },
            )
        }
        return array.toString()
    }

    fun decode(raw: String?): List<AiProvider> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                val id = obj.optString("id").trim()
                if (id.isEmpty()) return@mapNotNull null
                val protocol = runCatching { AiProtocol.valueOf(obj.optString("protocol")) }
                    .getOrDefault(AiProtocol.OpenAi)
                val headers = obj.optJSONArray("headers")?.let { items ->
                    (0 until items.length()).mapNotNull { i ->
                        val item = items.optJSONObject(i) ?: return@mapNotNull null
                        val name = item.optString("name").trim()
                        if (name.isEmpty()) return@mapNotNull null
                        HeaderEntry(name = name, value = item.optString("value"))
                    }
                }.orEmpty()
                val models = obj.optJSONArray("models")?.let { items ->
                    (0 until items.length()).mapNotNull { i ->
                        val item = items.optJSONObject(i) ?: return@mapNotNull null
                        val id = item.optString("id").trim()
                        if (id.isEmpty()) return@mapNotNull null
                        AiModel(id = id, displayName = item.optString("displayName").trim())
                    }
                }.orEmpty()
                AiProvider(
                    id = id,
                    name = obj.optString("name").trim(),
                    apiKey = obj.optString("apiKey"),
                    baseUrl = obj.optString("baseUrl"),
                    headers = headers,
                    protocol = protocol,
                    enabled = obj.optBoolean("enabled", true),
                    maxConcurrency = obj.optInt("maxConcurrency", 0).coerceAtLeast(0),
                    fullUrl = obj.optBoolean("fullUrl", false),
                    responseApi = obj.optBoolean("responseApi", false),
                    cacheBreakpoints = obj.optBoolean("cacheBreakpoints", true),
                    interactionsApi = obj.optBoolean("interactionsApi", false),
                    models = models,
                    defaultModel = obj.optString("defaultModel").trim(),
                )
            }
        }.getOrDefault(emptyList())
    }

    /** 保存前规整字段：去首尾空白、丢掉没名字的请求头、并发数不为负 */
    fun normalize(provider: AiProvider): AiProvider = provider.copy(
        name = provider.name.trim(),
        apiKey = provider.apiKey.trim(),
        baseUrl = provider.baseUrl.trim(),
        headers = provider.headers.mapNotNull { entry ->
            val name = entry.name.trim()
            if (name.isEmpty()) null else HeaderEntry(name = name, value = entry.value.trim())
        },
        maxConcurrency = provider.maxConcurrency.coerceAtLeast(0),
        models = provider.models.mapNotNull { model ->
            val id = model.id.trim()
            if (id.isEmpty()) null else AiModel(id = id, displayName = model.displayName.trim())
        }.distinctBy { it.id },
        defaultModel = provider.defaultModel.trim(),
    )
}
