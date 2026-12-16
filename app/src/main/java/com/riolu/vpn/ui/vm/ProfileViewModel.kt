package com.riolu.vpn.ui.vm

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.riolu.vpn.core.model.AiModel
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.core.model.FlowRecord
import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.core.model.UserSummary
import com.riolu.vpn.data.Repository
import com.riolu.vpn.net.LineProbe
import com.riolu.vpn.ui.fonts.FontCatalog
import com.riolu.vpn.ui.fonts.FontPack
import com.riolu.vpn.ui.fonts.FontPackState
import com.riolu.vpn.ui.fonts.FontStore
import com.riolu.vpn.vpn.AppDownloadProgress
import com.riolu.vpn.vpn.AppRelease
import com.riolu.vpn.vpn.AppRoutingMode
import com.riolu.vpn.vpn.KernelPackage
import com.riolu.vpn.vpn.KernelProgress
import com.riolu.vpn.vpn.KernelStage
import com.riolu.vpn.vpn.KernelStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Profile 组聚合状态：我的、内核、更新、关于、主题、账号、线路弹层与使用页共用的不可变快照。
 *
 * 状态流转约定：VM 只经 [Repository] facade 取数，
 * 不直接触 PortalClient/CoreApi；字体目录与安装状态是 app 级单例 StateFlow，
 * 与首页直接取 TunnelStateHolder.status 同理，直接参与合成而不引入额外包装。
 */
data class ProfileUiState(
    // 我的
    val user: UserSummary? = null,
    val kernelStatus: KernelStatus = KernelStatus.Missing,
    val lineName: String = "",
    val appUpdate: AppRelease? = null,
    val appReleases: List<AppRelease> = emptyList(),
    val routingMode: AppRoutingMode = AppRoutingMode.Global,
    val routingAllowed: Set<String> = emptySet(),
    val routingDenied: Set<String> = emptySet(),
    val fontPacks: List<FontPack> = emptyList(),
    // 内核
    val kernelProgress: KernelProgress? = null,
    val kernelStage: KernelStage = KernelStage.Connecting,
    val kernelDownloading: Boolean = false,
    val kernelPaused: Boolean = false,
    val kernelError: String? = null,
    val kernelInstalledTag: String? = null,
    val kernelChecking: Boolean = false,
    val kernelUpdate: KernelPackage? = null,
    val kernelUpdateNote: String? = null,
    val kernelNeedsRestart: Boolean = false,
    // 更新
    val appChecking: Boolean = false,
    val appCheckNote: String? = null,
    val appDownloading: Boolean = false,
    val appDownloadPaused: Boolean = false,
    val appDownloadProgress: AppDownloadProgress? = null,
    val appDownloadError: String? = null,
    val appApkPath: String? = null,
    // 关于 / 账号
    val nodes: List<NodeInfo> = emptyList(),
    // 线路
    val lineProbes: List<LineProbe> = emptyList(),
    val busy: Boolean = false,
    // 使用
    val flowRecords: List<FlowRecord> = emptyList(),
    // 主题
    val packStates: Map<String, FontPackState> = emptyMap(),
    val catalogHint: String? = null,
    // AI 供应商
    val aiProviders: List<AiProvider> = emptyList(),
    // 下载
    val downloadMirrorsEnabled: Boolean = true,
)

/** 分片中间态：combine 一次最多 5 路，30 路分 6 片，前 5 片再合成一个头片 */
private data class ProfileChunk1(
    val user: UserSummary?,
    val kernelStatus: KernelStatus,
    val lineName: String,
    val appUpdate: AppRelease?,
    val appReleases: List<AppRelease>,
)

private data class ProfileChunk2(
    val routingMode: AppRoutingMode,
    val routingAllowed: Set<String>,
    val routingDenied: Set<String>,
    val fontPacks: List<FontPack>,
    val kernelProgress: KernelProgress?,
)

private data class ProfileChunk3(
    val kernelStage: KernelStage,
    val kernelDownloading: Boolean,
    val kernelError: String?,
    val kernelInstalledTag: String?,
    val kernelChecking: Boolean,
)

private data class ProfileChunk4(
    val kernelUpdate: KernelPackage?,
    val kernelUpdateNote: String?,
    val kernelNeedsRestart: Boolean,
    val appChecking: Boolean,
    val appCheckNote: String?,
)

