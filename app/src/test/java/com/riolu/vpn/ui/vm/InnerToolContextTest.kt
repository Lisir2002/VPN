package com.riolu.vpn.ui.vm

import com.riolu.vpn.linux.WorkspaceContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Code Mode 桥接上下文传播回归：
 * Rhino 在求值线程上同步回调 bridge，普通函数闭包不携带外层协程上下文；
 * 新起的 runBlocking 必须显式注入会话/工作区上下文，内部工具才能读到真实会话收件箱。
 */
class InnerToolContextTest {

    @Test
    fun 旧桥接形态在普通回调内丢失工作区上下文() = runBlocking {
        // 模拟 Rhino 求值线程上同步调用的普通 bridge 回调；闭包不携带外层协程上下文
        var captured = "?"
        val bridge: () -> Unit = {
            runBlocking {
                withContext(Dispatchers.Unconfined) {
                    captured = currentCoroutineContext()[WorkspaceContext]?.taskId ?: "default"
                }
            }
        }
        bridge()
        assertEquals("default", captured)
    }

    @Test
    fun 显式绑定上下文后桥接内读到真实会话() {
        val captured = runInBoundContext(
            WorkspaceContext("ws-a", "conv-a"),
            Dispatchers.Unconfined,
        ) {
            currentCoroutineContext()[WorkspaceContext]?.taskId ?: "default"
        }
        assertEquals("conv-a", captured)
    }

    @Test
    fun 显式绑定上下文后工作区标识同样保留() {
        val captured = runInBoundContext(
            WorkspaceContext("ws-a", "conv-a"),
            Dispatchers.Unconfined,
        ) {
            currentCoroutineContext()[WorkspaceContext]?.workspaceId ?: "default"
        }
        assertEquals("ws-a", captured)
    }

    @Test
    fun 工具本体切IO线程后上下文不丢() = runBlocking(WorkspaceContext("ws-a", "conv-a")) {
        val got = runToolOffMain {
            currentCoroutineContext()[WorkspaceContext]?.taskId ?: "default"
        }
        assertEquals("conv-a", got)
    }
}
