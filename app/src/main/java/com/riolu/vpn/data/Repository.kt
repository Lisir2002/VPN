package com.riolu.vpn.data

import android.net.Uri
import com.riolu.vpn.core.agent.AgentTool
import com.riolu.vpn.core.agent.AgentTools
import com.riolu.vpn.core.agent.AttachmentRecord
import com.riolu.vpn.core.agent.CodeModeRegistry
import com.riolu.vpn.core.agent.CodeModeTools
import com.riolu.vpn.core.agent.MemoryAudit
import com.riolu.vpn.core.agent.MemoryDraft
import com.riolu.vpn.core.agent.MemoryRecord
import com.riolu.vpn.core.agent.MemoryRefinement
import com.riolu.vpn.core.agent.ScratchWorkspace
import com.riolu.vpn.core.agent.ShadowRef
import com.riolu.vpn.core.agent.ToolOutcome
import com.riolu.vpn.core.agent.prompt.AgentPrompt
import com.riolu.vpn.core.agent.prompt.AgentPromptBuilder
import com.riolu.vpn.core.agent.prompt.AgentPromptContext
import com.riolu.vpn.core.agent.prompt.AgentPromptFiles
import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.core.model.AiModel
import com.riolu.vpn.core.model.AiTurn
import com.riolu.vpn.core.model.ChatAttachment
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.finalReplyText
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.agent.multimodal.EncodedMedia
import com.riolu.vpn.core.agent.multimodal.HistoryMediaPlan
import com.riolu.vpn.core.agent.multimodal.ImageBudget
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.core.model.AuthState
import com.riolu.vpn.core.model.FlowRecord
import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.core.model.ProjectWorkspace
import com.riolu.vpn.core.model.Speed
import com.riolu.vpn.core.model.TestProgress
import com.riolu.vpn.core.model.UserSummary
import com.riolu.vpn.core.model.VpnStatus
import com.riolu.vpn.core.tunnel.TunnelStateHolder
import com.riolu.vpn.linux.LinuxEnv
import com.riolu.vpn.linux.WorkspaceContext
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.WebSocket
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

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
    private val workspace: WorkspaceRepository,
    private val aiProvider: AiProviderRepository,
    private val coreApi: CoreApi,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var trafficSocket: WebSocket? = null

    /** 本地 Linux 环境：模型的命令在这里跑 */
    val linuxEnv: LinuxEnv = LinuxEnv(appContext)

    init {
        linuxEnv.setActiveWorkspace(workspace.activeWorkspaceId.value)
    }

    // —— 项目工作区域转发 ——
    val workspaces = workspace.workspaces
    val activeWorkspaceId = workspace.activeWorkspaceId

    fun selectWorkspace(id: String): Boolean {
        if (!workspace.select(id)) return false
        linuxEnv.setActiveWorkspace(id)
        conversation.onWorkspaceChanged()
        return true
    }

    fun createWorkspace(name: String): ProjectWorkspace {
        val created = workspace.create(name)
        linuxEnv.setActiveWorkspace(created.id)
        conversation.onWorkspaceChanged()
        return created
    }

    fun renameWorkspace(id: String, name: String): Boolean = workspace.rename(id, name)

    fun deleteWorkspace(id: String): Boolean {
        if (!workspace.delete(id)) return false
        conversation.deleteByWorkspace(id)
        val active = workspace.activeWorkspaceId.value
        linuxEnv.setActiveWorkspace(active)
        conversation.onWorkspaceChanged()
        val root = linuxEnv.workDir(id)
        val projectDir = if (root.name == "root") root.parentFile else null
        scope.launch(Dispatchers.IO) {
            runCatching { projectDir?.deleteRecursively() }
            runCatching { toolHost.purgeWorkspaceMemories(id) }
        }
        return true
    }

    /** 搜索服务的本机配置，设置页与聊天页共用 */
    val searchProviders = SearchProviderStore(appContext)

    /** Agent 用户自定义指令的本机存储，作为动态上下文注入系统提示词 */
    val agentPromptStore = AgentPromptStore(appContext)
    val agentCustomInstructions: StateFlow<String> = agentPromptStore.instructions

    private val agentPromptBuilder = AgentPromptBuilder()

    /** 供后续模块运行时追加提示词区块，key 为模块名，空内容表示移除 */
    private val promptExtensionBlocks = ConcurrentHashMap<String, String>()

    /** 工具宿主：工具调用与后台记忆审计共用同一个实例，数据库访问统一串行 */
    private val toolHost = AgentToolHost(
        linuxEnv,
        appContext,
        shadowRefs = { conversationId ->
            conversation.messages(conversationId).flatMap { message ->
                message.attachments.map { ShadowRef(message.id, it) }
            }
        },
    )

    /** 最近一次外部分享进入收件箱的附件，供聊天界面观察并展示附件卡片 */
    val lastIncomingAttachment = MutableStateFlow<AttachmentRecord?>(null)

    /** 进程内保留的源文件 Uri；进程结束或跨进程后授权可能失效，不再用于重试 */
    private val retainedAttachmentUris = mutableMapOf<String, Uri>()

    /**
     * 把外部分享或选择器给出的文件 Uri 接收进指定会话私有收件箱。
     * 会话与工作区标识由调用方显式传入，缺少会话标识时不落 default 目录。
     */
    suspend fun ingestAttachment(
        uri: Uri,
        originalName: String,
        messageId: String,
        workspaceId: String,
        conversationId: String,
    ): AttachmentRecord? {
        val record = toolHost.ingestAttachment(uri, originalName, messageId, workspaceId, conversationId)
        if (record != null) {
            retainedAttachmentUris[record.id] = uri
            lastIncomingAttachment.value = record
        }
        return record
    }

    /**
     * 系统分享进入且没有打开具体会话时的接收入口：归入当前工作区最近活跃会话；
     * 没有普通会话时新建一条，避免附件落进无归属的 default 目录。
     */
    suspend fun attachInboundAttachment(uri: Uri, originalName: String): AttachmentRecord? {
        val target = resolveInboundConversation() ?: run {
            RioluLogger.w("Repository", "分享附件缺少可归属的会话，已拒绝落盘：$originalName")
            return null
        }
        return ingestAttachment(uri, originalName, "", target.workspaceId, target.id)
    }

    /** 进程内是否仍保留该附件的源 Uri，供失败卡片判断能否重试 */
    fun isAttachmentUriRetained(id: String): Boolean = retainedAttachmentUris.containsKey(id)

    /** 凭保留的源 Uri 重新接收并识别失败附件；沿用原记录所属会话与工作区，Uri 失效时返回空 */
    suspend fun retryAttachment(record: AttachmentRecord): AttachmentRecord? {
        val uri = retainedAttachmentUris[record.id] ?: return null
        return ingestAttachment(
            uri = uri,
            originalName = record.originalName,
            messageId = record.messageId,
            workspaceId = record.workspaceId,
            conversationId = record.conversationId,
        )
    }

    /** 把收件箱附件复制到当前工作区；覆盖与可执行内容确认走既有导入链路 */
    suspend fun importAttachmentToWorkspace(id: String, targetPath: String): ToolOutcome =
        toolHost.attachmentImport(id, targetPath)

    /** 按图片预算解析历史消息：保留最近轮次的原图，更早的图片退化为引用占位；编码结果不持久化 */
    suspend fun resolveMediaPlan(history: List<ChatMessage>): HistoryMediaPlan {
        val conv = currentCoroutineContext()[WorkspaceContext]?.taskId.orEmpty()
        toolHost.bindTurnRefs(
            conv,
            history.flatMap { message -> message.attachments.map { ShadowRef(message.id, it) } },
        )
        val refs = history.flatMap { it.attachments }.distinctBy { it.id }
        val records = mutableListOf<AttachmentRecord>()
        val missing = mutableListOf<String>()
        refs.forEach { ref ->
            val record = toolHost.recordFor(ref.id)
            if (record != null) records += record else missing += ref.id
        }
        val encoded = toolHost.encodeImages(records).associateBy { it.id }
        val sessionId = currentCoroutineContext()[WorkspaceContext]?.taskId?.ifBlank { "-" } ?: "-"
        if (missing.isNotEmpty()) {
            RioluLogger.d(
                "MediaPlan",
                "附件记录未在当前会话收件箱命中：会话 $sessionId，未命中 ${missing.size} 条（${missing.joinToString(",")}）",
            )
        }
        if (encoded.isNotEmpty()) {
            val summary = encoded.values.joinToString(";") { media ->
                "${media.id}/${media.mimeType}/${media.width}x${media.height}/${media.base64.length}b"
            }
            RioluLogger.d("MediaPlan", "本轮编码图片 ${encoded.size} 条：$summary")
        }
        return ImageBudget.plan(history) { encoded[it.id] }
    }

    /** 系统分享归属会话：当前工作区最近活跃的普通对话；缺失时新建一条 */
    private fun resolveInboundConversation(): AgentConversation? {
        conversations.value.filterNot { it.builtIn || conversation.isBuiltIn(it.id) }
            .firstOrNull()?.let { return it }
        return runCatching<AgentConversation> { createConversation(null) }.getOrNull()
    }

    /** 本轮随请求发送的已编码图片；消息库只存引用，编码结果不写入存储 */
    suspend fun resolveTurnMedia(history: List<ChatMessage>): List<EncodedMedia> =
        resolveMediaPlan(history).keptByMessage.values.flatten()

    /** 把收件箱记录映射成随消息持久化的附件引用 */
    fun chatAttachmentOf(record: AttachmentRecord): ChatAttachment = ChatAttachment(
        id = record.id,
        originalName = record.originalName,
        mainType = record.mainType,
        mime = record.mime,
        size = record.size,
        status = record.status,
    )

    /** 关闭输入栏上方的最近附件提示，不删除收件箱内已落盘的文件 */
    fun dismissIncomingAttachment() {
        retainedAttachmentUris.remove(lastIncomingAttachment.value?.id)
        lastIncomingAttachment.value = null
    }

    /** 内部全部能力工具：仅供 Code Mode 沙箱 Broker 与提示词能力判断使用，不直接暴露给模型 */
    val capabilityTools: List<AgentTool> = AgentTools.registry(toolHost)

    /** Code Mode 统一注册表：检索、说明与脚本内调用的唯一来源 */
    val codeModeRegistry: CodeModeRegistry = CodeModeRegistry(capabilityTools)

    /** 模型可见的工具清单：只有 Code Mode 元工具，不保留任何直连工具 */
    val agentTools: List<AgentTool> = CodeModeTools.registry(codeModeRegistry)

    /** 提示词按能力名判断是否输出对应规则，而不是按模型可见的元工具判断 */
    val agentCapabilityNames: Set<String> = capabilityTools.map { it.spec.name }.toSet()

    /** 串行执行每轮记忆审计，保证多轮快速发送时写入顺序稳定 */
    private val memoryAuditMutex = Mutex()

    /** 最近一次自动记忆审计用的供应商与模型，对话删除时复用做提升审计；没有配置时退回本地规则 */
    @Volatile
    private var lastMemoryAuditProvider: AiProvider? = null

    @Volatile
    private var lastMemoryAuditModel: String = ""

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
    suspend fun ensureSubscriptionConfig() = node.ensureSubscriptionConfig()
    suspend fun updateSubscription() = node.updateSubscription()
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
    fun deleteConversation(id: String) {
        if (conversation.isBuiltIn(id)) return
        val workspaceId = conversation.workspaceIdOf(id)
        val recentContext = runCatching {
            conversation.messages(id).takeLast(6).joinToString("\n") { message ->
                val role = if (message.role == ChatRole.User) "用户" else "助手"
                "$role：" + message.finalReplyText().replace('\n', ' ').take(300)
            }
        }.getOrDefault("")
        conversation.delete(id)
        val workDir = linuxEnv.workDir(workspaceId)
        scope.launch(Dispatchers.IO) {
            // 先提炼对话级记忆，再清理该对话自己的对话级条目；工作区级与全局级不受影响
            runCatching { refineAndPurgeConversationMemories(id, workspaceId, recentContext) }
            runCatching { ScratchWorkspace.clearTask(workDir, id) }
        }
    }
    fun reorderConversations(orderedIds: List<String>) = conversation.reorder(orderedIds)
    fun isBuiltInConversation(id: String): Boolean = conversation.isBuiltIn(id)
    fun conversationWorkspaceId(id: String): String =
        if (conversation.isBuiltIn(id)) com.riolu.vpn.core.model.WorkspaceDefaults.DEFAULT_ID
        else conversation.workspaceIdOf(id)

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

    fun setAgentCustomInstructions(text: String) {
        agentPromptStore.save(text)
        RioluLogger.i("AgentPrompt", "已更新用户自定义指令，长度 " + agentPromptStore.current().length + " 字")
    }

    /**
     * 注册或移除扩展模块的提示词区块。
     *
     * 后续技能、子代理、MCP 等模块在启用时写入运行上下文，关闭时传 null 或空串移除。
     */
    fun setPromptExtensionBlock(id: String, content: String?) {
        val key = id.trim()
        if (key.isEmpty()) return
        if (content.isNullOrBlank()) {
            promptExtensionBlocks.remove(key)
        } else {
            promptExtensionBlocks[key] = content.trim()
        }
    }

    /**
     * 组装本轮对话的系统提示词。
     *
     * 固定规则来自内置贡献者；动态上下文读取容器里的工作区规则与任务清单，
     * 并按用户本轮消息做一次有时限的长期记忆预检索；任何容器读取失败都静默跳过，
     * 不阻塞正常对话。
     */
    suspend fun buildAgentPrompt(
        model: String,
        userText: String,
        workspaceId: String = activeWorkspaceId.value,
        taskId: String = "",
    ): AgentPrompt = withContext(Dispatchers.IO) {
        val toolNames = agentCapabilityNames
        val ready = linuxEnv.isReady()
        val workDir = linuxEnv.workDir(workspaceId)
        // 工作区规则与任务清单直接读容器工作目录文件，不启动 proot，避免拖慢首包
        val workspaceRules = if (ready) {
            runCatching { AgentPromptFiles.readWorkspaceRules(workDir) }.getOrDefault("")
        } else {
            ""
        }
        val todoSummary = if (ready && toolNames.contains("todo")) {
            runCatching { AgentPromptFiles.readTodoSummary(workDir) }.getOrDefault("")
        } else {
            ""
        }
        val scratchTask = taskId.trim()
        val scratchPath = if (scratchTask.isNotEmpty()) {
            ScratchWorkspace.containerPath(scratchTask)
        } else {
            ScratchWorkspace.containerPath("default")
        }
        val scratchMemory = if (scratchTask.isNotEmpty()) {
            runCatching {
                ScratchWorkspace.ensureTask(workDir, scratchTask)
                ScratchWorkspace.readSummary(workDir, scratchTask)
            }.getOrDefault("")
        } else {
            ""
        }
        val query = userText.trim()
        val memories = if (query.isNotEmpty() && toolNames.any { it == "memory_search" }) {
            withTimeoutOrNull(1200L) {
                withContext(WorkspaceContext(workspaceId, taskId.ifBlank { "default" })) {
                    runCatching { recallMemoriesForPrompt(query) }.getOrDefault(emptyList())
                }
            } ?: emptyList()
        } else {
            emptyList()
        }
        val context = AgentPromptContext(
            nowMillis = System.currentTimeMillis(),
            timeZone = TimeZone.getDefault(),
            model = model,
            workspacePath = "/root",
            workspaceName = workspace.nameOf(workspaceId),
            conversationPath = com.riolu.vpn.core.agent.ConversationFiles.containerDir(taskId.ifBlank { "default" }),
            toolNames = toolNames,
            userInstructions = agentPromptStore.current(),
            workspaceInstructions = workspaceRules,
            todoSummary = todoSummary,
            scratchPath = scratchPath,
            scratchMemory = scratchMemory,
            memories = memories,
            extraBlocks = promptExtensionBlocks.toMap(),
        )
        agentPromptBuilder.build(context)
    }

    /** 读取当前任务临时记忆摘要，供工具轮次之间实时同步到系统提示词 */
    suspend fun scratchPromptSummary(workspaceId: String, taskId: String): String = withContext(Dispatchers.IO) {
        if (taskId.isBlank()) return@withContext ""
        val workDir = linuxEnv.workDir(workspaceId)
        runCatching {
            ScratchWorkspace.ensureTask(workDir, taskId)
            ScratchWorkspace.readSummary(workDir, taskId)
        }.getOrDefault("")
    }

    private suspend fun recallMemoriesForPrompt(query: String): List<String> {
        // 只在记忆库已经初始化时做预检索，不在发消息路径里触发耗时的首次安装
        if (!linuxEnv.isReady() || !linuxEnv.isProvisioned()) return emptyList()
        val outcome = toolHost.memoryTool("search", "", query.take(500), -1L, 8, "", 0.0)
        if (outcome.isError) return emptyList()
        return outcome.output.lines().mapNotNull { line ->
            val text = line.trim()
            if (!text.startsWith("•")) return@mapNotNull null
            val prefix = text.substringAfter("[", "").substringBefore("]", "")
            val scopeLabel = prefix.substringBefore(" ·").trim()
            val score = Regex("综合\\s+([0-9.]+)").find(prefix)?.groupValues?.get(1).orEmpty()
            val content = text.substringAfter("] ", "").trim().take(260)
            if (content.isEmpty()) return@mapNotNull null
            val shortScope = if (scopeLabel.startsWith("全局")) "全局背景" else scopeLabel
            if (score.isNotEmpty()) "【$shortScope·$score】$content" else "【$shortScope】$content"
        }.take(8)
    }

    /**
     * 每轮对话完成后，后台让模型审计本轮内容并自动写入高价值记忆。
     *
     * 使用同一个供应商与模型单独发一次审计请求，不阻塞界面回复；
     * 失败只写日志，不影响正常聊天，也不会向对话里插入工具卡片。
     */
    fun scheduleMemoryAudit(
        provider: AiProvider,
        model: String,
        userText: String,
        assistantText: String,
        recentContext: String = "",
        workspaceId: String = activeWorkspaceId.value,
        conversationId: String = "",
    ) {
        if (userText.isBlank() && assistantText.isBlank()) return
        lastMemoryAuditProvider = provider
        lastMemoryAuditModel = model
        scope.launch(Dispatchers.IO) {
            withContext(WorkspaceContext(workspaceId, conversationId.ifBlank { "default" })) {
                memoryAuditMutex.withLock {
                    runMemoryAudit(provider, model, userText, assistantText, recentContext)
                }
            }
        }
    }

    /**
     * 对话删除前的记忆提炼：先把对话级记忆提升为工作区级（自动写入）或全局级（进入待审批队列），
     * 再清除该对话的对话级条目。模型审计不可用时按本地规则提升稳定内容。
     */
    private suspend fun refineAndPurgeConversationMemories(
        conversationId: String,
        workspaceId: String,
        recentContext: String,
    ) {
        withContext(WorkspaceContext(workspaceId, conversationId)) {
            runCatching {
                val records = toolHost.conversationMemoriesForRefinement(conversationId, workspaceId)
                if (records.isNotEmpty()) {
                    val drafts = refineConversationMemories(records, conversationId, recentContext)
                    if (drafts.isNotEmpty()) {
                        val outcome = toolHost.memoryStoreBatch(drafts)
                        if (outcome.isError) {
                            RioluLogger.w("MemoryAudit", "对话结束记忆提升失败：" + outcome.output.take(200))
                        } else {
                            RioluLogger.i("MemoryAudit", "对话结束记忆提升：" + outcome.output)
                        }
                    }
                }
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                RioluLogger.w("MemoryAudit", "对话结束记忆提炼异常：" + (error.message?.take(200) ?: "未知原因"))
            }
            runCatching { toolHost.purgeConversationMemories(conversationId, workspaceId) }
        }
    }

    private suspend fun refineConversationMemories(
        records: List<MemoryRecord>,
        conversationId: String,
        recentContext: String,
    ): List<MemoryDraft> {
        val provider = lastMemoryAuditProvider
        val model = lastMemoryAuditModel
        if (provider != null && model.isNotBlank()) {
            val prompt = MemoryAudit.buildRefinementPrompt(records, recentContext)
            val turn = AiTurn(
                history = listOf(
                    ChatMessage(
                        id = "__memory_refine__",
                        role = ChatRole.User,
                        createdAt = System.currentTimeMillis(),
                        text = prompt,
                    ),
                ),
            )
            val reply = StringBuilder()
            var failure: String? = null
            try {
                streamAiChat(provider, model, turn).collect { event ->
                    when (event) {
                        is AiChatEvent.Text -> reply.append(event.delta)
                        is AiChatEvent.Error -> failure = event.message
                        else -> Unit
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Throwable) {
                failure = error.message ?: "记忆提炼请求异常"
            }
            if (failure == null) {
                val drafts = MemoryAudit.parseRefinementResponse(reply.toString(), conversationId)
                if (drafts.isNotEmpty()) return drafts
            } else {
                RioluLogger.w("MemoryAudit", "对话结束提炼请求失败，改用本地规则：" + failure.take(200))
            }
        }
        return MemoryRefinement.refine(records, conversationId)
    }

    private suspend fun runMemoryAudit(
        provider: AiProvider,
        model: String,
        userText: String,
        assistantText: String,
        recentContext: String,
    ) {
        if (!linuxEnv.isReady()) {
            RioluLogger.i("MemoryAudit", "跳过自动记忆审计：本地 Linux 环境尚未安装")
            return
        }
        val prompt = MemoryAudit.buildPrompt(recentContext, userText, assistantText)
        val turn = AiTurn(
            history = listOf(
                ChatMessage(
                    id = "__memory_audit__",
                    role = ChatRole.User,
                    createdAt = System.currentTimeMillis(),
                    text = prompt,
                ),
            ),
        )
        val reply = StringBuilder()
        var failure: String? = null
        try {
            streamAiChat(provider, model, turn).collect { event ->
                when (event) {
                    is AiChatEvent.Text -> reply.append(event.delta)
                    is AiChatEvent.Error -> failure = event.message
                    else -> Unit
                }
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Throwable) {
            failure = error.message ?: "记忆审计请求异常"
        }
        if (failure != null) {
            RioluLogger.w("MemoryAudit", "记忆审计请求失败：" + failure.take(200))
            return
        }
        val drafts = MemoryAudit.parseResponse(reply.toString())
        if (drafts.isEmpty()) {
            RioluLogger.i("MemoryAudit", "本轮没有高价值记忆，跳过写入")
            return
        }
        val outcome = toolHost.memoryStoreBatch(drafts)
        if (outcome.isError) {
            RioluLogger.w("MemoryAudit", "自动记忆写入失败：" + outcome.output.take(300))
        } else {
            RioluLogger.i("MemoryAudit", outcome.output + "（本轮审计出 ${drafts.size} 条）")
        }
    }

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