private data class ProfileChunk5(
    val appDownloading: Boolean,
    val appDownloadProgress: AppDownloadProgress?,
    val appDownloadError: String?,
    val appApkPath: String?,
    val nodes: List<NodeInfo>,
)

private data class ProfileChunk6(
    val lineProbes: List<LineProbe>,
    val busy: Boolean,
    val flowRecords: List<FlowRecord>,
    val packStates: Map<String, FontPackState>,
    val catalogHint: String?,
)

private data class ProfileHead(
    val c1: ProfileChunk1,
    val c2: ProfileChunk2,
    val c3: ProfileChunk3,
    val c4: ProfileChunk4,
    val c5: ProfileChunk5,
)

private data class ProfileChunk7(
    val kernelPaused: Boolean,
    val appDownloadPaused: Boolean,
    val downloadMirrorsEnabled: Boolean,
)

/**
 * Profile 组 ViewModel：把七屏共 30 处 collectAsState 聚合为单一 [ProfileUiState]。
 *
 * 状态源仍是 app 级 [Repository]，VM 在 Activity 重建时保留；各屏共用同一工厂，
 * 切子页与开关弹层不丢状态、不重复触发检查与探测。涉及 Context 与系统授权的
 * 安装跳转、主题状态切换沿用 HomeViewModel/NodesViewModel 模式留在 UI 层，
 * VM 承担其 repo 侧动作与回调编排。
 */
