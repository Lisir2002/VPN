package com.riolu.vpn.core.agent

import java.util.Locale

/** 可选搜索服务的本机配置：主搜索源与各服务的地址、密钥 */
data class SearchProviderConfig(
    val primary: String = PRIMARY_AUTO,
    val searxngUrl: String = "",
    val searxngKey: String = "",
    val tavilyKey: String = "",
    val bochaKey: String = "",
) {
    fun normalized(): SearchProviderConfig = copy(
        primary = normalizePrimary(primary),
        searxngUrl = searxngUrl.trim().trimEnd('/'),
        searxngKey = searxngKey.trim(),
        tavilyKey = tavilyKey.trim(),
        bochaKey = bochaKey.trim(),
    )

    fun isConfigured(provider: String): Boolean = when (provider) {
        PRIMARY_SEARXNG -> searxngUrl.isNotBlank()
        PRIMARY_TAVILY -> tavilyKey.isNotBlank()
        PRIMARY_BOCHA -> bochaKey.isNotBlank()
        else -> true
    }

    fun primaryLabel(): String = when (normalizePrimary(primary)) {
        PRIMARY_AUTO -> if (preferredConfiguredProvider() != null) "自动 · 优先${labelOf(preferredConfiguredProvider()!!)}" else "自动 · 必应"
        else -> labelOf(normalizePrimary(primary)) + if (isConfigured(normalizePrimary(primary))) "" else " · 未配置"
    }

    /** 自动模式下优先使用已配置的外部服务，顺序为 SearXNG、Tavily、博查 */
    fun preferredConfiguredProvider(): String? = when {
        searxngUrl.isNotBlank() -> PRIMARY_SEARXNG
        tavilyKey.isNotBlank() -> PRIMARY_TAVILY
        bochaKey.isNotBlank() -> PRIMARY_BOCHA
        else -> null
    }

    companion object {
        const val PRIMARY_AUTO = "auto"
        const val PRIMARY_BING = "bing"
        const val PRIMARY_GITHUB = "github"
        const val PRIMARY_DOUYIN = "douyin"
        const val PRIMARY_SEARXNG = "searxng"
        const val PRIMARY_TAVILY = "tavily"
        const val PRIMARY_BOCHA = "bocha"

        val PRIMARY_OPTIONS = listOf(PRIMARY_AUTO, PRIMARY_BING, PRIMARY_SEARXNG, PRIMARY_TAVILY, PRIMARY_BOCHA)

        fun normalizePrimary(raw: String): String {
            val value = raw.trim().lowercase(Locale.ROOT)
            return when (value) {
                PRIMARY_AUTO, PRIMARY_BING, PRIMARY_GITHUB, PRIMARY_DOUYIN,
                PRIMARY_SEARXNG, PRIMARY_TAVILY, PRIMARY_BOCHA -> value
                else -> PRIMARY_AUTO
            }
        }

        fun labelOf(provider: String): String = when (normalizePrimary(provider)) {
            PRIMARY_AUTO -> "自动"
            PRIMARY_BING -> "必应"
            PRIMARY_GITHUB -> "GitHub"
            PRIMARY_DOUYIN -> "抖音"
            PRIMARY_SEARXNG -> "SearXNG"
            PRIMARY_TAVILY -> "Tavily"
            PRIMARY_BOCHA -> "博查"
            else -> "未知"
        }
    }
}
