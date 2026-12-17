package com.riolu.vpn.data

import android.content.Context
import com.riolu.vpn.core.agent.SearchProviderConfig
import com.riolu.vpn.net.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 搜索服务配置的本机存储。
 *
 * 只保存主搜索源；早期版本写入的外部服务地址与密钥会在读取时清理。
 */
class SearchProviderStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val secret = SecretStore(appContext)

    private val _config = MutableStateFlow(read())
    val config: StateFlow<SearchProviderConfig> = _config.asStateFlow()

    init {
        purgeLegacyConfig()
    }

    fun current(): SearchProviderConfig = _config.value

    @Synchronized
    fun save(value: SearchProviderConfig) {
        val normalized = value.normalized()
        prefs.edit()
            .putString(KEY_PRIMARY, normalized.primary)
            .apply()
        _config.value = normalized
    }

    private fun read(): SearchProviderConfig {
        val primary = prefs.getString(KEY_PRIMARY, SearchProviderConfig.PRIMARY_AUTO).orEmpty()
        return SearchProviderConfig(primary = primary).normalized()
    }

    /** 清理旧版本遗留的 SearXNG 地址与外部搜索密钥 */
    private fun purgeLegacyConfig() {
        prefs.edit()
            .remove(KEY_SEARXNG_URL)
            .remove(KEY_TAVILY_KEY)
            .remove(KEY_BOCHA_KEY)
            .apply()
        secret.remove(KEY_SEARXNG_TOKEN)
        secret.remove(KEY_TAVILY_KEY)
        secret.remove(KEY_BOCHA_KEY)
    }

    private companion object {
        const val PREFS = "riolu_search"
        const val KEY_PRIMARY = "primary"
        const val KEY_SEARXNG_URL = "searxng_url"
        const val KEY_SEARXNG_TOKEN = "searxng_token"
        const val KEY_TAVILY_KEY = "tavily_key"
        const val KEY_BOCHA_KEY = "bocha_key"
    }
}
