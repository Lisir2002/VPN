package com.riolu.vpn.linux.module

import com.riolu.vpn.linux.ContainerProvision
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleManagerTest {

    @Test
    fun `清单解析保留目录版本与 socket`() {
        val root = JSONObject()
            .put("id", "postgresql")
            .put("version", "19.0")
            .put("displayName", "PostgreSQL")
            .put("dataDir", ContainerProvision.PGDATA)
            .put("logDir", ContainerProvision.DATA_DIR)
            .put("socket", ContainerProvision.SOCKET_DIR)
        val manifest = ModuleManifest.fromJson(root)
        assertEquals(ContainerProvision.PGDATA, manifest.dataDir)
        assertEquals(ContainerProvision.SOCKET_DIR, manifest.socket)
    }

    @Test
    fun `清单缺少必填字段时拒绝解析`() {
        val root = JSONObject().put("id", "postgresql")
        var failed = false
        runCatching { ModuleManifest.fromJson(root) }.onFailure { failed = true }
        assertTrue(failed)
    }

    @Test
    fun `PG 模块沿用既有数据目录不搬迁`() {
        val module = PgsqlModule()
        assertEquals(ContainerProvision.PGDATA, module.legacyDataDir)
        assertEquals(ContainerProvision.PGDATA, module.manifest().dataDir)
        assertEquals(ContainerProvision.SOCKET_DIR, module.manifest().socket)
    }

    @Test
    fun `启停命令指向既有 PGDATA 与 pg_ctl`() {
        val module = PgsqlModule()
        assertTrue(module.startCommand().contains("/usr/bin/pg_ctl"))
        assertTrue(module.startCommand().contains(ContainerProvision.PGDATA))
        assertTrue(module.stopCommand().contains(ContainerProvision.PGDATA))
        assertFalse(module.startCommand().contains("initdb"))
    }

    @Test
    fun `健康检查按就绪信号判定而非进程存在`() {
        val module = PgsqlModule()
        assertTrue(module.healthCheck(true, "socket ready").healthy)
        assertFalse(module.healthCheck(false, "waiting").healthy)
    }

    @Test
    fun `备份回滚走本机 socket 与既有库名`() {
        val module = PgsqlModule()
        assertTrue(module.backupCommand().contains(ContainerProvision.DATABASE))
        assertTrue(module.backupCommand().contains(ContainerProvision.SOCKET_DIR))
        assertTrue(module.rollbackCommand().contains(ContainerProvision.DATABASE))
    }

    @Test
    fun `注册表汇总模块状态并保留隔离说明`() {
        val manager = ModuleManager(listOf(PgsqlModule()))
        val statuses = manager.statuses()
        assertEquals(1, statuses.size)
        assertEquals("postgresql", statuses.first().id)
        assertNotNull(manager.module("postgresql"))
        assertNull(manager.module("ocr"))
        assertTrue(manager.isolationNotice.contains("不是强安全沙箱"))
    }

    @Test
    fun `升级钩子保持数据路径不变且不触发初始化`() {
        val module = PgsqlModule()
        val hooks = module.upgradeHook()
        assertTrue(hooks.any { it.contains(ContainerProvision.PGDATA) })
        assertTrue(hooks.none { it.contains("initdb") })
    }
}
