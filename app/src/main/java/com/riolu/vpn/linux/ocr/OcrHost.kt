package com.riolu.vpn.linux.ocr

import java.io.File

/**
 * OCR 适配器需要的最小宿主能力。
 *
 * 真实实现由 LinuxEnv 提供：把图片复制到容器可读的共享临时目录，在隔离环境里执行
 * OCR 运行时并取回 stdout；单测用假宿主替换，不依赖 Android 框架或真实容器。
 */
interface OcrHost {

    /** rootfs 是否已经安装 */
    fun isRootfsInstalled(): Boolean

    /** 宿主侧 rootfs 目录，用来核对 /var/lib/riolu/ocr 下的模块文件 */
    fun rootfsDir(): File

    /** 宿主侧目录，对应容器里的 /tmp；调用前确保目录已准备好 */
    suspend fun sharedTmpDir(): File

    /** 在容器内执行一条命令并返回输出与退出码 */
    suspend fun execute(command: String, timeoutMs: Long): OcrRunResult
}

/** 一次容器命令的执行结果；输出超过会话上限时 truncated 为 true */
data class OcrRunResult(
    val output: String,
    val exitCode: Int,
    val truncated: Boolean = false,
)
