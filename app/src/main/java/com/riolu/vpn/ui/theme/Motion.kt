package com.riolu.vpn.ui.theme

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring

/**
 * 全站统一的动效参数：轻微回弹，不做大幅位移。
 *
 * 阻尼比 0.8；响应时间 0.35s 换算成 Compose 的刚度
 * stiffness = (2π / response)² ≈ 322。
 */
object RioluMotion {
    const val SpringDamping = 0.8f
    const val SpringStiffness = 322f

    /** 列表逐项进场间隔，秒 */
    const val StaggerSeconds = 0.04f

    /** 列表进场上浮距离，dp */
    const val EnterOffsetDp = 12

    /** 按钮按下时的缩放 */
    const val PressScale = 0.97f

    /** 收藏心形弹动的峰值缩放 */
    const val HeartPeak = 1.25f

    fun <T> springSpec(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = SpringDamping,
        stiffness = SpringStiffness,
        visibilityThreshold = visibilityThreshold,
    )
}
