package com.riolu.vpn.vpn

import android.content.Context
import android.net.VpnService
import com.riolu.vpn.log.RioluLogger

/**
 * 应用分流：决定哪些应用的数据进入隧道。
 *
 * 隧道建立时由系统一次性登记，之后只认这份名单，所以改名单必须重建隧道；
 * 名单之外的应用照常走手机本身的网络，与节点和订阅规则无关。
 */
enum class AppRoutingMode(val title: String, val summary: String) {
    /** 全部应用走隧道 */
    Global("全局", "所有应用都走隧道"),

    /** 只有名单里的应用走隧道 */
    Allow("仅选定", "只有选中的应用走隧道"),

    /** 名单里的应用不走隧道 */
    Deny("排除选定", "选中的应用不走隧道"),
}

object AppRouting {

    private const val TAG = "AppRouting"
    private const val PREFS = "riolu_routing"
    private const val KEY_MODE = "mode"
    private const val KEY_ALLOW = "allow"
    private const val KEY_DENY = "deny"

    fun mode(context: Context): AppRoutingMode {
        val raw = prefs(context).getString(KEY_MODE, null) ?: return AppRoutingMode.Global
        return runCatching { AppRoutingMode.valueOf(raw) }.getOrDefault(AppRoutingMode.Global)
    }

    fun allowed(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_ALLOW, null)?.toSet().orEmpty()

    fun denied(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_DENY, null)?.toSet().orEmpty()

    /** 两种名单各自保存，来回切模式不用重新勾 */
    fun save(context: Context, mode: AppRoutingMode, allowed: Set<String>, denied: Set<String>) {
        val self = context.packageName
        prefs(context).edit()
            .putString(KEY_MODE, mode.name)
            .putStringSet(KEY_ALLOW, allowed - self)
            .putStringSet(KEY_DENY, denied - self)
            .apply()
        RioluLogger.i(
            TAG,
            "分流模式：${mode.title}，允许 ${(allowed - self).size}，排除 ${(denied - self).size}",
        )
    }

    /**
     * 把名单写进隧道配置。
     *
     * 自身始终排除：应用自己的出站流量要直接落到底层网络，
     * 进了隧道会和内核的出站连接绕成回环。
     */
    fun apply(builder: VpnService.Builder, context: Context) {
        val self = context.packageName
        val current = mode(context)
        when (current) {
            AppRoutingMode.Global -> builder.addDisallowedApplication(self)

            AppRoutingMode.Allow -> {
                val list = allowed(context) - self
                if (list.isEmpty()) {
                    // 正常路径已在服务与 UI 入口拦截空名单；走到这里说明拦截被绕过，记告警后兜底
                    RioluLogger.w(TAG, "仅选定模式名单为空，已由上层拦截；此处兜底")
                    builder.addDisallowedApplication(self)
                } else {
                    list.forEach { pkg ->
                        runCatching { builder.addAllowedApplication(pkg) }
                            .onFailure {
                                RioluLogger.w(TAG, "跳过无法代理的应用 ${pkg}：${it.message}")
                            }
                    }
                }
            }

            AppRoutingMode.Deny -> {
                (denied(context) + self).forEach { pkg ->
                    runCatching { builder.addDisallowedApplication(pkg) }
                        .onFailure {
                            RioluLogger.w(TAG, "跳过无法排除的应用 ${pkg}：${it.message}")
                        }
                }
            }
        }
        RioluLogger.i(TAG, "隧道应用分流：${current.title}")
    }

    /** 首页与设置页的一句话结论 */
    fun summary(mode: AppRoutingMode, allowed: Set<String>, denied: Set<String>): String =
        when (mode) {
            AppRoutingMode.Global -> "所有应用走隧道"
            AppRoutingMode.Allow -> when {
                allowed.isEmpty() -> "仅选定模式未选应用，无法连接"
                else -> "仅 ${allowed.size} 个应用走隧道"
            }
            AppRoutingMode.Deny -> when {
                denied.isEmpty() -> "没有排除应用，等同于全局"
                else -> "排除 ${denied.size} 个应用"
            }
        }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
