package com.riolu.vpn.linux

import android.content.Context
import com.riolu.vpn.core.model.WorkspaceDefaults
import java.io.File

/**
 * 隔离进程里真正跑命令的地方。
 *
 * 用 proot 把宿主当成 Linux 用户态：proot 自己躺在可执行的原生库目录里，
 * 真正被执行的 rootfs 程序交给 loader 装载，绕开 Android 的 W^X 限制。
 */
internal class LinuxEnvHost(private val context: Context, private val store: LinuxEnvStore) {

    /** proot 的可执行位置与 loader 的位置都在原生库目录里 */
    private val nativeDir: String get() = context.applicationInfo.nativeLibraryDir

    /**
     * 组出 proot 的命令行与环境。
     *
     * [command] 是要在 rootfs 里执行的程序与参数。
     * 宿主工作目录与临时目录分别绑到 guest 的 /root 与 /tmp：
     * 终端里写的文件模型也能读到，guest 里也有可写的家目录与临时目录。
     * 只绑运行必需的 /dev；[bindProc] 为真时再绑 /proc（隔离进程里给 ps 等命令用），
     * 不再挂宿主 /sys，降级到宿主进程时也不暴露宿主 /proc。
     */
    fun buildCommand(
        command: List<String>,
        bindProc: Boolean = true,
        fakeRoot: Boolean = true,
        workspaceId: String = WorkspaceDefaults.DEFAULT_ID,
    ): Pair<List<String>, Map<String, String>> {
        val proot = File(nativeDir, "libproot.so").absolutePath
        val workDir = store.workspaceRoot(workspaceId).absolutePath
        val tmpDir = store.workspaceTmp(workspaceId).absolutePath
        val argv = buildList {
            add(proot)
            add("--rootfs=" + store.rootfsDir.absolutePath)
            add("--bind=/dev")
            if (bindProc) add("--bind=/proc")
            add("--bind=" + workDir + ":/root")
            add("--bind=" + tmpDir + ":/tmp")
            // 容器内 wget / apk 等命令需要 DNS 配置，按当前网络写入后绑定进 rootfs
            val resolv = store.resolvConfFile
            if (resolv.isFile) add("--bind=" + resolv.absolutePath + ":/etc/resolv.conf")
            // 以 root 身份进入，用户态里权限判断才正常；记忆库进程要以普通用户身份跑 PostgreSQL
            if (fakeRoot) add("-0")
            add("-w")
            add("/root")
            addAll(command)
        }
        val env = mapOf(
            // loader 决定 guest 程序怎么被装载起来
            "PROOT_LOADER" to File(nativeDir, "libproot-loader.so").absolutePath,
            // 原生库只从安装包的可执行原生库目录加载，不把数据目录放进搜索路径
            "LD_LIBRARY_PATH" to nativeDir,
            "PROOT_TMP_DIR" to tmpDir,
            // 关掉 proot 的 seccomp 加速：Android 的进程过滤与它叠加时容易起不来，慢一点但稳
            "PROOT_NO_SECCOMP" to "1",
            "HOME" to "/root",
            "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "TERM" to "xterm-256color",
            "LANG" to "C.UTF-8",
        )
        return argv to env
    }
}
