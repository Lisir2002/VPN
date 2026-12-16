package com.riolu.vpn.data

import com.riolu.vpn.core.agent.AgentTool
import com.riolu.vpn.core.agent.AgentTools
import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.core.model.AiModel
import com.riolu.vpn.core.model.AiTurn
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.core.model.AuthState
import com.riolu.vpn.core.model.FlowRecord
import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.core.model.Speed
import com.riolu.vpn.core.model.TestProgress
import com.riolu.vpn.core.model.UserSummary
import com.riolu.vpn.core.model.VpnStatus
import com.riolu.vpn.core.tunnel.TunnelStateHolder
import com.riolu.vpn.linux.LinuxEnv
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.AiChatClient
import com.riolu.vpn.net.AiChatEvent
import com.riolu.vpn.net.LineProbe
import com.riolu.vpn.vpn.AppDownloadProgress
import com.riolu.vpn.vpn.AppRelease
import com.riolu.vpn.vpn.AppRoutingMode
import com.riolu.vpn.vpn.CoreApi
import com.riolu.vpn.vpn.DownloadMirrors
import com.riolu.vpn.vpn.KernelPackage
import com.riolu.vpn.vpn.KernelProgress
import com.riolu.vpn.vpn.KernelStage
import com.riolu.vpn.vpn.KernelStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.WebSocket

/**
 * 领域仓储组合 facade：对外字段/方法签名与拆分前完全一致，UI 零改动。
 *
 * 内部只做三件事：域实例组合、字段/方法转发（同一 StateFlow 引用）、
 * 以及留在 facade 的 UI 反馈三态与流量观察。
 */
