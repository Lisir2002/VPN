package com.riolu.vpn.core.model

/**
 * 门户调用三态：网络失败与业务失败必须区分，调用方据此决定是否登出/清态。
 *
 * 契约：只有 [Denied]（业务确认）才允许触发登出/清态；
 * [NetworkError] 一律保留本地状态与快照，至多出「网络异常」提示。
 */
sealed interface PortalResult<out T> {
    /** 业务成功 */
    data class Ok<T>(val value: T) : PortalResult<T>

    /** 网络层失败：超时/DNS/连接重置/读写异常——绝不代表会话失效 */
    data class NetworkError(val message: String) : PortalResult<Nothing>

    /** 业务层失败：明确的未登录/被拒/响应语义不符（如 419、重定向登录页、无 "var user"） */
    data class Denied(val message: String) : PortalResult<Nothing>
}
