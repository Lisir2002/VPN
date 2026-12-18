package com.riolu.vpn.core.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * Agent 工具链不得把容器产物写入公共存储：导出工具不进入注册表与元信息，
 * 路径校验拒绝离开工作区 /root 的写法。
 */
class ExportBoundaryTest {

    private fun fakeHost(): ToolHost = Proxy.newProxyInstance(
        ToolHost::class.java.classLoader,
        arrayOf(ToolHost::class.java),
    ) { proxy, method, _ ->
        when (method.name) {
            "toString" -> "FakeHost"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> false
            else -> ToolOutcome("ok")
        }
    } as ToolHost

    @Test
    fun 导出工具不在工具注册表与元信息中() {
        val host = fakeHost()
        val tools = AgentTools.registry(host)
        assertFalse(
            "能力工具注册表不应再包含 export_file",
            tools.any { it.spec.name == "export_file" },
        )
        val registry = CodeModeRegistry(tools)
        assertNull("CodeMode 注册表查不到 export_file", registry.tool("export_file"))
        assertNull("CodeMode 元信息查不到 export_file", registry.meta("export_file"))
        assertFalse(
            "METADATA 键不应再包含 export_file",
            CodeModeRegistry.METADATA.containsKey("export_file"),
        )
        assertFalse(
            "export_file 不应被标记为状态变更工具",
            CodeModePolicy.isStateChange("export_file"),
        )
    }

    @Test
    fun 工作区路径拒绝上级逃逸与区外绝对路径() {
        val rejected = listOf(
            "../../etc/passwd",
            "/etc/passwd",
            "/root/../../etc/passwd",
            "..",
            "/storage/emulated/0/Downloads/a.bin",
            "/data/local/tmp/a.bin",
        )
        rejected.forEach { raw ->
            assertNull("写入路径应被拒绝：$raw", ContainerFiles.resolveWorkPath(raw))
        }
        // 读取策略允许读取沙箱内的系统绝对路径；相对路径逃逸同样不允许离开 /root
        listOf("../../etc/passwd", "..").forEach { raw ->
            assertNull("读取路径应拒绝相对逃逸：$raw", ContainerFiles.resolveReadPath(raw))
        }
        val accepted = listOf("a.txt", "sub/dir/a.txt", "/root/a.txt", "/root/sub/a.txt")
        accepted.forEach { raw ->
            assertTrue("工作区路径应被接受：$raw", ContainerFiles.resolveWorkPath(raw) != null)
            assertTrue("读取路径应被接受：$raw", ContainerFiles.resolveReadPath(raw) != null)
        }
    }
}