class Repository(
    /** 应用上下文：本地 Linux 环境、工具执行与下载偏好要用到 */
    private val appContext: android.content.Context,
    /** UI 反馈三态由容器持有并注入各域，facade 直接暴露同一引用 */
    val notice: MutableStateFlow<String?>,
    val lastError: MutableStateFlow<String?>,
    val busy: MutableStateFlow<Boolean>,
    private val account: AccountRepository,
    private val node: NodeRepository,
    private val kernel: KernelRepository,
    private val appUpdater: AppUpdateRepository,
    private val routing: RoutingRepository,
    private val conversation: ConversationRepository,
    private val aiProvider: AiProviderRepository,
    private val coreApi: CoreApi,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var trafficSocket: WebSocket? = null

    /** 本地 Linux 环境：模型的命令在这里跑 */
    val linuxEnv: LinuxEnv = LinuxEnv(appContext)

    /** 模型可以调用的工具清单 */
    val agentTools: List<AgentTool> = AgentTools.registry(AgentToolHost(linuxEnv))

    /** 公共下载镜像是否开启：关闭后所有下载只直连官方源 */
    private val _downloadMirrorsEnabled = MutableStateFlow(DownloadMirrors.enabled)
    val downloadMirrorsEnabled: StateFlow<Boolean> = _downloadMirrorsEnabled.asStateFlow()

    fun setDownloadMirrors(enabled: Boolean) {
        DownloadMirrors.setEnabled(appContext, enabled)
        _downloadMirrorsEnabled.value = enabled
    }

    // —— 流量观察（facade 持有：写 TunnelStateHolder 与 UI 三字段映射同源）——
    val speed = MutableStateFlow(Speed())
    val sessionTraffic = MutableStateFlow(0L)

    /** 本次连接的计时起点，0 表示当前没有连接 */
    val sessionStartedAt = MutableStateFlow(0L)

    init {
        scope.launch {
            TunnelStateHolder.status.collect { status ->
                RioluLogger.i("VpnService", "隧道状态变更：${status::class.simpleName}")
                if (status is VpnStatus.Connected) {
                    startTrafficWatch()
                    node.startAutoTest(status.node)
                } else {
                    stopTrafficWatch()
                    node.stopAutoTest()
                }
                // 隧道建立或断开都会消耗流量，顺手把套餐余量刷新一次
                if (account.auth.value is AuthState.LoggedIn) scope.launch {
                    account.refreshUser(quiet = true)
                }
            }
        }
    }

    // —— 账号域转发 ——
    val auth = account.auth
    val user = account.user
    val flowRecords = account.flowRecords
    val planRefreshing = account.planRefreshing
    val planUpdatedAt = account.planUpdatedAt
    val subscriptionUrl = account.subscriptionUrl
    val startupHint = account.startupHint
    val lineName = account.lineName
    val lineProbes = account.lineProbes

    suspend fun bootstrap() = account.bootstrap()
    suspend fun login(email: String, password: String, remember: Boolean): String? =
        account.login(email, password, remember)

    suspend fun refreshAll() = account.refreshAll()
    suspend fun refreshUser(quiet: Boolean = false): RefreshOutcome = account.refreshUser(quiet)
    suspend fun refreshFlow(): Boolean = account.refreshFlow()
    suspend fun syncAccountAndSubscription(): Boolean = account.syncAccountAndSubscription()
    suspend fun checkin(): String = account.checkin()
    suspend fun refreshLineProbes() = account.refreshLineProbes()
    suspend fun switchLine(target: String) = account.switchLine(target)
    fun savedEmail(): String? = account.savedEmail()
    fun enterGuest() = account.enterGuest()

    fun logout() {
        stopTrafficWatch()
        account.logout()
    }

    // —— 节点域转发 ——
    val nodes = node.nodes
    val delays = node.delays
    val timeouts = node.timeouts
    val measuringNames = node.measuringNames
    val testProgress = node.testProgress
    val selected = node.selected
    val favorites = node.favorites
    val testing = node.testing
    val subscribedAt = node.subscribedAt

    suspend fun refreshNodes(): Boolean = node.refreshNodes()
    suspend fun ensureSubscriptionConfig(): Boolean = node.ensureSubscriptionConfig()
    suspend fun updateSubscription(): Boolean = node.updateSubscription()
    fun refreshSubscribedAt() = node.refreshSubscribedAt()
    suspend fun measure(name: String) = node.measure(name)
    suspend fun measureAll() = node.measureAll()
    suspend fun selectNode(name: String) = node.selectNode(name)
    suspend fun pickBestNode(): String? = node.pickBestNode()
    fun markSelected(name: String) = node.markSelected(name)
    fun toggleFavorite(name: String) = node.toggleFavorite(name)

    // —— 内核域转发 ——
    val kernelStatus = kernel.kernelStatus
    val kernelProgress = kernel.kernelProgress
    val kernelStage = kernel.kernelStage
    val kernelDownloading = kernel.kernelDownloading
    val kernelPaused = kernel.kernelPaused
    val kernelError = kernel.kernelError
    val kernelInstalledTag = kernel.kernelInstalledTag
    val kernelChecking = kernel.kernelChecking
    val kernelUpdate = kernel.kernelUpdate
    val kernelUpdateNote = kernel.kernelUpdateNote
    val kernelNeedsRestart = kernel.kernelNeedsRestart

    fun refreshKernelStatus() = kernel.refreshKernelStatus()
    suspend fun downloadKernel() = kernel.downloadKernel()
    suspend fun updateKernel() = kernel.updateKernel()
    suspend fun checkKernelUpdate() = kernel.checkKernelUpdate()
    fun dismissKernelNote() = kernel.dismissKernelNote()
    fun pauseKernelDownload() = kernel.pauseKernelDownload()
    fun resumeKernelDownload() = kernel.resumeKernelDownload()
    fun cancelKernelDownload() = kernel.cancelKernelDownload()
    fun restartApp() = kernel.restartApp()

    // —— 应用更新域转发 ——
    val appReleases = appUpdater.appReleases
    val appUpdate = appUpdater.appUpdate
    val appChecking = appUpdater.appChecking
    val appCheckNote = appUpdater.appCheckNote
    val appDownloading = appUpdater.appDownloading
    val appDownloadPaused = appUpdater.appDownloadPaused
    val appDownloadProgress = appUpdater.appDownloadProgress
    val appDownloadError = appUpdater.appDownloadError
    val appApkPath = appUpdater.appApkPath

    suspend fun checkAppUpdate(quiet: Boolean = false) = appUpdater.checkAppUpdate(quiet)
    fun scheduleSilentUpdateCheck() = appUpdater.scheduleSilentUpdateCheck()
    suspend fun downloadAppUpdate() = appUpdater.downloadAppUpdate()
    fun pauseAppDownload() = appUpdater.pauseAppDownload()
    fun resumeAppDownload() = appUpdater.resumeAppDownload()
    fun cancelAppDownload() = appUpdater.cancelAppDownload()
    fun installAppUpdate() = appUpdater.installAppUpdate()

    // —— 分流域转发 ——
    val routingMode = routing.routingMode
    val routingAllowed = routing.routingAllowed
    val routingDenied = routing.routingDenied

    fun saveRouting(mode: AppRoutingMode, allowed: Set<String>, denied: Set<String>) =
        routing.saveRouting(mode, allowed, denied)

    fun routingSummary(): String = routing.routingSummary()

    // —— 对话列表域转发 ——
    val conversations = conversation.conversations

    fun createConversation(title: String? = null): AgentConversation =
        conversation.create(title)

    fun renameConversation(id: String, title: String) = conversation.rename(id, title)
    fun toggleConversationPin(id: String) = conversation.togglePin(id)
    fun deleteConversation(id: String) = conversation.delete(id)
    fun reorderConversations(orderedIds: List<String>) = conversation.reorder(orderedIds)
    fun isBuiltInConversation(id: String): Boolean = conversation.isBuiltIn(id)

    fun conversationMessages(id: String): List<ChatMessage> = conversation.messages(id)
    fun saveConversationMessages(id: String, messages: List<ChatMessage>) =
        conversation.saveMessages(id, messages)

    fun clearConversationMessages(id: String) = conversation.clearMessages(id)

    fun conversationContextSummary(id: String) = conversation.contextSummary(id)
    fun saveConversationContextSummary(id: String, summary: com.riolu.vpn.core.model.ConversationContextSummary) =
        conversation.saveContextSummary(id, summary)
    fun clearConversationContextSummary(id: String) = conversation.clearContextSummary(id)

    // —— AI 供应商域转发 ——
    val aiProviders = aiProvider.providers

    fun saveAiProvider(provider: AiProvider): AiProvider = aiProvider.save(provider)
    fun deleteAiProvider(id: String) = aiProvider.delete(id)
    fun setAiProviderEnabled(id: String, enabled: Boolean) = aiProvider.setEnabled(id, enabled)

    fun setAiProviderModels(id: String, models: List<AiModel>, defaultModel: String) =
        aiProvider.setModels(id, models, defaultModel)

    /** 按指定供应商与模型发流式对话请求，返回思考与正文的增量事件流 */
    fun streamAiChat(
        provider: AiProvider,
        model: String,
        history: List<ChatMessage>,
    ): Flow<AiChatEvent> = AiChatClient.stream(provider, model, history)

    /** 带工具的一轮对话请求：模型可以请求工具，调用结果按协议回填 */
    fun streamAiChat(
        provider: AiProvider,
        model: String,
        turn: AiTurn,
    ): Flow<AiChatEvent> = AiChatClient.stream(provider, model, turn)

    // —— UI 反馈 ——
    fun postNotice(text: String) {
        notice.value = text
    }

    fun clearNotice() {
        notice.value = null
    }

    private fun startTrafficWatch() {
        trafficSocket?.cancel()
        TunnelStateHolder.beginSession()
        sessionTraffic.value = 0L
        sessionStartedAt.value = System.currentTimeMillis()
        trafficSocket = coreApi.traffic { up, down ->
            TunnelStateHolder.accumulate(up, down)
            speed.value = Speed(up, down)
            sessionTraffic.value = sessionTraffic.value + up + down
        }
    }

    private fun stopTrafficWatch() {
        trafficSocket?.cancel()
        trafficSocket = null
        TunnelStateHolder.endSession()
        speed.value = Speed()
        sessionStartedAt.value = 0L
    }
}
