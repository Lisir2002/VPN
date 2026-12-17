package com.riolu.vpn.core.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 工具执行期间推给界面的实时进度 */
data class ToolProgressUpdate(
    val percent: Int? = null,
    val text: String = "",
)

/** 挂在调用协程上下文上的进度上报器，工具内部无需感知界面实现 */
class ToolProgressReporter(
    val onProgress: suspend (ToolProgressUpdate) -> Unit,
) : AbstractCoroutineContextElement(ToolProgressReporter) {
    companion object Key : CoroutineContext.Key<ToolProgressReporter>
}
