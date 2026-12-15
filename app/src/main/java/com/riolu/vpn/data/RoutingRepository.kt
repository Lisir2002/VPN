package com.riolu.vpn.data

import android.content.Context
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.vpn.AppRouting
import com.riolu.vpn.vpn.AppRoutingMode
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 应用分流域仓储：模式与两份名单。
 *
 * 名单变更要重建隧道才生效，本域只负责落盘与状态同步，
 * 重建时机由调用方（UI/服务）决定。
 */
class RoutingRepository(
    private val context: Context,
) {

    /** 应用分流：模式与两份名单，名单变更要重建隧道才生效 */
    val routingMode = MutableStateFlow(AppRouting.mode(context))
    val routingAllowed = MutableStateFlow(AppRouting.allowed(context))
    val routingDenied = MutableStateFlow(AppRouting.denied(context))

    /** 保存分流设置：只落盘与更新界面状态，隧道重建由调用方决定 */
    fun saveRouting(mode: AppRoutingMode, allowed: Set<String>, denied: Set<String>) {
        val self = context.packageName
        AppRouting.save(context, mode, allowed, denied)
        routingMode.value = mode
        routingAllowed.value = allowed - self
        routingDenied.value = denied - self
        RioluLogger.i(
            "Routing",
            "保存分流设置：${mode.title}，仅选定 ${routingAllowed.value.size} 个，排除选定 ${routingDenied.value.size} 个",
        )
    }

    /** 首页与设置页共用的一句话结论 */
    fun routingSummary(): String =
        AppRouting.summary(routingMode.value, routingAllowed.value, routingDenied.value)
}
