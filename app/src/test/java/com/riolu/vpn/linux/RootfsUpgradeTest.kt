package com.riolu.vpn.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RootfsUpgradeTest {

    private fun tempDir(name: String): File =
        Files.createTempDirectory("riolu-rootfs-$name").toFile()

    private fun File.write(relative: String, content: String) {
        val file = File(this, relative)
        file.parentFile?.mkdirs()
        file.writeText(content)
    }

    @Test
    fun 升级前完整复制并校验记忆数据() {
        val base = tempDir("copy")
        try {
            val old = File(base, "old")
            val staging = File(base, "staging")
            old.write("var/lib/riolu/pgdata/PG_VERSION", "19\n")
            old.write("var/lib/riolu/pgdata/base/1/1259", "catalog-data")
            old.write("var/lib/riolu/.provisioned", "4\n")
            old.write("var/lib/riolu/logs/init.log", "done")
            staging.write("var/lib/riolu/.keep", "new-rootfs")

            val stats = RootfsUpgrade.preserveData(old, staging)
            assertEquals(4, stats.files)
            assertEquals("19", File(staging, "var/lib/riolu/pgdata/PG_VERSION").readText().trim())
            assertEquals(
                "catalog-data",
                File(staging, "var/lib/riolu/pgdata/base/1/1259").readText(),
            )
            assertEquals("4", File(staging, "var/lib/riolu/.provisioned").readText().trim())
            assertEquals("new-rootfs", File(staging, "var/lib/riolu/.keep").readText())
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun 备份后内容变化可被校验发现() {
        val base = tempDir("verify")
        try {
            val old = File(base, "old")
            val staging = File(base, "staging")
            old.write("var/lib/riolu/pgdata/PG_VERSION", "19\n")
            old.write("var/lib/riolu/pgdata/data.bin", "original")
            RootfsUpgrade.preserveData(old, staging)

            File(staging, "var/lib/riolu/pgdata/data.bin").writeText("modified")
            val error = assertThrows(RootfsUpgrade.UpgradeException::class.java) {
                RootfsUpgrade.verifyCopy(
                    File(old, RootfsUpgrade.DATA_DIR),
                    File(staging, RootfsUpgrade.DATA_DIR),
                )
            }
            assertTrue(error.message.orEmpty().contains("内容不一致"))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun 缺少文件可被校验发现() {
        val base = tempDir("missing")
        try {
            val old = File(base, "old")
            val staging = File(base, "staging")
            old.write("var/lib/riolu/pgdata/PG_VERSION", "19\n")
            old.write("var/lib/riolu/pgdata/data.bin", "original")
            RootfsUpgrade.preserveData(old, staging)

            File(staging, "var/lib/riolu/pgdata/data.bin").delete()
            val error = assertThrows(RootfsUpgrade.UpgradeException::class.java) {
                RootfsUpgrade.verifyCopy(
                    File(old, RootfsUpgrade.DATA_DIR),
                    File(staging, RootfsUpgrade.DATA_DIR),
                )
            }
            assertTrue(error.message.orEmpty().contains("缺少"))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun 数据目录为空时无需备份文件() {
        val base = tempDir("empty")
        try {
            val old = File(base, "old").apply { mkdirs() }
            val staging = File(base, "staging").apply { mkdirs() }
            val stats = RootfsUpgrade.preserveData(old, staging)
            assertEquals(0, stats.files)
            assertFalse(staging.exists() && File(staging, RootfsUpgrade.DATA_DIR).exists())
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun 主版本不一致时取消升级并保留原数据() {
        val base = tempDir("pgver")
        try {
            val old = File(base, "old")
            old.write("var/lib/riolu/pgdata/PG_VERSION", "17\n")
            val message = RootfsUpgrade.pgVersionError(old, 19)
            assertTrue(message.orEmpty().contains("PostgreSQL 17"))
            assertTrue(message.orEmpty().contains("内置 PostgreSQL 19"))
            assertNull(RootfsUpgrade.pgVersionError(old, 17))
            assertNull(RootfsUpgrade.pgVersionError(File(base, "fresh"), 19))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun 预置状态同时校验表结构与环境版本() {
        val base = tempDir("marker")
        try {
            val rootfs = File(base, "rootfs")
            rootfs.write("var/lib/riolu/.provisioned", "4\n")
            assertFalse(ContainerProvision.isProvisioned(rootfs, "1.0.0"))
            rootfs.write("var/lib/riolu/.runtime", "1.0.0\n")
            assertTrue(ContainerProvision.isProvisioned(rootfs, "1.0.0"))
            assertFalse(ContainerProvision.isProvisioned(rootfs, "1.0.1"))
            rootfs.write("var/lib/riolu/.provisioned", "3\n")
            assertFalse(ContainerProvision.isProvisioned(rootfs, "1.0.0"))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun 宿主rootfs补齐运行时用户条目且幂等() {
        val base = tempDir("user")
        try {
            val rootfs = File(base, "rootfs")
            val uid = 10447
            assertTrue(ContainerProvision.ensureContainerUser(rootfs, uid))
            assertTrue(ContainerProvision.hasContainerUser(rootfs, uid))
            val passwd = File(rootfs, "etc/passwd")
            val group = File(rootfs, "etc/group")
            assertEquals(1, passwd.readLines().count { it.startsWith("riolu:x:$uid:") })
            assertEquals(1, group.readLines().count { it.startsWith("riolu:x:$uid:") })

            assertTrue(ContainerProvision.ensureContainerUser(rootfs, uid))
            assertEquals(1, passwd.readLines().count { it.startsWith("riolu:x:$uid:") })
            assertEquals(1, group.readLines().count { it.startsWith("riolu:x:$uid:") })
            assertTrue(File(rootfs, "var/lib/riolu/pgdata").isDirectory)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun 容器准备脚本补齐用户归属与目录权限() {
        val uid = 10447
        val setup = ContainerProvision.userSetupScript(uid)
        assertTrue(setup.contains("grep -q \":x:$uid:\" /etc/passwd"))
        assertTrue(setup.contains("grep -q \":x:$uid:\" /etc/group"))
        assertTrue(setup.contains("chown -R $uid:$uid /var/lib/riolu"))
        assertTrue(setup.contains("chmod 700 \"/var/lib/riolu/pgdata\""))

        val packageScript = ContainerProvision.packageScript(uid)
        assertTrue(packageScript.contains(setup))
        assertTrue(packageScript.contains("postgresql19"))
    }

    @Test
    fun 数据库初始化使用不依赖系统共享内存的配置() {
        val script = ContainerProvision.databaseInitScript("1.0.0")
        assertTrue(script.contains("-c shared_memory_type=mmap"))
        assertTrue(script.contains("-c dynamic_shared_memory_type=mmap"))
        assertTrue(script.contains("shared_memory_type = mmap"))
        assertTrue(script.contains("dynamic_shared_memory_type = mmap"))
        assertTrue(script.contains("postgres.real"))
        assertTrue(script.contains("exec /usr/libexec/postgresql/postgres.real \"\$FIRST\" -c shared_memory_type=mmap -c dynamic_shared_memory_type=mmap \"\$@\""))
        assertTrue(script.contains("LD_PRELOAD=\"/usr/lib/libriolu_shm.so"))
        assertTrue(ContainerProvision.queryScript("SELECT 1").contains("LD_PRELOAD=\"/usr/lib/libriolu_shm.so"))
    }

    @Test
    fun 共享内存兼容库复制到容器库目录() {
        val base = tempDir("shim")
        try {
            val rootfs = File(base, "rootfs")
            val source = File(base, "libriolu_shm.so")
            source.writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))

            assertTrue(ContainerProvision.installShim(rootfs, source))
            val target = File(rootfs, "usr/lib/libriolu_shm.so")
            assertTrue(target.isFile)
            assertEquals(source.readBytes().toList(), target.readBytes().toList())
            assertTrue(target.canRead())
            assertTrue(target.canExecute())

            assertFalse(ContainerProvision.installShim(rootfs, File(base, "missing.so")))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun 内置组件缺失时给出具体文件() {
        val base = tempDir("components")
        try {
            val rootfs = File(base, "rootfs")
            val missing = ContainerProvision.missingBundledComponents(rootfs)
            assertTrue(missing.contains("/usr/libexec/postgresql/postgres"))
            assertTrue(missing.contains("/usr/share/postgresql19/extension/vector.control"))
            assertFalse(ContainerProvision.hasPostgresRuntime(rootfs))

            listOf(
                "usr/libexec/postgresql/postgres",
                "usr/libexec/postgresql/initdb",
                "usr/libexec/postgresql/pg_ctl",
                "usr/libexec/postgresql/psql",
                "usr/lib/postgresql19/vector.so",
                "usr/share/postgresql19/extension/vector.control",
            ).forEach { path -> rootfs.write(path, "stub") }
            assertTrue(ContainerProvision.missingBundledComponents(rootfs).isEmpty())
            assertTrue(ContainerProvision.hasPostgresRuntime(rootfs))
        } finally {
            base.deleteRecursively()
        }
    }
}