package com.riolu.vpn.core.agent.multimodal

/** 用户对“当前供应商不支持图片、是否降级为纯文本”的选择 */
enum class MediaConsentDecision {
    /** 本次允许降级，不改持久化授权 */
    AllowOnce,

    /** 当前供应商始终允许降级，后续不再询问 */
    AllowAlways,

    /** 拒绝降级；附件保留并标记未识别，本轮不带图片 */
    Deny,
}

/** 一条降级审计记录；只记录元信息与决策，禁止写入图片正文、base64、密钥或 Authorization 头 */
data class MediaConsentAudit(
    val supplierId: String,
    val model: String,
    val protocol: String,
    val errorCode: Int?,
    val errorKind: MediaErrorKind,
    val attachmentIds: List<String>,
    val attachmentSha256: List<String>,
    val decision: MediaConsentDecision,
    val timestampMs: Long,
)

/** 供应商维度的降级授权判定；纯函数，便于单测覆盖 */
object MediaConsentPolicy {

    /** 是否允许在不询问的情况下直接降级；仅“始终允许”命中已存授权时为真 */
    fun mayAutoFallback(stored: MediaConsentDecision?): Boolean = stored == MediaConsentDecision.AllowAlways

    /** 把用户本次选择落成持久化结论；仅“始终允许”写入供应商维度，其余不落库 */
    fun persistForSupplier(decision: MediaConsentDecision): Boolean =
        decision == MediaConsentDecision.AllowAlways
}
