package com.riolu.vpn.net

import com.riolu.vpn.core.model.PortalResult

/**
 * 订阅拉取与写入失败分类。界面文案按分类给出，避免把会话、页面解析或本地写入问题说成网络异常。
 */
enum class SubscriptionIssue {
    /** 登录态失效或门户拒绝访问 */
    SessionExpired,

    /** 超时、DNS、连接重置等网络层异常 */
    Network,

    /** 首页脚本里找不到订阅地址 */
    ParseFailed,

    /** 订阅地址 scheme/host 未通过白名单校验 */
    HostBlocked,

    /** 订阅接口返回非 200 状态码 */
    HttpError,

    /** 订阅响应为空或被挑战页拦截 */
    EmptyBody,

    /** 本地订阅配置写入失败 */
    LocalWriteFailed,

    /** 未归类的本地流程失败 */
    Unknown,
}

data class SubscriptionFailure(
    val issue: SubscriptionIssue,
    val message: String,
    val httpCode: Int? = null,
    val scheme: String? = null,
    val host: String? = null,
)

sealed interface SubscriptionOutcome {
    data class Success(val yaml: String) : SubscriptionOutcome

    data class Failed(val failure: SubscriptionFailure) : SubscriptionOutcome {
        constructor(issue: SubscriptionIssue, message: String) : this(
            SubscriptionFailure(issue, message),
        )
    }

    val isSuccess: Boolean get() = this is Success
}

/** 门户首页结果映射为订阅失败分类；成功时返回 null。 */
fun dashboardSubscriptionFailure(result: PortalResult<*>): SubscriptionOutcome.Failed? = when (result) {
    is PortalResult.Ok -> null
    is PortalResult.NetworkError -> SubscriptionOutcome.Failed(
        SubscriptionIssue.Network,
        "网络异常，请检查网络后重试",
    )
    is PortalResult.Denied -> SubscriptionOutcome.Failed(
        SubscriptionIssue.SessionExpired,
        "登录态已过期，请重新登录",
    )
}

/** 订阅失败的安全诊断摘要：只保留分类、协议、主机、HTTP 码，不携带完整 URL 或 token。 */
fun SubscriptionFailure.diagnosticSummary(): String = buildString {
    append(issue.name)
    scheme?.let { append(" scheme=").append(it) }
    host?.let { append(" host=").append(it) }
    httpCode?.let { append(" http=").append(it) }
}
