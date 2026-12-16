package com.riolu.vpn.core.agent

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CancellationTest {

    @Test
    fun 取消异常会原样向上抛出() {
        val cancelled = CancellationException("用户已停止生成")
        var caught: Throwable? = null
        try {
            runCatchingCancellable {
                throw cancelled
            }
        } catch (error: Throwable) {
            caught = error
        }
        assertSame(cancelled, caught)
    }

    @Test
    fun 普通异常仍然转成失败结果() {
        val result = runCatchingCancellable<Int> {
            throw IllegalStateException("磁盘已满")
        }
        assertTrue(result.isFailure)
        assertEquals("磁盘已满", result.exceptionOrNull()?.message)
    }

    @Test
    fun 旧版混淆类名取消文案归一为已停止() {
        assertEquals(
            "已停止，没有拿到完整结果。",
            normalizeLegacyCancellationMessage("工具执行失败：pf2 was cancelled"),
        )
        assertEquals(
            "已停止，没有拿到完整结果。",
            normalizeLegacyCancellationMessage("网页搜索失败：Job was cancelled normally"),
        )
    }

    @Test
    fun 普通失败文案保持不变() {
        val text = "工具执行失败：隔离进程当前不可用"
        assertEquals(text, normalizeLegacyCancellationMessage(text))
        assertEquals("", normalizeLegacyCancellationMessage(""))
    }
}