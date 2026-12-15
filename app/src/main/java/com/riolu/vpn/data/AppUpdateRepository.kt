package com.riolu.vpn.data

import android.content.Context
import com.riolu.vpn.BuildConfig
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.vpn.AppDownloadProgress
import com.riolu.vpn.vpn.AppDownloader
import com.riolu.vpn.vpn.AppRelease
import com.riolu.vpn.vpn.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * 应用更新域仓储：版本检查 / 下载 / 安装。
 *
 * 只调 AppUpdater / AppDownloader 静态入口，不碰门户会话；
 * 下载成功等 UI 反馈经共享 notice 上报，不自建提示通道。
 */
class AppUpdateRepository(
    private val context: Context,
    private val notice: MutableStateFlow<String?>,
) {

    /** 发布页上的全部版本，软件更新页按这里展示更新日志 */
    val appReleases = MutableStateFlow<List<AppRelease>>(emptyList())

    /** 比当前版本新的那个版本；为空表示已是最新 */
    val appUpdate = MutableStateFlow<AppRelease?>(null)

    val appChecking = MutableStateFlow(false)
    val appCheckNote = MutableStateFlow<String?>(null)
    val appDownloading = MutableStateFlow(false)
    val appDownloadPaused = MutableStateFlow(false)
    val appDownloadProgress = MutableStateFlow<AppDownloadProgress?>(null)
    val appDownloadError = MutableStateFlow<String?>(null)

    /** 已下载好、等待系统安装的文件路径 */
    val appApkPath = MutableStateFlow<String?>(null)

    /** 启动时只静默检查一次，避免每次回到前台都请求发布页 */
    private var silentChecked = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * 检查应用版本。
     *
     * quiet 用于启动时的静默检查：只更新状态，不写提示，避免打断；
     * 手动检查才把「已是最新」或失败原因显示出来。
     */
    suspend fun checkAppUpdate(quiet: Boolean = false) {
        if (appChecking.value || appDownloading.value) return
        appChecking.value = true
        if (!quiet) appCheckNote.value = null
        val result = AppUpdater.releases()
        appChecking.value = false
        result.onSuccess { list ->
            appReleases.value = list
            val newer = AppUpdater.findNewer(list, BuildConfig.VERSION_NAME)
            appUpdate.value = newer
            if (newer == null) {
                if (!quiet) appCheckNote.value = "已是最新版本"
            } else {
                RioluLogger.i("Updater", "发现新版本：${newer.version}")
            }
        }.onFailure { error ->
            if (!quiet) appCheckNote.value = error.message ?: "检查更新失败"
            RioluLogger.w("Updater", "检查更新失败：${error.message}")
        }
    }

    /** 登录进主界面后静默检查一次，每个进程只做一次 */
    fun scheduleSilentUpdateCheck() {
        if (silentChecked) return
        silentChecked = true
        scope.launch { checkAppUpdate(quiet = true) }
    }

    /** 下载新版安装包，进度推给更新页 */
    suspend fun downloadAppUpdate() {
        val release = appUpdate.value ?: return
        if (appDownloading.value) return
        appDownloading.value = true
        appDownloadPaused.value = false
        appDownloadError.value = null
        appApkPath.value = null
        RioluLogger.i("Updater", "开始下载新版安装包：${release.version}")
        val result = AppDownloader.download(context, release) { appDownloadProgress.value = it }
        appDownloading.value = false
        appDownloadPaused.value = false
        appDownloadProgress.value = null
        result.onSuccess { file ->
            appApkPath.value = file.absolutePath
            RioluLogger.i("Updater", "安装包下载完成：${file.length()} 字节")
            notice.value = "安装包已下载，点「安装」继续"
        }.onFailure { error ->
            RioluLogger.w("Updater", "安装包下载失败：${error.message}")
            appDownloadError.value = error.message ?: "下载失败，请稍后重试"
        }
    }

    /** 暂停：保留已下载的部分，界面换成「继续下载」 */
    fun pauseAppDownload() {
        if (appDownloading.value && !appDownloadPaused.value) {
            AppDownloader.pause()
            appDownloadPaused.value = true
        }
    }

    /** 继续：从断点接着下 */
    fun resumeAppDownload() {
        if (appDownloading.value) {
            appDownloadPaused.value = false
            AppDownloader.resume()
        }
    }

    fun cancelAppDownload() {
        appDownloadPaused.value = false
        AppDownloader.cancel()
    }

    /** 把下载好的安装包交给系统安装器 */
    fun installAppUpdate() {
        val path = appApkPath.value ?: return
        RioluLogger.i("Updater", "交给系统安装器：$path")
        AppDownloader.install(context, File(path)).onFailure { error ->
            RioluLogger.w("Updater", "无法启动安装：${error.message}")
            appDownloadError.value = "无法启动安装：${error.message}"
        }
    }
}
