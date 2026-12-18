package com.riolu.vpn.core.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentActionPolicyTest {

    @Test
    fun `失败且保留 Uri 时允许重试`() {
        assertTrue(AttachmentActionPolicy.canRetry(AttachmentStatus.FAILED, retainedUri = true))
        assertFalse(AttachmentActionPolicy.needsReselection(AttachmentStatus.FAILED, retainedUri = true))
    }

    @Test
    fun `失败但 Uri 已失效时提示重新选择而非假装可重试`() {
        assertFalse(AttachmentActionPolicy.canRetry(AttachmentStatus.FAILED, retainedUri = false))
        assertTrue(AttachmentActionPolicy.needsReselection(AttachmentStatus.FAILED, retainedUri = false))
    }

    @Test
    fun `非失败状态不提供重试`() {
        assertFalse(AttachmentActionPolicy.canRetry(AttachmentStatus.UNDERSTANDABLE, retainedUri = true))
        assertFalse(AttachmentActionPolicy.needsReselection(AttachmentStatus.PARTIAL, retainedUri = false))
    }

    @Test
    fun `可理解与部分可理解提供导入入口`() {
        assertTrue(AttachmentActionPolicy.canImport(AttachmentStatus.UNDERSTANDABLE))
        assertTrue(AttachmentActionPolicy.canImport(AttachmentStatus.PARTIAL))
    }

    @Test
    fun `接收中失败取消状态不提供导入入口`() {
        assertFalse(AttachmentActionPolicy.canImport(AttachmentStatus.RECEIVING))
        assertFalse(AttachmentActionPolicy.canImport(AttachmentStatus.FAILED))
        assertFalse(AttachmentActionPolicy.canImport(AttachmentStatus.CANCELLED))
    }
}
