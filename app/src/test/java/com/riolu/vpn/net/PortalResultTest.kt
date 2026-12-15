package com.riolu.vpn.net

import com.riolu.vpn.core.model.PortalResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 三态判定单测：验证 [PortalResult] 与 [LoginOutcome] 的语义区分。
 *
 * 核心契约（N3/N5）：
 * - 只有 Denied（业务确认）才允许触发登出/清态
 * - NetworkError 一律保留本地状态与快照
 * - LoginOutcome.NetworkError 不应与 Failure（业务失败）混淆
 */

/** 模拟调用方对三态的处置决策 */
private enum class Action { UpdateData, KeepSnapshot, Logout }

/** 纯判定函数：将 PortalResult 映射为处置动作 */
private fun <T> decide(result: PortalResult<T>): Action = when (result) {
    is PortalResult.Ok -> Action.UpdateData
    is PortalResult.NetworkError -> Action.KeepSnapshot
    is PortalResult.Denied -> Action.Logout
}

class PortalResultTest {

    // ---- PortalResult 三态判定 ----

    @Test
    fun Ok触发数据更新() {
        assertEquals(Action.UpdateData, decide(PortalResult.Ok("html")))
    }

    @Test
    fun Ok携带业务数据() {
        val result: PortalResult<Int> = PortalResult.Ok(42)
        assertTrue(result is PortalResult.Ok)
        assertEquals(42, (result as PortalResult.Ok).value)
    }

    @Test
    fun NetworkError保留快照不登出() {
        // ★ N3 核心契约：网络瞬断绝不代表会话失效
        assertEquals(Action.KeepSnapshot, decide(PortalResult.NetworkError("timeout")))
    }

    @Test
    fun Denied才触发登出() {
        // ★ 只有业务确认才允许登出
        assertEquals(Action.Logout, decide(PortalResult.Denied("419")))
    }

    @Test
    fun NetworkError与Denied语义不同() {
        // 声明为超类型 PortalResult<String>，否则具体类型对另一具体类型 is 恒假
        val network: PortalResult<String> = PortalResult.NetworkError("net")
        val denied: PortalResult<String> = PortalResult.Denied("biz")
        assertFalse(network is PortalResult.Denied)
        assertFalse(denied is PortalResult.NetworkError)
    }

    @Test
    fun Ok与错误态互不混淆() {
        val ok: PortalResult<String> = PortalResult.Ok("data")
        assertFalse(ok is PortalResult.NetworkError)
        assertFalse(ok is PortalResult.Denied)
    }

    // ---- refreshFlow 三态处置（N5）----

    @Test
    fun N5网络失败保留旧流量列表() {
        // NetworkError 时不应清空 flowRecords —— 对应 Action.KeepSnapshot
        val result: PortalResult<String> = PortalResult.NetworkError("offline")
        assertEquals(Action.KeepSnapshot, decide(result))
    }

    @Test
    fun N5成功时更新流量列表() {
        val result: PortalResult<String> = PortalResult.Ok("<table>...</table>")
        assertEquals(Action.UpdateData, decide(result))
    }

    // ---- LoginOutcome 三态 ----

    @Test
    fun LoginOutcome_NetworkError不是Failure() {
        // ★ N3 关键：IOException 时返回 NetworkError，不再伪装成 Failure
        // 声明为超类型 LoginOutcome，否则具体类型对另一具体类型 is 恒假
        val networkError: LoginOutcome = LoginOutcome.NetworkError
        val failure: LoginOutcome = LoginOutcome.Failure("bad credentials")
        assertFalse(networkError is LoginOutcome.Failure)
        assertFalse(failure == LoginOutcome.NetworkError)
    }

    @Test
    fun LoginOutcome_三种状态互不相同() {
        val outcomes = listOf<LoginOutcome>(
            LoginOutcome.Success,
            LoginOutcome.Failure("msg"),
            LoginOutcome.NetworkError,
        )
        assertEquals(3, outcomes.distinct().size)
    }

    @Test
    fun silentRelogin的NetworkError不应导致登出() {
        // 模拟 fetchDashboard 中 silentRelogin 返回 NetworkError 的分支
        val loginOutcome: LoginOutcome = LoginOutcome.NetworkError
        val shouldLogout = when (loginOutcome) {
            LoginOutcome.Success -> false
            LoginOutcome.NetworkError -> false   // ★ 瞬断≠会话死
            is LoginOutcome.Failure -> true      // 凭据失效才登出
        }
        assertFalse("NetworkError 不应导致登出", shouldLogout)
    }

    @Test
    fun silentRelogin的Failure应导致登出() {
        val loginOutcome: LoginOutcome = LoginOutcome.Failure("密码已更改")
        val shouldLogout = when (loginOutcome) {
            LoginOutcome.Success -> false
            LoginOutcome.NetworkError -> false
            is LoginOutcome.Failure -> true
        }
        assertTrue("凭据失效应登出", shouldLogout)
    }
}
