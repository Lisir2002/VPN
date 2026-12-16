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
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 应用更新域仓储：版本检查 / 下载 / 安装。
 *
 * 只调 AppUpdater / AppDownloader 静态入口，不碰门户会话；
 * 下载成功等 UI 反馈经共享 notice 上报，不自建提示通道。
 * 下载好但还没装的安装包保留在缓存目录里，下次检查到同一版本时重新核对摘要后就地恢复，
 * 不用重新下载；已经装好的安装包在启动与下次检查时清掉。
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

    init {
        // 装完新版再启动时，旧安装包已经没用了，先把上一版留下的清掉，不留占地方的垃圾；
        // 上次下好但没装的安装包还在本地，先恢复成「已下载」，离线也能直接安装
        scope.launch(Dispatchers.IO) {
            runCatching { AppDownloader.cleanupInstalled(context, BuildConfig.VERSION_NAME) }
            restorePending()
        }
    }

    /** 找回上次下好还没安装的安装包；状态里已经有检查结果时不覆盖 */
    private suspend fun restorePending() {
        if (appUpdate.value != null || appApkPath.value != null) return
        val pending = withContext(Dispatchers.IO) {
            AppDownloader.pendingRelease(context, BuildConfig.VERSION_NAME)
        } ?: return
        if (appUpdate.value != null || appApkPath.value != null) return
        appUpdate.value = pending
        appApkPath.value = AppDownloader.apkFile(context, pending).absolutePath
        RioluLogger.i("Updater", "找回上次已下载的安装包：${pending.version}")
    }

    /**
     * 检查应用版本。
     *
     * quiet 用于启动时的静默检查：只更新状态，不写提示，避免打断；
     * 手动检查才把「已是最新」或失败原因显示出来。
     * 检查完顺手整理缓存：已装好的安装包删掉，当前版本若上次已经下好就恢复成「已下载」。
     */
    suspend fun checkAppUpdate(quiet: Boolean = false) {
        if (appChecking.value || appDownloading.value) return
        appChecking.value = true
        if (!quiet) appCheckNote.value = null
        val result = AppUpdater.releases()
        appChecking.value = false
        val list = result.getOrNull()
        if (list == null) {
            val error = result.exceptionOrNull()
            if (!quiet) appCheckNote.value = error?.message ?: "检查更新失败"
            RioluLogger.w("Updater", "检查更新失败：${error?.message}")
            // 连不上发布页时也把上次下好的安装包找回来，别让离线状态挡住安装
            restorePending()
            return
        }
        appReleases.value = list
        val newer = AppUpdater.findNewer(list, BuildConfig.VERSION_NAME)
        appUpdate.value = newer
        // 摘要校验要读整个安装包，文件操作放后台线程
        val pending = withContext(Dispatchers.IO) {
            AppDownloader.cleanup(context, newer?.version)
            if (newer == null) {
                null
            } else {
                val file = AppDownloader.downloadedApk(context, newer)
                if (file != null) AppDownloader.remember(context, newer)
                file?.absolutePath
            }
        }
        appApkPath.value = pending
        if (newer == null) {
            if (!quiet) appCheckNote.value = "已是最新版本"
        } else {
            appDownloadError.value = null
            RioluLogger.i(
                "Updater",
                "发现新版本：${newer.version}，本地安装包：${if (pending != null) "已就绪" else "需要下载"}",
            )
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
        val file = result.getOrNull()
        if (file != null) {
            appApkPath.value = file.absolutePath
            RioluLogger.i("Updater", "安装包下载完成：${file.length()} 字节")
            notice.value = "安装包已下载，点「安装」继续"
            // 新版本下好了，旧版本的安装包与残留片段顺手删掉
            withContext(Dispatchers.IO) { AppDownloader.cleanup(context, release.version) }
        } else {
            val error = result.exceptionOrNull()
            RioluLogger.w("Updater", "安装包下载失败：${error?.message}")
            appDownloadError.value = error?.message ?: "下载失败，请稍后重试"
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
        val path = appApkPath.value
        if (path == null || !File(path).isFile) {
            appApkPath.value = null
            appDownloadError.value = "安装包已不存在，请重新下载"
            return
        }
        RioluLogger.i("Updater", "交给系统安装器：$path")
        AppDownloader.install(context, File(path)).onFailure { error ->
            RioluLogger.w("Updater", "无法启动安装：${error.message}")
            appDownloadError.value = "无法启动安装：${error.message}"
        }
    }
}
