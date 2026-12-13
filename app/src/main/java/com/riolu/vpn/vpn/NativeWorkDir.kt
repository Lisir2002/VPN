package com.riolu.vpn.vpn

import com.riolu.vpn.log.RioluLogger

/**
 * 进程工作目录切换。
 *
 * 内核用相对路径读写配置与数据文件，而应用进程默认的工作目录是只读的根目录，
 * 必须先切到应用自己的目录，内核才能完成初始化。
 */
object NativeWorkDir {

    private const val TAG = "NativeWorkDir"

    private val available: Boolean = runCatching {
        System.loadLibrary("riolu_workdir")
        true
    }.getOrElse {
        RioluLogger.e(TAG, "工作目录组件加载失败", it)
        false
    }

    /** 切换成功返回 true */
    fun set(path: String): Boolean {
        if (!available) return false
        return runCatching { nativeSet(path) == 0 }.getOrDefault(false)
    }

    /**
     * 把内核写到标准输出与标准错误的诊断信息接到指定文件。
     * 已经在接出时返回 false，避免覆盖最初的备份。
     */
    fun redirect(path: String): Boolean {
        if (!available) return false
        return runCatching { nativeRedirect(path) }.getOrDefault(false)
    }

    /** 还原标准输出与标准错误 */
    fun restore() {
        if (!available) return
        runCatching { nativeRestore() }
    }

    /**
     * 探测文件描述符是否还有效、指向什么。
     * 只读符号链接，不读写描述符本身，不影响隧道数据。
     * 返回形如 anon_inode:[tun] 或 /dev/net/tun 的串；失效时以 error: 开头。
     */
    fun inspectFd(fd: Int): String {
        if (!available) return "unavailable"
        return runCatching { nativeInspectFd(fd) }.getOrElse { "error:${it.message}" }
    }

    @JvmStatic
    external fun nativeSet(path: String): Int

    @JvmStatic
    external fun nativeRedirect(path: String): Boolean

    @JvmStatic
    external fun nativeRestore()

    @JvmStatic
    external fun nativeInspectFd(fd: Int): String
}
