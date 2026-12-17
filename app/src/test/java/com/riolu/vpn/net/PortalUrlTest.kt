package com.riolu.vpn.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalUrlTest {

    @Test
    fun 白名单域名且使用https时通过() {
        assertTrue(PortalClient.isAllowedSubscriptionUrl("https://user.riolu-node.link/sub?token=abc"))
        assertTrue(PortalClient.isAllowedSubscriptionUrl("https://user.riolu.work/"))
        assertTrue(PortalClient.isAllowedSubscriptionUrl("https://app.rioluiii.link:443/sub"))
    }

    @Test
    fun 门户下发的订阅服务域名通过() {
        assertTrue(PortalClient.isAllowedSubscriptionUrl("https://api1.0443.org.uk/sub?token=abc"))
        assertTrue(PortalClient.isAllowedSubscriptionUrl("https://0443.org.uk/sub"))
        assertTrue(PortalClient.isAllowedSubscriptionUrl("https://api2.0443.org.uk/sub"))
    }

    @Test
    fun 仿冒订阅服务域名被拒绝() {
        assertFalse(PortalClient.isAllowedSubscriptionUrl("https://evil-0443.org.uk/sub"))
        assertFalse(PortalClient.isAllowedSubscriptionUrl("https://api1.0443.org.uk.evil.com/sub"))
        assertFalse(PortalClient.isAllowedSubscriptionUrl("https://api1.0443.org.uk@evil.com/sub"))
    }

    @Test
    fun 明文http被拒绝() {
        assertFalse(PortalClient.isAllowedSubscriptionUrl("http://user.riolu-node.link/sub"))
    }

    @Test
    fun 非白名单域名被拒绝() {
        assertFalse(PortalClient.isAllowedSubscriptionUrl("https://evil.example.com/sub"))
        assertFalse(PortalClient.isAllowedSubscriptionUrl("https://user.riolu-node.link.evil.com/sub"))
        assertFalse(PortalClient.isAllowedSubscriptionUrl("https://sub.user.riolu-node.link/sub"))
    }

    @Test
    fun 用userinfo伪装成白名单域名被拒绝() {
        assertFalse(PortalClient.isAllowedSubscriptionUrl("https://user.riolu-node.link@evil.com/sub"))
    }

    @Test
    fun 非法地址被拒绝() {
        assertFalse(PortalClient.isAllowedSubscriptionUrl(""))
        assertFalse(PortalClient.isAllowedSubscriptionUrl("not a url"))
        assertFalse(PortalClient.isAllowedSubscriptionUrl("ftp://user.riolu-node.link/sub"))
    }
}
