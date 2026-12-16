package com.riolu.vpn.core.agent

import kotlinx.coroutines.CancellationException

/**
 * 协程取消不是工具执行失败，不能当成普通异常转成错误结果。
 *
 * 工具的兜底捕获、重试与并发抓取在转交错误前先调用这里，
 * 让停止生成或离开页面能沿着协程链完整向上传播。
 */
fun Throwable.rethrowIfCancellation() {
    if (this is CancellationException) throw this
}

/**
 * 与 [runCatching] 相同，但不会吞掉 [CancellationException]。
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (error: Throwable) {
        error.rethrowIfCancellation()
        Result.failure(error)
    }
}

private val LEGACY_CANCELLATION_ERROR =
    Regex("""^[^\n]{0,30}失败：[A-Za-z0-9_$.]+ was cancelled(?: normally)?$""")

/**
 * 旧版本把协程取消写成了带混淆类名的失败原因；整理历史上下文时还原成可读的停止说明。
 *
 * 新版本不再产生这类文案，这里只负责读取旧对话时兼容处理。
 */
fun normalizeLegacyCancellationMessage(output: String): String {
    val trimmed = output.trim()
    if (trimmed.isEmpty()) return output
    return if (LEGACY_CANCELLATION_ERROR.matches(trimmed)) "已停止，没有拿到完整结果。" else output
}