package com.riolu.vpn.data

import com.riolu.vpn.core.model.AiModel
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * AI 供应商配置仓储：本地增删改与启用开关。
 *
 * 配置只保存在本机，不随账号同步；API Key 与自定义请求头由 [SecretStore] 加密落盘，
 * 日志只记录名称与协议，不打印密钥内容。
 */
class AiProviderRepository(
    private val secretStore: SecretStore,
) {

    private val _providers = MutableStateFlow(AiProviderCodec.decode(secretStore.get(KEY)))
    val providers: StateFlow<List<AiProvider>> = _providers.asStateFlow()

    /** 新增或更新一条供应商配置，返回规整后的结果（新条目会补上 id） */
    fun save(provider: AiProvider): AiProvider {
        val clean = AiProviderCodec.normalize(provider)
            .let { if (it.id.isBlank()) it.copy(id = UUID.randomUUID().toString()) else it }
        val current = _providers.value
        val existed = current.any { it.id == clean.id }
        val next = if (existed) {
            current.map { if (it.id == clean.id) clean else it }
        } else {
            current + clean
        }
        persist(next)
        RioluLogger.i(
            TAG,
            if (existed) "更新 AI 供应商：${clean.name}（${clean.protocol.label}）"
            else "新增 AI 供应商：${clean.name}（${clean.protocol.label}）",
        )
        return clean
    }

    fun delete(id: String) {
        val current = _providers.value
        val target = current.firstOrNull { it.id == id } ?: return
        persist(current.filterNot { it.id == id })
        RioluLogger.i(TAG, "删除 AI 供应商：${target.name}")
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val current = _providers.value
        if (current.none { it.id == id }) return
        persist(current.map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    /** 只更新某家供应商的模型列表与默认模型，不动其余接入配置 */
    fun setModels(id: String, models: List<AiModel>, defaultModel: String) {
        val current = _providers.value
        val target = current.firstOrNull { it.id == id } ?: return
        persist(
            current.map {
                if (it.id == id) {
                    AiProviderCodec.normalize(
                        it.copy(models = models, defaultModel = defaultModel),
                    )
                } else {
                    it
                }
            },
        )
        RioluLogger.i(TAG, "更新模型列表：${target.name}，共 ${models.size} 个模型")
    }

    private fun persist(list: List<AiProvider>) {
        _providers.value = list
        secretStore.put(KEY, AiProviderCodec.encode(list))
    }

    private companion object {
        const val TAG = "AiProviders"
        const val KEY = "ai_providers_v1"
    }
}