class ProfileViewModel(
    private val repo: Repository,
) : ViewModel() {

    val uiState: StateFlow<ProfileUiState> = combine(
        combine(
            combine(
                repo.user,
                repo.kernelStatus,
                repo.lineName,
                repo.appUpdate,
                repo.appReleases,
            ) { user, kernelStatus, lineName, appUpdate, appReleases ->
                ProfileChunk1(user, kernelStatus, lineName, appUpdate, appReleases)
            },
            combine(
                repo.routingMode,
                repo.routingAllowed,
                repo.routingDenied,
                FontCatalog.packs,
                repo.kernelProgress,
            ) { mode, allowed, denied, packs, progress ->
                ProfileChunk2(mode, allowed, denied, packs, progress)
            },
            combine(
                repo.kernelStage,
                repo.kernelDownloading,
                repo.kernelError,
                repo.kernelInstalledTag,
                repo.kernelChecking,
            ) { stage, downloading, error, installedTag, checking ->
                ProfileChunk3(stage, downloading, error, installedTag, checking)
            },
            combine(
                repo.kernelUpdate,
                repo.kernelUpdateNote,
                repo.kernelNeedsRestart,
                repo.appChecking,
                repo.appCheckNote,
            ) { update, note, needsRestart, checking, checkNote ->
                ProfileChunk4(update, note, needsRestart, checking, checkNote)
            },
            combine(
                repo.appDownloading,
                repo.appDownloadProgress,
                repo.appDownloadError,
                repo.appApkPath,
                repo.nodes,
            ) { downloading, progress, error, apkPath, nodes ->
                ProfileChunk5(downloading, progress, error, apkPath, nodes)
            },
        ) { c1, c2, c3, c4, c5 -> ProfileHead(c1, c2, c3, c4, c5) },
        combine(
            repo.lineProbes,
            repo.busy,
            repo.flowRecords,
            FontStore.states,
            FontCatalog.hint,
        ) { probes, busy, records, states, hint ->
            ProfileChunk6(probes, busy, records, states, hint)
        },
        combine(
            repo.kernelPaused,
            repo.appDownloadPaused,
            repo.downloadMirrorsEnabled,
        ) { kernelPaused, appDownloadPaused, mirrors ->
            ProfileChunk7(kernelPaused, appDownloadPaused, mirrors)
        },
        repo.aiProviders,
    ) { head, c6, c7, providers ->
        ProfileUiState(
            user = head.c1.user,
            kernelStatus = head.c1.kernelStatus,
            lineName = head.c1.lineName,
            appUpdate = head.c1.appUpdate,
            appReleases = head.c1.appReleases,
            routingMode = head.c2.routingMode,
            routingAllowed = head.c2.routingAllowed,
            routingDenied = head.c2.routingDenied,
            fontPacks = head.c2.fontPacks,
            kernelProgress = head.c2.kernelProgress,
            kernelStage = head.c3.kernelStage,
            kernelDownloading = head.c3.kernelDownloading,
            kernelPaused = c7.kernelPaused,
            kernelError = head.c3.kernelError,
            kernelInstalledTag = head.c3.kernelInstalledTag,
            kernelChecking = head.c3.kernelChecking,
            kernelUpdate = head.c4.kernelUpdate,
            kernelUpdateNote = head.c4.kernelUpdateNote,
            kernelNeedsRestart = head.c4.kernelNeedsRestart,
            appChecking = head.c4.appChecking,
            appCheckNote = head.c4.appCheckNote,
            appDownloading = head.c5.appDownloading,
            appDownloadPaused = c7.appDownloadPaused,
            appDownloadProgress = head.c5.appDownloadProgress,
            appDownloadError = head.c5.appDownloadError,
            appApkPath = head.c5.appApkPath,
            nodes = head.c5.nodes,
            lineProbes = c6.lineProbes,
            busy = c6.busy,
            flowRecords = c6.flowRecords,
            packStates = c6.packStates,
            catalogHint = c6.catalogHint,
            aiProviders = providers,
            downloadMirrorsEnabled = c7.downloadMirrorsEnabled,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ProfileUiState(),
    )

    // —— 账号 ——

    fun refreshUser() {
        viewModelScope.launch { repo.refreshUser() }
    }

    fun logout() = repo.logout()

    fun checkin(onResult: (String) -> Unit) {
        viewModelScope.launch { onResult(repo.checkin()) }
    }

    // —— 内核 ——

    fun refreshKernelStatus() = repo.refreshKernelStatus()

    fun downloadKernel() {
        viewModelScope.launch { repo.downloadKernel() }
    }

    fun updateKernel() {
        viewModelScope.launch { repo.updateKernel() }
    }

    fun checkKernelUpdate() {
        viewModelScope.launch { repo.checkKernelUpdate() }
    }

    fun pauseKernelDownload() = repo.pauseKernelDownload()

    fun resumeKernelDownload() = repo.resumeKernelDownload()

    fun cancelKernelDownload() = repo.cancelKernelDownload()

    fun restartApp() = repo.restartApp()

    // —— 应用更新 ——

    fun checkAppUpdate(quiet: Boolean = false) {
        viewModelScope.launch { repo.checkAppUpdate(quiet) }
    }

    fun downloadAppUpdate() {
        viewModelScope.launch { repo.downloadAppUpdate() }
    }

    fun pauseAppDownload() = repo.pauseAppDownload()

    fun resumeAppDownload() = repo.resumeAppDownload()

    fun cancelAppDownload() = repo.cancelAppDownload()

    fun installAppUpdate() = repo.installAppUpdate()

    fun postNotice(text: String) = repo.postNotice(text)

    fun setDownloadMirrors(enabled: Boolean) = repo.setDownloadMirrors(enabled)

    // —— 线路 ——

    fun refreshLineProbes(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            repo.refreshLineProbes()
            onDone()
        }
    }

    fun switchLine(target: String) {
        viewModelScope.launch { repo.switchLine(target) }
    }

    // —— 主题 / 字体 ——

    fun refreshFonts(context: Context) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            FontCatalog.loadCache(appContext)
            FontCatalog.refresh(appContext)
        }
    }

    fun installFont(context: Context, pack: FontPack) {
        viewModelScope.launch { FontStore.install(context.applicationContext, pack) }
    }

    fun removeFont(context: Context, pack: FontPack) {
        viewModelScope.launch { FontStore.remove(context.applicationContext, pack) }
    }

    /** 暂停字体包下载：保留已下载的部分，再点继续接着下 */
    fun pauseFont(pack: FontPack) = FontStore.pause(pack)

    /** 继续字体包下载 */
    fun resumeFont(pack: FontPack) = FontStore.resume(pack)

    // —— AI 供应商 ——

    fun saveAiProvider(provider: AiProvider): AiProvider = repo.saveAiProvider(provider)

    fun deleteAiProvider(id: String) = repo.deleteAiProvider(id)

    fun setAiProviderEnabled(id: String, enabled: Boolean) = repo.setAiProviderEnabled(id, enabled)

    fun setAiProviderModels(id: String, models: List<AiModel>, defaultModel: String) =
        repo.setAiProviderModels(id, models, defaultModel)

    companion object {
        /** 工厂注入 AppContainer.repository，不引入 DI 框架 */
        fun factory(repo: Repository): ViewModelProvider.Factory = viewModelFactory {
            initializer { ProfileViewModel(repo) }
        }
    }
}
