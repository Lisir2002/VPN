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
 * 主搜索源与 SearXNG 地址放在普通偏好里；SearXNG 访问令牌、Tavily Key、博查 Key
 * 走 SecretStore 加密保存，不进入普通偏好或日志。
 */
class SearchProviderStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val secret = SecretStore(appContext)

    private val _config = MutableStateFlow(read())
    val config: StateFlow<SearchProviderConfig> = _config.asStateFlow()

    fun current(): SearchProviderConfig = _config.value

    @Synchronized
    fun save(value: SearchProviderConfig) {
        val normalized = value.normalized()
        prefs.edit()
            .putString(KEY_PRIMARY, normalized.primary)
            .putString(KEY_SEARXNG_URL, normalized.searxngUrl)
            .apply()
        putSecret(KEY_SEARXNG_TOKEN, normalized.searxngKey)
        putSecret(KEY_TAVILY_KEY, normalized.tavilyKey)
        putSecret(KEY_BOCHA_KEY, normalized.bochaKey)
        _config.value = normalized
    }

    private fun read(): SearchProviderConfig {
        val primary = prefs.getString(KEY_PRIMARY, SearchProviderConfig.PRIMARY_AUTO).orEmpty()
        val url = prefs.getString(KEY_SEARXNG_URL, "").orEmpty()
        return SearchProviderConfig(
            primary = SearchProviderConfig.normalizePrimary(primary),
            searxngUrl = url,
            searxngKey = secret.get(KEY_SEARXNG_TOKEN).orEmpty(),
            tavilyKey = secret.get(KEY_TAVILY_KEY).orEmpty(),
            bochaKey = secret.get(KEY_BOCHA_KEY).orEmpty(),
        ).normalized()
    }

    private fun putSecret(key: String, value: String) {
        if (value.isBlank()) secret.remove(key) else secret.put(key, value)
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
