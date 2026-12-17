package com.riolu.vpn.linux

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 当前协程所在的项目工作区标识。
 *
 * 聊天、工具调用和后台任务通过它确定容器绑定的工作目录，
 * 这样用户切换工作区标签时，正在运行的任务仍留在原来的项目里。
 */
class WorkspaceContext(val workspaceId: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<WorkspaceContext>
}
