package com.riolu.vpn.net

import com.riolu.vpn.core.model.PortalResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionResultTest {

    @Test
    fun 首页网络异常映射为网络失败() {
        val failure = dashboardSubscriptionFailure(PortalResult.NetworkError("timeout"))
        requireNotNull(failure)
        assertEquals(SubscriptionIssue.Network, failure.failure.issue)
        assertEquals("网络异常，请检查网络后重试", failure.failure.message)
    }

    @Test
    fun 首页拒绝访问映射为登录态失效() {
        val failure = dashboardSubscriptionFailure(PortalResult.Denied("419"))
        requireNotNull(failure)
        assertEquals(SubscriptionIssue.SessionExpired, failure.failure.issue)
        assertEquals("登录态已过期，请重新登录", failure.failure.message)
    }

    @Test
    fun 首页成功不产生失败分类() {
        assertNull(dashboardSubscriptionFailure(PortalResult.Ok("<html>currentSubUrl=\"/sub\"</html>")))
    }

    @Test
    fun 会话失效与网络异常不混淆() {
        val network = dashboardSubscriptionFailure(PortalResult.NetworkError("reset"))
        val denied = dashboardSubscriptionFailure(PortalResult.Denied("419"))
        requireNotNull(network)
        requireNotNull(denied)
        assertFalse(network.failure.issue == denied.failure.issue)
        assertTrue(network.failure.issue == SubscriptionIssue.Network)
        assertTrue(denied.failure.issue == SubscriptionIssue.SessionExpired)
    }

    @Test
    fun 白名单校验失败记录安全摘要() {
        val failure = SubscriptionFailure(
            SubscriptionIssue.HostBlocked,
            "订阅域名未在放行范围内",
            scheme = "https",
            host = "evil.example.com",
        )
        val summary = failure.diagnosticSummary()
        assertTrue(summary.contains("HostBlocked"))
        assertTrue(summary.contains("scheme=https"))
        assertTrue(summary.contains("host=evil.example.com"))
        assertFalse(summary.contains("token="))
    }

    @Test
    fun HTTP错误只保留状态码与主机() {
        val failure = SubscriptionFailure(
            SubscriptionIssue.HttpError,
            "订阅接口返回 HTTP 403",
            httpCode = 403,
            scheme = "https",
            host = "user.riolu.work",
        )
        assertEquals(403, failure.httpCode)
        assertTrue(failure.diagnosticSummary().contains("http=403"))
        assertFalse(failure.diagnosticSummary().contains("token="))
    }
}
