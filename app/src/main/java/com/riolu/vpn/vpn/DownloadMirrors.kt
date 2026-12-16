package com.riolu.vpn.vpn

import android.content.Context

/**
 * 公共下载镜像开关。
 *
 * 开启时，GitHub 清单、内核、应用更新与 Alpine 资源会优先尝试第三方公共代理，
 * 代理站能看到请求的地址与访问来源；关闭后只直连 GitHub 与 Alpine 官方源。
 * 默认开启，用户可在「我的 - 应用设置」里关闭。
 */
object DownloadMirrors {

    private const val PREFS = "riolu_download"
    private const val KEY_MIRRORS = "use_mirrors"

    @Volatile
    var enabled: Boolean = true
        private set

    fun init(context: Context) {
        enabled = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_MIRRORS, true)
    }

    fun setEnabled(context: Context, value: Boolean) {
        enabled = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MIRRORS, value)
            .apply()
    }
}
