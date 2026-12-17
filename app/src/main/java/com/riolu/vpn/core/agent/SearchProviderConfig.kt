package com.riolu.vpn.core.agent

import java.util.Locale

/** 搜索服务的本机配置：只保留主搜索源选择，历史外部服务配置会在读取时归一化为自动 */
data class SearchProviderConfig(
    val primary: String = PRIMARY_AUTO,
) {
    fun normalized(): SearchProviderConfig = copy(primary = normalizePrimary(primary))

    fun primaryLabel(): String = when (normalizePrimary(primary)) {
        PRIMARY_AUTO -> "自动 · 必应"
        else -> labelOf(normalizePrimary(primary))
    }

    companion object {
        const val PRIMARY_AUTO = "auto"
        const val PRIMARY_BING = "bing"
        const val PRIMARY_GITHUB = "github"
        const val PRIMARY_DOUYIN = "douyin"

        val PRIMARY_OPTIONS = listOf(PRIMARY_AUTO, PRIMARY_BING)

        fun normalizePrimary(raw: String): String {
            val value = raw.trim().lowercase(Locale.ROOT)
            return when (value) {
                PRIMARY_AUTO, PRIMARY_BING, PRIMARY_GITHUB, PRIMARY_DOUYIN -> value
                else -> PRIMARY_AUTO
            }
        }

        fun labelOf(provider: String): String = when (normalizePrimary(provider)) {
            PRIMARY_AUTO -> "自动"
            PRIMARY_BING -> "必应"
            PRIMARY_GITHUB -> "GitHub"
            PRIMARY_DOUYIN -> "抖音"
            else -> "未知"
        }
    }
}
