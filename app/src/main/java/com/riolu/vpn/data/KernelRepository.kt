package com.riolu.vpn.data

import android.content.Context
import android.content.Intent
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.vpn.CoreManager
import com.riolu.vpn.vpn.KernelManager
import com.riolu.vpn.vpn.KernelManifest
import com.riolu.vpn.vpn.KernelPackage
import com.riolu.vpn.vpn.KernelProgress
import com.riolu.vpn.vpn.KernelStage
import com.riolu.vpn.vpn.KernelStatus
import com.riolu.vpn.vpn.KernelUpdater
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 内核域仓储：安装 / 更新 / 状态 / 重启。
 *
 * 只调 KernelManager / KernelUpdater 静态入口，不碰门户会话，
 * 与其它域零引用，可独立拆出与回滚。
 */
class KernelRepository(
    private val context: Context,
) {

    val kernelStatus = MutableStateFlow(KernelStatus.Missing)
    val kernelProgress = MutableStateFlow<KernelProgress?>(null)
    val kernelStage = MutableStateFlow(KernelStage.Connecting)
    val kernelDownloading = MutableStateFlow(false)
    val kernelPaused = MutableStateFlow(false)
    val kernelError = MutableStateFlow<String?>(null)
    val kernelInstalledTag = MutableStateFlow<String?>(null)
    val kernelChecking = MutableStateFlow(false)
    val kernelUpdate = MutableStateFlow<KernelPackage?>(null)
    val kernelUpdateNote = MutableStateFlow<String?>(null)
    val kernelNeedsRestart = MutableStateFlow(false)

    init {
        refreshKernelStatus()
    }

    /** 只查文件存在与大小，不读文件内容，界面刷新不会卡顿 */
    fun refreshKernelStatus() {
        kernelStatus.value = KernelManager.quickStatus(context)
        kernelInstalledTag.value = KernelManager.installedTag(context)
        kernelError.value = null
    }

    /**
     * 下载并部署内核。点击后立即进入下载中状态，
     * 连接服务器、传输、解压校验各阶段的进度都推给界面。
     */
    suspend fun downloadKernel() = installKernel(KernelManifest.builtin, "开始下载内核")

    /** 部署指定版本的内核；更新前先停掉正在运行的内核 */
    suspend fun updateKernel() {
        val pkg = kernelUpdate.value ?: return
        kernelUpdate.value = null
        runCatching { CoreManager.stop() }
        installKernel(pkg, "开始更新内核到 ${pkg.tag}")
    }

    private suspend fun installKernel(pkg: KernelPackage, action: String) {
        if (kernelDownloading.value) return
        kernelDownloading.value = true
        kernelPaused.value = false
        kernelError.value = null
        kernelStage.value = KernelStage.Connecting
        kernelProgress.value = KernelProgress(0, pkg.gzipSize, 0)
        RioluLogger.i("Kernel", action)

        val result = KernelManager.install(
            context = context,
            pkg = pkg,
            onStage = { kernelStage.value = it },
            onProgress = { kernelProgress.value = it },
        )

        kernelDownloading.value = false
        kernelPaused.value = false
        kernelProgress.value = null
        refreshKernelStatus()
        result.onSuccess {
            kernelUpdateNote.value = "内核已更新到 ${pkg.tag}"
            // 已加载的内核文件无法在进程内替换，只有重启后才会真正用上新版本
            if (KernelManager.isLoaded()) kernelNeedsRestart.value = true
        }.onFailure { kernelError.value = it.message ?: "下载失败，请检查网络后重试" }
    }

    /** 向仓库查询最新内核版本，与本机版本比对 */
    suspend fun checkKernelUpdate() {
        if (kernelChecking.value || kernelDownloading.value) return
        kernelChecking.value = true
        kernelUpdateNote.value = null
        RioluLogger.i("Kernel", "检查内核更新")
        val result = KernelUpdater.latest()
        kernelChecking.value = false
        result.onSuccess { pkg ->
            val installed = KernelManager.installedTag(context)
                ?: if (KernelManager.status(context) == KernelStatus.Ready) {
                    // 早先部署的内核没有版本记录，校验通过就按内置版本认
                    KernelManifest.builtin.tag
                } else {
                    null
                }
            if (installed == pkg.tag) {
                kernelUpdate.value = null
                kernelUpdateNote.value = "内核已是最新版本"
            } else {
                kernelUpdate.value = pkg
                RioluLogger.i("Kernel", "发现新内核：${pkg.tag}，本机 $installed")
            }
        }.onFailure {
            kernelUpdateNote.value = "检查更新失败：${it.message ?: "无法连接仓库"}"
        }
    }

    fun dismissKernelNote() {
        kernelUpdateNote.value = null
    }

    /** 暂停：保留已下载的部分，界面换成「继续下载」 */
    fun pauseKernelDownload() {
        if (kernelDownloading.value && !kernelPaused.value) {
            KernelManager.pauseDownload()
            kernelPaused.value = true
        }
    }

    /** 继续：从断点接着下 */
    fun resumeKernelDownload() {
        if (kernelDownloading.value) {
            kernelPaused.value = false
            KernelManager.resumeDownload()
        }
    }

    fun cancelKernelDownload() {
        kernelPaused.value = false
        KernelManager.cancelDownload()
    }

    /** 重启应用进程，让新部署的内核生效 */
    fun restartApp() {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (intent == null) {
            kernelUpdateNote.value = "请手动关闭应用后重新打开"
            return
        }
        context.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }
}
