package com.riolu.vpn.core.agent

/**
 * 附件卡片可见动作的状态决策。
 *
 * 纯函数、不依赖 Android 框架，便于在本地单测中覆盖重试与导入的可见性判断。
 */
object AttachmentActionPolicy {

    /** 失败状态是否还能凭保留的 Uri 重试；Uri 已随进程结束/跨进程失效时只能提示重新选择 */
    fun canRetry(status: String, retainedUri: Boolean): Boolean =
        status == AttachmentStatus.FAILED && retainedUri

    /** 无保留 Uri 时，失败卡片是否应提示“请重新选择文件”，而不是假装可重试 */
    fun needsReselection(status: String, retainedUri: Boolean): Boolean =
        status == AttachmentStatus.FAILED && !retainedUri

    /** 已识别且可理解（含部分可理解）的附件是否提供“导入工作区”入口 */
    fun canImport(status: String): Boolean =
        status == AttachmentStatus.UNDERSTANDABLE || status == AttachmentStatus.PARTIAL
}
