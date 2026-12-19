package com.riolu.vpn.ui.vm

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.riolu.vpn.core.agent.AgentTool
import com.riolu.vpn.core.agent.AttachmentActionPolicy
import com.riolu.vpn.core.agent.AskQuestion
import com.riolu.vpn.core.agent.AskUser
import com.riolu.vpn.core.agent.CodeModePolicy
import com.riolu.vpn.core.agent.CodeModeSandbox
import com.riolu.vpn.core.agent.CodeModeTools
import com.riolu.vpn.core.agent.CodeExecutionState
import com.riolu.vpn.core.agent.CodeEvidencePack
import com.riolu.vpn.core.agent.CodeProgressTracker
import com.riolu.vpn.core.agent.CodeProgressReason
import com.riolu.vpn.core.agent.CodeStageLedger
import com.riolu.vpn.core.agent.CodeStageEntry
import com.riolu.vpn.core.agent.CodeStageRecord
import com.riolu.vpn.core.agent.CodeStageStore
import com.riolu.vpn.core.agent.CodeSuspendDecision
import com.riolu.vpn.core.agent.ContextCompressionEngine
import com.riolu.vpn.core.agent.ContextCompressionPlan
import com.riolu.vpn.core.agent.ToolOutcome
import com.riolu.vpn.core.agent.ToolProgressReporter
import com.riolu.vpn.core.agent.normalizeLegacyCancellationMessage
import com.riolu.vpn.core.agent.prompt.AgentPromptBuilder
import com.riolu.vpn.core.agent.prompt.AgentPromptContext
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.core.model.AiToolCall
import com.riolu.vpn.core.model.AiToolResult
import com.riolu.vpn.core.model.AiToolRound
import com.riolu.vpn.core.model.AiTurn
import com.riolu.vpn.core.model.ChatApproval
import com.riolu.vpn.core.model.ChatBlock
import com.riolu.vpn.core.model.ChatAttachment
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatOp
import com.riolu.vpn.core.model.ChatOpKind
import com.riolu.vpn.core.model.ChatOpState
import com.riolu.vpn.core.model.ChatReply
import com.riolu.vpn.core.model.ChatReplyKind
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.model.ChatThinking
import com.riolu.vpn.core.model.ConversationContextSummary
import com.riolu.vpn.core.model.activeAiChat
import com.riolu.vpn.core.model.finalReplyText
import com.riolu.vpn.data.Repository
import com.riolu.vpn.linux.WorkspaceContext
import com.riolu.vpn.core.agent.ScratchWorkspace
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.AiChatEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 聊天页状态：消息列表、是否正在生成、最近一次错误 */
data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val generating: Boolean = false,
    val error: String? = null,
    /** 模型正在等用户回答的一组问题；为 null 时不显示提问弹窗 */
    val pendingQuestion: List<AskQuestion>? = null,
    /** 停滞/长任务挂起的证据包；为 null 时不显示挂起决策弹窗 */
    val pendingSuspend: CodeEvidencePack? = null,
)

/** 一次回答里同类工具调用的计数，用于拦截原地打转的重复调用 */
private data class CallHistory(
    val calls: Int = 0,
    val successes: Int = 0,
    val failures: Int = 0,
)

/**
 * 在 IO 线程等待用户对工具调用的确认。
 *
 * 用户在界面点确认时，CompletableDeferred.complete 会立刻恢复等待方；
 * 若等待方仍在主线程上下文里，恢复后紧接着的界面刷新与工具准备都会直接占用主线程，
 * 点击回调要等这些工作结束才返回，确认按钮就会出现明显延迟。把等待放到 IO 线程后，
 * 点击回调只需把结果投递出去就能马上返回。
 */
internal suspend fun awaitApprovalOffMain(deferred: CompletableDeferred<Boolean>): Boolean =
    withContext(Dispatchers.IO) { deferred.await() }

/**
 * 在 IO 线程执行工具本体。
 *
 * 容器会话的打开、Binder 调用、文件读写与软件包安装都是阻塞操作，
 * 放在主线程执行会卡住界面；进度回调仍通过主线程刷新界面。
 */
internal suspend fun <T> runToolOffMain(block: suspend () -> T): T =
    withContext(Dispatchers.IO) { block() }

/**
 * Code Mode 脚本回调回到宿主的桥接执行入口。
 *
 * Rhino 在求值线程上同步调用 bridge 回调；回调是普通函数类型，闭包不携带外层协程上下文，
 * 新起的 runBlocking 不会自动继承外层会话/工作区标识。这里把当前会话与工作区上下文作为
 * 不可变上下文对象显式注入，内部工具据此读取正确的会话收件箱，而不是回落默认收件箱。
 */
internal fun <T> runInBoundContext(
    context: WorkspaceContext,
    dispatcher: CoroutineDispatcher,
    block: suspend CoroutineScope.() -> T,
): T = runBlocking(context) {
    withContext(dispatcher) { block() }
}

/** 一次回答内的进度记录，用来识别更换路径或命令后仍然原地打转的调用 */
internal class LoopState {
    private val writtenPaths = mutableMapOf<String, String>()
    private val writeSamples = mutableListOf<Pair<String, String>>()
    private var probeCount = 0

    fun check(call: AiToolCall, args: JSONObject): String? {
        when (call.name) {
            "write_file" -> {
                if (args.optBoolean("append", false)) return null
                val path = normalizePath(args.optString("path"))
                val content = args.optString("content")
                if (path.isEmpty() || content.isBlank()) return null
                if (path in writtenPaths) {
                    return "循环保护：文件 $path 已在本轮成功写入，不会重复覆盖。请直接进行下一步（启动服务、验证访问或回复用户）；" +
                        "需要局部修改请用 edit_file，不要重新生成整份文件。"
                }
                if (content.length >= 150) {
                    val current = bigrams(content)
                    writeSamples.forEach { (prevPath, prevContent) ->
                        val prev = bigrams(prevContent)
                        if (prev.isNotEmpty() && current.isNotEmpty()) {
                            val common = current.count { it in prev }
                            val similarity = common.toDouble() / (current.size + prev.size - common).coerceAtLeast(1)
                            if (similarity >= 0.45) {
                                return "循环保护：本次写入内容与已写入的 $prevPath 高度相似（重复度约 " +
                                    ((similarity * 100).toInt()) + "%），已保留原文件，不会重复生成。请基于已有文件继续下一步，" +
                                    "例如启动服务并验证，不要再次写入相似页面。"
                            }
                        }
                    }
                }
            }

            "shell" -> {
                val command = args.optString("command").trim()
                if (isEnvironmentProbe(command)) {
                    if (probeCount >= 2) {
                        return "循环保护：环境探测命令已经执行过多次，结果不会变化。精简容器默认没有 python3、node、git、httpd；" +
                            "缺少的命令直接用 apk_tool 安装，已安装的工具直接用 job 启动服务，不要继续探测。"
                    }
                }
            }
        }
        return null
    }

    fun record(call: AiToolCall, args: JSONObject) {
        when (call.name) {
            "write_file" -> {
                if (args.optBoolean("append", false)) return
                val path = normalizePath(args.optString("path"))
                val content = args.optString("content")
                if (path.isEmpty() || content.isBlank()) return
                writtenPaths[path] = content
                if (content.length >= 150) {
                    writeSamples += path to content
                    if (writeSamples.size > 12) writeSamples.removeAt(0)
                }
            }

            "shell" -> {
                val command = args.optString("command").trim()
                if (isEnvironmentProbe(command)) probeCount++
            }
        }
    }

    private fun normalizePath(raw: String): String {
        var path = raw.trim().replace('\\', '/')
        while (path.startsWith("./")) path = path.removePrefix("./")
        if (path.startsWith("/root/")) path = path.removePrefix("/root/")
        path = path.trimStart('/')
        return path.replace(Regex("/+"), "/")
    }

    private fun isEnvironmentProbe(command: String): Boolean {
        if (command.isEmpty()) return false
        return Regex("^(which|type|command\\s+-v|ls\\s+/|find\\s+/)\\b").containsMatchIn(command) ||
            command.contains(" 2>/dev/null; which ") ||
            command.contains("; which ") ||
            command.contains(" && which ")
    }

    private fun bigrams(text: String): Set<String> {
        val clean = text.lowercase().replace(Regex("\\s+"), " ")
        if (clean.length < 2) return emptySet()
        val result = HashSet<String>(clean.length)
        for (i in 0 until clean.length - 1) result += clean.substring(i, i + 2)
        return result
    }
}

/** 把本轮已完成的工具操作压成简短进度块，附在系统提示词末尾，防止模型重复已完成步骤 */
internal fun buildProgressSummary(rounds: List<AiToolRound>): String {
    if (rounds.isEmpty()) return ""
    val lines = mutableListOf<String>()
    rounds.takeLast(8).forEach { round ->
        val results = round.results.associateBy { it.callId }
        round.calls.forEach { call ->
            val result = results[call.id]
            val args = runCatching { JSONObject(call.arguments.ifBlank { "{}" }) }.getOrNull()
            val detail = when (call.name) {
                "write_file", "edit_file", "read_file" -> args?.optString("path").orEmpty()
                "shell" -> args?.optString("command").orEmpty().replace(Regex("\\s+"), " ").take(80)
                CodeModeTools.EXECUTE -> args?.optString("label").orEmpty().ifBlank {
                    args?.optString("code").orEmpty().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
                }.replace(Regex("\\s+"), " ").take(80)
                else -> args?.toString().orEmpty().take(60)
            }
            val status = when {
                result == null -> "未返回"
                result.isError -> "失败"
                else -> "成功"
            }
            lines += "- " + call.name + "（" + status + "）" + if (detail.isNotBlank()) "：" + detail else ""
        }
    }
    if (lines.isEmpty()) return ""
    return "\n\n## 本轮执行进度（系统同步）\n" +
        "以下操作已经执行过，不要再次调用相同工具重复这些步骤：\n" +
        lines.joinToString("\n") + "\n" +
        "请基于以上结果直接继续下一步；文件已经写好时请启动服务、验证结果或回复用户，不要重新创建相似文件。"
}

/** 把 JSON 对象字符串列表编码成 JSON 数组，保留对象结构而不是字符串数组 */
internal fun encodeRawJsonArray(items: List<String>): String {
    if (items.isEmpty()) return ""
    return JSONArray().apply {
        items.forEach { raw ->
            runCatching { JSONObject(raw) }.getOrNull()?.let { put(it) }
        }
    }.toString()
}

/**
 * 计算一轮自动压缩结果。
 *
 * 进行中的工具轮次保留为结构化 rounds，不折叠丢失 tool_calls、tool 结果与
 * reasoning_content；只在超过阈值时把更早的轮次折入摘要，并始终保留最近两轮结构化往返。
 */
internal fun resolveContextCompression(
    history: List<ChatMessage>,
    rounds: List<AiToolRound>,
    existing: ConversationContextSummary?,
    onPlan: (ContextCompressionPlan) -> Unit = {},
): Pair<List<ChatMessage>, List<AiToolRound>> {
    if (rounds.isNotEmpty()) {
        val olderRounds = rounds.dropLast(2)
        if (olderRounds.isNotEmpty()) {
            val olderHistory = history + ContextCompressionEngine.flattenToolRounds(olderRounds)
            ContextCompressionEngine.plan(olderHistory, existing)?.let { plan ->
                onPlan(plan)
                return plan.history to rounds.takeLast(2)
            }
        }
        ContextCompressionEngine.plan(history, existing)?.let { plan ->
            onPlan(plan)
            return plan.history to rounds.toList()
        }
        return ContextCompressionEngine.applySummary(history, existing) to rounds.toList()
    }
    ContextCompressionEngine.plan(history, existing)?.let { plan ->
        onPlan(plan)
        return plan.history to emptyList()
    }
    return ContextCompressionEngine.applySummary(history, existing) to emptyList()
}

/**
 * 聊天页 ViewModel。
 *
 * 一轮回答可能变成多轮：模型请求工具就执行工具，把结果回填后再问一次模型，
 * 直到模型给出最终答复。工具要先经过用户确认才执行。
 *
 * 流式事件增量写进一条助手消息：思考先展开着流，正文一到就把思考收起并开始流式输出正文；
 * 增量先攒在本地字符串里，每 48ms 最多刷新一次界面，避免每个 token 都触发整页重组。
 * 生成结束后消息落盘并更新对话列表里的预览与时间；内置演示对话只读，不发请求也不落盘。
 */
class ChatViewModel(
    private val repo: Repository,
    private val conversationId: String,
) : ViewModel() {

    private val builtIn: Boolean = repo.isBuiltInConversation(conversationId)

    /** 当前对话所属项目工作区，生成与工具执行始终绑定它，不随界面切换标签而改变 */
    private val workspaceId: String = repo.conversationWorkspaceId(conversationId)

    private val _uiState = MutableStateFlow(
        ChatUiState(messages = repo.conversationMessages(conversationId)),
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var job: Job? = null
    private var ticker: Job? = null
    private var liveMessageId: String? = null
    private var liveCreatedAt = 0L
    private var liveModel = ""
    private var liveProvider: AiProvider? = null
    private var liveUserMessageId: String? = null
    private val liveBlocks = mutableListOf<ChatBlock>()
    private var currentSegmentId: String? = null
    private var liveThinking: StringBuilder? = null
    private var liveReply: StringBuilder? = null
    private var liveReplyKind = ChatReplyKind.Intermediate
    private var liveThinkingStart = 0L
    private var liveThinkingDone = 0L
    private var liveProcessStart = 0L
    private var liveReplyStart = 0L
    private var dirty = false

    /** 等待用户表态的一次工具调用 */
    private var pendingApproval: CompletableDeferred<Boolean>? = null

    /** 正在等确认的工具名 */
    private var pendingToolName: String? = null

    /** 等待用户回答的一次提问，结果为每个问题的答案下标映射，null 表示取消 */
    private var pendingQuestion: CompletableDeferred<Map<Int, String>?>? = null

    /** 等待用户对停滞/长任务挂起做决策；3 分钟未操作自动交模型改写 */
    private var pendingSuspend: CompletableDeferred<CodeSuspendDecision>? = null
    private var suspendTakeoverJob: Job? = null

    /** 本次会话（当前对话页）里已经放行的工具，跨多轮消息持续有效，离开对话页后随之释放 */
    private val trustedTools = mutableSetOf<String>()

    /** Code Mode 脚本沙箱：单例复用，每次执行都会新建独立的全局作用域与资源限制 */
    private val codeModeSandbox = CodeModeSandbox()

    /** 清掉上一次的错误横幅 */
    fun dismissError() {
        val state = _uiState.value
        if (state.error != null) {
            _uiState.value = state.copy(error = null)
        }
    }

    /** 发送一条用户消息并开始流式回复；没有可用供应商或附件未就绪时只提示，不往列表里塞消息。返回是否已接受发送 */
    fun send(raw: String, attachments: List<ChatAttachment> = emptyList()): Boolean {
        if (builtIn || _uiState.value.generating) return false
        val text = raw.trim()
        if (text.isEmpty() && attachments.isEmpty()) return false
        val blocked = AttachmentActionPolicy.gate(attachments)
        if (blocked != null) {
            _uiState.value = _uiState.value.copy(error = blocked)
            return false
        }
        val active = activeAiChat(repo.aiProviders.value)
        if (active == null) {
            _uiState.value = _uiState.value.copy(
                error = "还没有可用的 AI 供应商：请到「我的 → AI 供应商」添加一家、填好密钥并选好默认模型。",
            )
            return false
        }
        val now = System.currentTimeMillis()
        val userMessage = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = ChatRole.User,
            createdAt = now,
            text = text,
            attachments = attachments,
        )
        val assistantId = UUID.randomUUID().toString()
        // 先放一条空的助手消息占位：流式增量、工具审批与最终回复都更新在这条消息上
        val placeholder = ChatMessage(
            id = assistantId,
            role = ChatRole.Assistant,
            createdAt = now,
            model = active.model,
            blocks = emptyList(),
        )
        val base = _uiState.value.messages + userMessage + placeholder
        val rawHistory = buildHistory(base)
        // 超过阈值时在发送前自动把更早的对话压成摘要，减少本次请求的上下文占用
        val history = autoCompressHistory(rawHistory)

        liveMessageId = assistantId
        liveUserMessageId = userMessage.id
        liveProvider = active.provider
        liveCreatedAt = now
        liveModel = active.model
        liveBlocks.clear()
        currentSegmentId = null
        liveThinking = StringBuilder()
        liveReply = StringBuilder()
        liveReplyKind = ChatReplyKind.Intermediate
        liveThinkingStart = now
        liveThinkingDone = 0L
        liveProcessStart = now
        liveReplyStart = 0L
        dirty = false

        _uiState.value = _uiState.value.copy(
            messages = base,
            generating = true,
            error = null,
        )
        publishLive()

        ticker = viewModelScope.launch {
            while (isActive) {
                delay(48L)
                if (dirty) {
                    dirty = false
                    publishLive()
                }
            }
        }
        job = viewModelScope.launch {
            var stopped = false
            var failure: String? = null
            try {
                withContext(WorkspaceContext(workspaceId, conversationId)) {
                    runRounds(active.provider, active.model, history)
                }
            } catch (error: CancellationException) {
                stopped = true
            } catch (error: Throwable) {
                failure = error.message?.takeIf { it.isNotBlank() } ?: "请求失败，请稍后重试"
            } finally {
                finishLive(stopped = stopped, failure = failure)
            }
        }
        return true
    }

    /** 停止生成：取消请求，已流出的部分保留并标记「已停止」 */
    fun stop() {
        if (!_uiState.value.generating) return
        job?.cancel(CancellationException("用户已停止生成"))
    }

    /**
     * 用户对一次工具调用表态。
     *
     * [allow] 为假表示拒绝，这次调用会记成失败并把原因回给模型；
     * [trustForSession] 为真表示这类工具本次会话内不再询问。
     */
    fun respondApproval(allow: Boolean, trustForSession: Boolean) {
        val deferred = pendingApproval ?: return
        val toolName = pendingToolName
        pendingApproval = null
        pendingToolName = null
        if (allow && trustForSession && toolName != null) {
            trustedTools += toolName
        }
        deferred.complete(allow)
    }

    /** 用户提交了问题的回答，按问题下标传回答案 */
    fun answerQuestion(answers: Map<Int, String>) {
        val deferred = pendingQuestion ?: return
        pendingQuestion = null
        _uiState.value = _uiState.value.copy(pendingQuestion = null)
        deferred.complete(answers)
    }

    /** 用户关闭了问题弹窗，不提供答案 */
    fun cancelQuestion() {
        val deferred = pendingQuestion ?: return
        pendingQuestion = null
        _uiState.value = _uiState.value.copy(pendingQuestion = null)
        deferred.complete(null)
    }

    /** 挂起决策：继续运行 */
    fun respondSuspendContinue() = respondSuspend(CodeSuspendDecision.CONTINUE)

    /** 挂起决策：中止本次脚本 */
    fun respondSuspendAbort() = respondSuspend(CodeSuspendDecision.ABORT)

    /** 挂起决策：交回模型结合上下文改写 */
    fun respondSuspendRewrite() = respondSuspend(CodeSuspendDecision.REWRITE)

    private fun respondSuspend(decision: CodeSuspendDecision) {
        val deferred = pendingSuspend ?: return
        pendingSuspend = null
        suspendTakeoverJob?.cancel()
        suspendTakeoverJob = null
        _uiState.value = _uiState.value.copy(pendingSuspend = null)
        deferred.complete(decision)
    }

    /** 挂起等待用户决策；超时未操作自动交模型接管 */
    private suspend fun awaitSuspensionDecision(evidence: CodeEvidencePack): CodeSuspendDecision {
        val deferred = CompletableDeferred<CodeSuspendDecision>()
        pendingSuspend = deferred
        _uiState.value = _uiState.value.copy(pendingSuspend = evidence)
        suspendTakeoverJob = viewModelScope.launch {
            delay(SUSPEND_TAKEOVER_TIMEOUT_MS)
            if (!deferred.isCompleted) deferred.complete(CodeSuspendDecision.REWRITE)
        }
        val decision = deferred.await()
        suspendTakeoverJob?.cancel()
        suspendTakeoverJob = null
        if (pendingSuspend === deferred) pendingSuspend = null
        _uiState.value = _uiState.value.copy(pendingSuspend = null)
        return decision
    }

    private fun renderSuspensionEvidence(evidence: CodeEvidencePack): String = buildString {
        append("脚本已挂起，需要结合当前任务决策：继续、中止或改写脚本。\n")
        append("- 原因：").append(evidence.reason).append("\n")
        append("- 已耗时：").append(evidence.elapsedMs).append(" ms；距上次有效进展：").append(evidence.lastProgressMs).append(" ms\n")
        if (evidence.actions.isNotEmpty()) {
            append("- 最近动作：\n")
            evidence.actions.take(8).forEach { action ->
                append("  - ").append(action.tool).append(" · ").append(action.argsSummary)
                    .append(if (action.resultIsError) "（失败）" else "（成功）").append("\n")
            }
        }
        if (evidence.repeatedCalls > 0) append("- 重复调用：").append(evidence.repeatedCalls).append(" 次\n")
        if (evidence.outputTail.isNotBlank()) {
            append("- 输出尾部：\n").append(evidence.outputTail.take(800)).append("\n")
        }
        if (evidence.codeSnippet.isNotBlank()) {
            append("- 脚本片段：\n").append(evidence.codeSnippet.take(800)).append("\n")
        }
        append("请选择：拆成更小批次继续、明确中止，或改写脚本后重新 code_execute。")
    }

    /**
     * 一轮轮的对话。
     *
     * 模型请求工具就执行工具，把结果按协议回填后再问一次；
     * 轮数到上限就收尾，避免模型绕圈。
     */
    private suspend fun runRounds(provider: AiProvider, model: String, initialHistory: List<ChatMessage>) {
        // 整个回答过程中已经发生的工具往返都要带给模型，不能只保留最后一轮
        val toolRounds = mutableListOf<AiToolRound>()
        val callHistory = mutableMapOf<String, CallHistory>()
        val usedCallIds = mutableSetOf<String>()
        val loopState = LoopState()
        var consecutiveBlocked = 0
        val lastUserText = initialHistory.lastOrNull { it.role == ChatRole.User }?.text.orEmpty()
        val promptStarted = System.currentTimeMillis()
        val agentPrompt = runCatching {
            repo.buildAgentPrompt(model, lastUserText, workspaceId, conversationId)
        }.getOrElse { error ->
            RioluLogger.w(TOOL_LOG_TAG, "构建提示词失败，退回内置规则：" + (error.message ?: "未知原因"))
            AgentPromptBuilder().build(
                AgentPromptContext(
                    model = model,
                    conversationPath = com.riolu.vpn.core.agent.ConversationFiles.containerDir(conversationId),
                    toolNames = repo.agentCapabilityNames,
                    scratchPath = ScratchWorkspace.containerPath(conversationId),
                ),
            )
        }
        var lastScratchSnapshot = runCatching {
            repo.scratchPromptSummary(workspaceId, conversationId)
        }.getOrDefault("")
        RioluLogger.i(
            TOOL_LOG_TAG,
            "Agent 提示词：静态 " + agentPrompt.staticChars + " 字（hash " + agentPrompt.staticHash + "），动态 " +
                agentPrompt.dynamicChars + " 字，区块 " + agentPrompt.sectionIds.joinToString(",") +
                "，耗时 " + (System.currentTimeMillis() - promptStarted) + " ms",
        )
        var history = initialHistory
        var round = 0
        while (true) {
            if (round >= MAX_ROUNDS) {
                throw IllegalStateException(
                    "工具调用已达到本轮上限（" + MAX_ROUNDS + " 轮），已暂停继续执行。可以发送「继续」让我接着处理。",
                )
            }
            round++
            if (round > 1) {
                // 多轮工具之后上下文可能变长，每轮开始前把工具往返也纳入自动压缩
                val (nextHistory, remainingRounds) = autoCompressContext(history, toolRounds)
                history = nextHistory
                val keptRounds = remainingRounds.toList()
                toolRounds.clear()
                toolRounds.addAll(keptRounds)
            }
            currentSegmentId = UUID.randomUUID().toString()
            liveThinking = StringBuilder()
            liveReply = StringBuilder()
            liveReplyKind = ChatReplyKind.Intermediate
            liveThinkingStart = System.currentTimeMillis()
            liveThinkingDone = 0L
            liveReplyStart = 0L
            dirty = true

            val calls = mutableListOf<AiToolCall>()
            val thinkingBlocks = mutableListOf<String>()
            val reasoningItems = LinkedHashMap<String, String>()
            var streamOpsId: String? = null
            var streamOpsStartedAt = 0L
            val streamOpsItems = LinkedHashMap<String, ChatOp>()
            val availableSpecs = repo.agentTools.map { it.spec }
            val progress = buildProgressSummary(toolRounds)
            val scratchSnapshot = runCatching {
                repo.scratchPromptSummary(workspaceId, conversationId)
            }.getOrDefault("")
            val scratchUpdate = if (scratchSnapshot.isNotBlank() && scratchSnapshot != lastScratchSnapshot) {
                lastScratchSnapshot = scratchSnapshot
                "\n\n## 临时记忆更新（实时同步）\n" + scratchSnapshot
            } else {
                ""
            }
            val systemPrompt = buildString {
                append(agentPrompt.text)
                if (scratchUpdate.isNotEmpty()) append(scratchUpdate)
                if (progress.isNotEmpty()) append(progress)
            }
            val mediaPlan = repo.resolveMediaPlan(history)
            val projectedHistory = history.map { message ->
                val note = mediaPlan.degradedNotes[message.id] ?: return@map message
                message.copy(text = listOf(message.text, note).filter { it.isNotBlank() }.joinToString("\n"))
            }
            val turn = AiTurn(
                history = projectedHistory,
                tools = availableSpecs,
                systemPrompt = systemPrompt,
                rounds = toolRounds.toList(),
                media = mediaPlan.keptByMessage.values.flatten(),
            )
            repo.streamAiChat(provider, model, turn).collect { event ->
                when (event) {
                    is AiChatEvent.Thinking -> {
                        liveThinking?.append(event.delta)
                        dirty = true
                    }

                    is AiChatEvent.Text -> {
                        if (liveThinkingDone == 0L) {
                            liveThinkingDone = (System.currentTimeMillis() - liveThinkingStart).coerceAtLeast(1L)
                            liveReplyStart = System.currentTimeMillis()
                        }
                        liveReply?.append(event.delta)
                        dirty = true
                    }

                    is AiChatEvent.ToolCall -> calls += event.call

                    is AiChatEvent.ToolCallProgress -> {
                        if (streamOpsId == null) {
                            finalizeSegment()
                            streamOpsId = UUID.randomUUID().toString()
                            streamOpsStartedAt = System.currentTimeMillis()
                            liveBlocks.add(
                                ChatBlock.Operations(id = streamOpsId, items = emptyList(), durationMs = 0L),
                            )
                        }
                        val tool = repo.agentTools.firstOrNull { it.spec.name == event.name }
                        streamOpsItems[event.key] = ChatOp(
                            id = streamOpsId!! + "_" + event.key,
                            kind = tool?.kind ?: ChatOpKind.Tool,
                            name = event.name,
                            detail = streamingOpDetail(event),
                            state = ChatOpState.Generating,
                            progress = streamingOpProgress(event),
                        )
                        publishOps(
                            opsId = streamOpsId!!,
                            items = streamOpsItems.values.toList(),
                            durationMs = (System.currentTimeMillis() - streamOpsStartedAt).coerceAtLeast(0L),
                        )
                    }

                    is AiChatEvent.ReasoningItem -> {
                        val id = runCatching { JSONObject(event.raw).optString("id") }.getOrDefault("")
                        reasoningItems[id.ifBlank { event.raw }] = event.raw
                    }

                    is AiChatEvent.ThinkingBlock -> thinkingBlocks += event.raw

                    AiChatEvent.Done -> Unit

                    is AiChatEvent.Error -> throw IllegalStateException(event.message)
                }
            }

            if (calls.isNotEmpty()) {
                // 保证每次工具调用 ID 在整轮回答里唯一，防止上游复用或缺失 ID 导致结果配对错乱
                val normalized = calls.map { call ->
                    val id = if (call.id.isBlank() || call.id in usedCallIds) {
                        "call_" + UUID.randomUUID().toString().replace("-", "").take(16)
                    } else {
                        call.id
                    }
                    usedCallIds += id
                    if (id == call.id) call else call.copy(id = id)
                }
                calls.clear()
                calls.addAll(normalized)
            }
            if (calls.isEmpty()) {
                // 没有工具调用，这一轮就是最终答复
                liveReplyKind = ChatReplyKind.Final
                finalizeSegment()
                return
            }

            val roundText = liveReply?.toString().orEmpty()
            val roundThinking = liveThinking?.toString().orEmpty()
            finalizeSegment()
            val (results, nextHistory, foldedRounds) = runTools(
                calls = calls,
                history = history,
                completedRounds = toolRounds,
                callHistory = callHistory,
                loopState = loopState,
                draftOpsId = streamOpsId,
                draftItems = streamOpsItems.values.toList(),
                draftDurationMs = if (streamOpsStartedAt > 0L) {
                    (System.currentTimeMillis() - streamOpsStartedAt).coerceAtLeast(0L)
                } else {
                    0L
                },
            )
            history = nextHistory
            if (foldedRounds) toolRounds.clear()
            val allBlocked = results.isNotEmpty() && results.all {
                it.output.startsWith("循环保护：") || it.output.contains("循环保护：")
            }
            consecutiveBlocked = if (allBlocked) consecutiveBlocked + 1 else 0
            if (consecutiveBlocked >= 2) {
                currentSegmentId = UUID.randomUUID().toString()
                liveThinking = null
                liveReply = StringBuilder(
                    "模型连续两轮都在重复请求已经完成的写入或环境探测，已停止空转，避免继续消耗时间和额度。" +
                        "前面的操作已经保留在当前工作区，请告诉我下一步要做什么，例如「继续启动服务」。",
                )
                liveReplyKind = ChatReplyKind.Final
                finalizeSegment()
                return
            }
            toolRounds += AiToolRound(
                text = roundText,
                calls = calls,
                results = results,
                thinking = roundThinking,
                reasoningItemJson = reasoningItems.values.lastOrNull().orEmpty(),
                reasoningItemsJson = encodeRawJsonArray(reasoningItems.values.toList()),
                thinkingBlocksJson = encodeRawJsonArray(thinkingBlocks),
            )
        }
    }

    /**
     * 发送前与每轮工具调用前检查上下文，达到阈值自动压缩并把摘要落盘。
     *
     * 已经有摘要但未达到新阈值时，直接把摘要与未覆盖消息拼成请求上下文。
     */
    private fun autoCompressHistory(history: List<ChatMessage>): List<ChatMessage> =
        autoCompressContext(history, emptyList()).first

    /**
     * 检查并压缩上下文，同时把尚未写入历史的工具往返算进 token 预算。
     *
     * 触发压缩时工具往返会折叠成摘要消息并清空原轮次，避免同一批工具输出既在摘要里又在协议轮次里重复；
     * 未触发时历史与工具轮次保持原样。
     */
    private fun autoCompressContext(
        history: List<ChatMessage>,
        rounds: List<AiToolRound>,
    ): Pair<List<ChatMessage>, List<AiToolRound>> {
        val existing = repo.conversationContextSummary(conversationId)
        return resolveContextCompression(history, rounds, existing) { plan ->
            saveCompressionPlan(plan)
            RioluLogger.i(
                TOOL_LOG_TAG,
                "自动压缩上下文：${plan.compressedMessages} 条消息，估算 ${plan.beforeTokens}→${plan.afterTokens} token（${plan.triggerReason}）",
            )
        }
    }

    private fun saveCompressionPlan(plan: ContextCompressionPlan): ConversationContextSummary {
        val summary = ConversationContextSummary(
            text = plan.summary,
            coveredIds = plan.coveredIds,
            updatedAt = System.currentTimeMillis(),
            originalTokens = plan.beforeTokens,
            compressedTokens = ContextCompressionEngine.estimateTokens(plan.summary),
        )
        repo.saveConversationContextSummary(conversationId, summary)
        return summary
    }

    /** 模型主动调用 context_compress：强制压缩当前上下文，并返回更新后的历史 */
    private fun compressContext(
        args: JSONObject,
        history: List<ChatMessage>,
    ): Pair<ToolOutcome, List<ChatMessage>> {
        val existing = repo.conversationContextSummary(conversationId)
        val focus = args.optString("focus").trim()
        val keepRaw = args.optInt("keep_recent", 0)
        val keepRecent = if (keepRaw in 2..20) keepRaw else null
        val plan = ContextCompressionEngine.plan(
            history = history,
            existing = existing,
            focus = focus,
            keepRecent = keepRecent,
            force = true,
        ) ?: return ToolOutcome(
            "当前没有足够的更早消息可以压缩：至少需要 4 条未压缩消息，并保留最近 2 条原文。",
            true,
        ) to history
        val saved = saveCompressionPlan(plan)
        val percent = if (plan.beforeTokens > 0) {
            ((plan.beforeTokens - plan.afterTokens) * 100 / plan.beforeTokens).coerceAtLeast(0)
        } else {
            0
        }
        RioluLogger.i(
            TOOL_LOG_TAG,
            "主动压缩上下文：${plan.compressedMessages} 条消息，估算 ${plan.beforeTokens}→${plan.afterTokens} token",
        )
        val message = buildString {
            append("已把 ")
            append(plan.compressedMessages)
            append(" 条更早消息压缩成结构化摘要（累计覆盖 ")
            append(saved.coveredIds.size)
            append(" 条）。\n")
            append("上下文估算：")
            append(plan.beforeTokens)
            append(" → ")
            append(plan.afterTokens)
            append(" token（节省约 ")
            append(percent)
            append("%），保留最近 ")
            append((plan.history.size - 1).coerceAtLeast(0))
            append(" 条原文。")
            append("\n触发方式：")
            append(plan.triggerReason)
        }
        return ToolOutcome(message) to plan.history
    }

    /**
     * 执行模型请求的工具。
     *
     * 需要确认的工具先在时间线上挂起，等用户点头才动手；
     * 拒绝时把原因回给模型，让它自己换条路。
     */
    private suspend fun runTools(
        calls: List<AiToolCall>,
        history: List<ChatMessage>,
        completedRounds: List<AiToolRound>,
        callHistory: MutableMap<String, CallHistory>,
        loopState: LoopState,
        draftOpsId: String? = null,
        draftItems: List<ChatOp> = emptyList(),
        draftDurationMs: Long = 0L,
    ): Triple<List<AiToolResult>, List<ChatMessage>, Boolean> {
        val existingDraftIndex = if (draftOpsId != null && draftItems.size == calls.size) {
            liveBlocks.indexOfFirst { it is ChatBlock.Operations && it.id == draftOpsId }
        } else {
            -1
        }
        val opsId = if (existingDraftIndex >= 0) draftOpsId!! else UUID.randomUUID().toString()
        val items = calls.mapIndexed { index, call ->
            val tool = repo.agentTools.firstOrNull { it.spec.name == call.name }
            ChatOp(
                id = if (existingDraftIndex >= 0) {
                    draftItems.getOrNull(index)?.id ?: call.id
                } else {
                    call.id
                },
                kind = tool?.kind ?: ChatOpKind.Tool,
                name = call.name,
                detail = opDetail(tool, call),
                state = ChatOpState.Running,
                args = call.arguments,
            )
        }.toMutableList()
        if (existingDraftIndex >= 0) {
            // 复用流式生成阶段已经展示的操作卡片，避免生成完成后又多出一张重复卡片
            liveBlocks[existingDraftIndex] = ChatBlock.Operations(
                id = opsId,
                items = items,
                durationMs = draftDurationMs,
            )
        } else {
            liveBlocks.add(ChatBlock.Operations(id = opsId, items = items, durationMs = 0L))
        }
        dirty = true

        val results = mutableListOf<AiToolResult>()
        var workingHistory = history
        var workingRounds = completedRounds
        var foldedRounds = false
        calls.forEachIndexed { index, call ->
            val tool = repo.agentTools.firstOrNull { it.spec.name == call.name }
            if (tool == null) {
                val missing = "没有名为 " + call.name + " 的工具。模型只能直接调用 code_search、code_describe、code_execute；" +
                    "具体工具请在 code_execute 脚本里通过 tools.<工具名>({...}) 使用。"
                items[index] = items[index].copy(
                    state = ChatOpState.Failed,
                    output = missing,
                )
                publishOps(opsId, items)
                results += AiToolResult(call.id, call.name, missing, true)
                return@forEachIndexed
            }

            val args = parseArguments(call.arguments)
            // 所有具体工具统一经 Code Mode 沙箱执行，脚本通过宿主 Broker 逐次调用注册表里的工具
            if (call.name == CodeModeTools.EXECUTE) {
                val started = System.currentTimeMillis()
                val code = args.optString("code").trim()
                if (code.isBlank()) {
                    val msg = "code 不能为空：请提供要执行的同步 JavaScript 脚本。"
                    items[index] = items[index].copy(detail = codeExecuteDetail(args), state = ChatOpState.Failed, output = msg, durationMs = 0L)
                    publishOps(opsId, items)
                    results += AiToolResult(call.id, call.name, msg, true)
                    return@forEachIndexed
                }
                val blocked = checkLoopProtection(call.name, args, callHistory)
                if (blocked != null) {
                    items[index] = items[index].copy(detail = codeExecuteDetail(args), state = ChatOpState.Done, output = blocked, durationMs = 0L)
                    publishOps(opsId, items)
                    results += AiToolResult(call.id, call.name, blocked, false)
                    return@forEachIndexed
                }
                items[index] = items[index].copy(
                    detail = codeExecuteDetail(args),
                    state = ChatOpState.Running,
                    progress = "执行脚本…",
                )
                publishOps(opsId, items)

                suspend fun setOuterProgress(text: String) {
                    withContext(Dispatchers.Main.immediate) {
                        if (index in items.indices) {
                            items[index] = items[index].copy(progress = text)
                            publishOps(opsId, items)
                        }
                    }
                }

                var innerOpSeq = 0

                /**
                 * Code Mode 脚本内逐次调用的内部工具单独记一条操作项，
                 * 保留内部工具名、附件编号、坐标/尺寸等参数与结果摘要，避免外层只剩 code_execute。
                 */
                fun appendInnerOp(name: String, innerArgs: JSONObject, summary: String, outcome: ToolOutcome) {
                    innerOpSeq += 1
                    val op = ChatOp(
                        id = "inner-${items.size}-$innerOpSeq",
                        kind = ChatOpKind.Tool,
                        name = name,
                        detail = summary,
                        args = innerArgs.toString(),
                        state = if (outcome.isError) ChatOpState.Failed else ChatOpState.Done,
                        output = outcome.output.take(400),
                    )
                    items.add(op)
                    publishOps(opsId, items)
                }

                suspend fun handleInner(name: String, innerArgs: JSONObject): ToolOutcome {
                    val innerTool = repo.codeModeRegistry.tool(name)
                        ?: return ToolOutcome("没有名为 " + name + " 的工具；请先用 code_search 查找可用工具并用 code_describe 查看参数。", true)
                    val pseudoCall = AiToolCall(id = "code_inner", name = name, arguments = innerArgs.toString())
                    val blockedInner = checkLoopProtection(name, innerArgs, callHistory) ?: loopState.check(pseudoCall, innerArgs)
                    if (blockedInner != null) {
                        appendInnerOp(name, innerArgs, opDetail(innerTool, pseudoCall), ToolOutcome(blockedInner, false))
                        return ToolOutcome(blockedInner, false)
                    }
                    val summary = opDetail(innerTool, pseudoCall)
                    if (CodeModePolicy.needsApproval(innerTool, innerArgs, trustedTools)) {
                        val deferred = CompletableDeferred<Boolean>()
                        pendingApproval = deferred
                        pendingToolName = name
                        withContext(Dispatchers.Main.immediate) {
                            items[index] = items[index].copy(
                                approval = ChatApproval.Pending,
                                progress = "等待确认：" + name + " · " + summary.take(80),
                            )
                            publishOps(opsId, items)
                        }
                        val allowed = awaitApprovalOffMain(deferred)
                        withContext(Dispatchers.Main.immediate) {
                            if (pendingApproval === deferred) {
                                pendingApproval = null
                                pendingToolName = null
                            }
                            items[index] = items[index].copy(
                                approval = if (allowed) ChatApproval.Allowed else ChatApproval.Denied,
                                progress = if (allowed) "已允许：$name · " + summary.take(80) else "已拒绝：$name · " + summary.take(80),
                            )
                            publishOps(opsId, items)
                        }
                        if (!allowed) {
                            val denied = CodeModePolicy.deniedOutcome(name)
                            appendInnerOp(name, innerArgs, summary, denied)
                            return denied
                        }
                    }
                    if (name == ASK_USER_TOOL) {
                        setOuterProgress("等待用户回答…")
                        return askUserTool(innerArgs)
                    }
                    if (name == CONTEXT_COMPRESS_TOOL) {
                        val combined = if (workingRounds.isEmpty()) {
                            workingHistory
                        } else {
                            workingHistory + ContextCompressionEngine.flattenToolRounds(workingRounds)
                        }
                        val (compressOutcome, nextHistory) = compressContext(innerArgs, combined)
                        workingHistory = nextHistory
                        workingRounds = emptyList()
                        foldedRounds = true
                        return compressOutcome
                    }
                    setOuterProgress("调用 $name · " + summary.take(80))
                    val innerOutcome = try {
                        withContext(
                            ToolProgressReporter { update ->
                                withContext(Dispatchers.Main.immediate) {
                                    if (index in items.indices) {
                                        val current = items[index]
                                        val progressText = buildString {
                                            append("调用 ").append(name)
                                            if (update.text.isNotBlank()) append(" · ").append(update.text)
                                        }
                                        items[index] = current.copy(
                                            progress = progressText,
                                            progressPercent = update.percent ?: current.progressPercent,
                                        )
                                        publishOps(opsId, items)
                                    }
                                }
                            },
                        ) {
                            runToolOffMain { innerTool.run(innerArgs) }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        Log.w(TOOL_LOG_TAG, "Code Mode 内部工具 $name 执行异常", error)
                        ToolOutcome("工具 $name 执行失败：" + (error.message ?: "未知原因"), true)
                    }
                    if (innerOutcome.isError) {
                        Log.w(TOOL_LOG_TAG, "Code Mode 内部工具 $name 返回失败：" + innerOutcome.output.take(500))
                    } else {
                        loopState.record(pseudoCall, innerArgs)
                    }
                    recordCallHistory(name, innerArgs, innerOutcome, callHistory)
                    appendInnerOp(name, innerArgs, summary, innerOutcome)
                    return innerOutcome
                }

                val stageId = args.optString("stage").trim().ifBlank { conversationId }
                val ledger = CodeStageLedger(FileCodeStageStore(), stageId, CodeProgressTracker.scriptHash(code))
                ledger.completedReplayOutput()?.let { replayOutput ->
                    items[index] = items[index].copy(
                        detail = codeExecuteDetail(args),
                        state = ChatOpState.Done,
                        output = replayOutput,
                        durationMs = 0L,
                    )
                    publishOps(opsId, items)
                    results += AiToolResult(call.id, call.name, replayOutput, false)
                    recordCallHistory(call.name, args, ToolOutcome(replayOutput, false), callHistory)
                    return@forEachIndexed
                }

                val tracker = CodeProgressTracker()
                var decision = CodeSuspendDecision.CONTINUE
                var outcome: ToolOutcome = ToolOutcome("脚本未产生结果", true)
                while (decision == CodeSuspendDecision.CONTINUE) {
                    val execution = withContext(Dispatchers.IO) {
                        val bridge: (String, JSONObject) -> ToolOutcome = { name, innerArgs ->
                            runInBoundContext(
                                WorkspaceContext(workspaceId, conversationId),
                                Dispatchers.Main.immediate,
                            ) {
                                handleInner(name, innerArgs)
                            }
                        }
                        codeModeSandbox.execute(code, repo.codeModeRegistry, tracker, ledger, bridge)
                    }
                    when (execution.state) {
                        CodeExecutionState.COMPLETED -> {
                            ledger.complete(execution.output)
                            outcome = ToolOutcome(execution.output, false, execution.media)
                            decision = CodeSuspendDecision.CONTINUE
                            break
                        }

                        CodeExecutionState.SUSPENDED -> {
                            ledger.suspend()
                            val evidence = execution.evidence
                                ?: tracker.evidence(CodeProgressReason.STALL, code, "脚本长时间没有有效进展。")
                            decision = awaitSuspensionDecision(evidence)
                            when (decision) {
                                CodeSuspendDecision.CONTINUE -> {
                                    tracker.resetForResume()
                                    continue
                                }

                                CodeSuspendDecision.ABORT -> {
                                    ledger.abort()
                                    outcome = ToolOutcome("用户中止了本次脚本。", true)
                                    break
                                }

                                CodeSuspendDecision.REWRITE -> {
                                    outcome = ToolOutcome(renderSuspensionEvidence(evidence), false)
                                    break
                                }
                            }
                        }

                        CodeExecutionState.RESOURCE_CRASH -> {
                            ledger.abort()
                            outcome = ToolOutcome(execution.output, true)
                            break
                        }

                        CodeExecutionState.ABORTED -> {
                            ledger.abort()
                            outcome = ToolOutcome(execution.output, true)
                            break
                        }

                        CodeExecutionState.FAILED -> {
                            ledger.abort()
                            outcome = ToolOutcome(execution.output, true)
                            break
                        }
                    }
                }
                if (outcome.isError) {
                    Log.w(TOOL_LOG_TAG, "code_execute 返回失败：" + outcome.output.take(500))
                }
                items[index] = items[index].copy(
                    state = if (outcome.isError) ChatOpState.Failed else ChatOpState.Done,
                    output = outcome.output,
                    progress = "",
                    progressPercent = null,
                    durationMs = System.currentTimeMillis() - started,
                )
                publishOps(opsId, items)
                results += AiToolResult(call.id, call.name, outcome.output, outcome.isError, outcome.media)
                recordCallHistory(call.name, args, outcome, callHistory)
                return@forEachIndexed
            }
            // 防止模型对同一个只读调用反复查询或对连续失败的调用盲目重试
            val blockedOuter = checkLoopProtection(call.name, args, callHistory)
            if (blockedOuter != null) {
                items[index] = items[index].copy(
                    state = ChatOpState.Done,
                    output = blockedOuter,
                    durationMs = 0L,
                )
                publishOps(opsId, items)
                results += AiToolResult(call.id, call.name, blockedOuter, false)
                return@forEachIndexed
            }
            val loopMessage = loopState.check(call, args)
            if (loopMessage != null) {
                items[index] = items[index].copy(
                    state = ChatOpState.Done,
                    output = loopMessage,
                    durationMs = 0L,
                )
                publishOps(opsId, items)
                results += AiToolResult(call.id, call.name, loopMessage, false)
                return@forEachIndexed
            }

            // 需要确认的工具先在时间线上挂起，等用户点头才动手
            if (CodeModePolicy.needsApproval(tool, args, trustedTools)) {
                val deferred = CompletableDeferred<Boolean>()
                pendingApproval = deferred
                pendingToolName = tool.spec.name
                items[index] = items[index].copy(approval = ChatApproval.Pending)
                publishOps(opsId, items)
                val allowed = awaitApprovalOffMain(deferred)
                if (pendingApproval === deferred) {
                    pendingApproval = null
                    pendingToolName = null
                }
                if (!allowed) {
                    items[index] = items[index].copy(
                        approval = ChatApproval.Denied,
                        state = ChatOpState.Failed,
                        output = "用户拒绝了这次调用。",
                    )
                    publishOps(opsId, items)
                    results += AiToolResult(call.id, call.name, "用户拒绝了这次调用，请换一种方式。", true)
                    return@forEachIndexed
                }
                items[index] = items[index].copy(approval = ChatApproval.Allowed)
            }

            val started = System.currentTimeMillis()
            val outcome = try {
                withContext(
                    ToolProgressReporter { update ->
                        withContext(Dispatchers.Main.immediate) {
                            if (index in items.indices) {
                                val current = items[index]
                                items[index] = current.copy(
                                    progress = update.text.ifBlank { current.progress },
                                    progressPercent = update.percent ?: current.progressPercent,
                                )
                                publishOps(opsId, items)
                            }
                        }
                    },
                ) {
                    runToolOffMain { tool.run(args) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.w(TOOL_LOG_TAG, "工具 " + call.name + " 执行异常", error)
                ToolOutcome("工具执行失败：" + (error.message ?: "未知原因"), true)
            }
            if (outcome.isError) {
                Log.w(TOOL_LOG_TAG, "工具 " + call.name + " 返回失败：" + outcome.output.take(500))
            }
            items[index] = items[index].copy(
                state = if (outcome.isError) ChatOpState.Failed else ChatOpState.Done,
                output = outcome.output,
                progress = "",
                progressPercent = null,
                durationMs = System.currentTimeMillis() - started,
            )
            publishOps(opsId, items)
            results += AiToolResult(call.id, call.name, outcome.output, outcome.isError, outcome.media)
            if (!outcome.isError) loopState.record(call, args)
            recordCallHistory(call.name, args, outcome, callHistory)
        }
        return Triple(results, workingHistory, foldedRounds)
    }

    /** 工具名 + 排序后的参数，用来识别完全相同的重复调用 */
    private fun callSignature(call: AiToolCall): String =
        toolCallSignature(call.name, parseArguments(call.arguments))

    private fun toolCallSignature(name: String, args: JSONObject): String {
        val canonical = args.keys().asSequence().toList().sorted().joinToString("|") { key ->
            key + "=" + args.opt(key)?.toString().orEmpty()
        }
        return name + "|" + canonical
    }

    /** 同一回答里已成功调用过 list_tools 或完全相同的调用连续失败 2 次时拦截 */
    private fun checkLoopProtection(
        name: String,
        args: JSONObject,
        callHistory: Map<String, CallHistory>,
    ): String? {
        val previous = callHistory[toolCallSignature(name, args)] ?: return null
        val repeatedListTools = name == "list_tools" && previous.successes > 0
        val repeatedFailure = previous.failures >= 2
        if (!repeatedListTools && !repeatedFailure) return null
        return if (repeatedListTools) {
            "循环保护：list_tools 在本次回答里已经成功返回过，工具列表见上文，不会变化；" +
                "请停止重复查询，直接使用已有工具开始下一步，确认单个命令是否存在可在 shell 里执行 command -v 名称。"
        } else {
            "循环保护：完全相同的调用已经连续失败 2 次，继续原样重试不会改变结果；" +
                "请检查错误原因、调整参数或换一种方式，必要时向用户说明阻塞点。"
        }
    }

    private fun recordCallHistory(
        name: String,
        args: JSONObject,
        outcome: ToolOutcome,
        callHistory: MutableMap<String, CallHistory>,
    ) {
        val key = toolCallSignature(name, args)
        val old = callHistory[key] ?: CallHistory()
        callHistory[key] = old.copy(
            calls = old.calls + 1,
            successes = old.successes + if (outcome.isError) 0 else 1,
            failures = if (outcome.isError) old.failures + 1 else 0,
        )
    }

    /** Code Mode 内部调用 ask_user 时弹出提问界面并等待回答 */
    private suspend fun askUserTool(args: JSONObject): ToolOutcome {
        val (questions, error) = AskUser.parseQuestions(args.optJSONArray("questions"))
        if (questions == null) return ToolOutcome(error ?: "questions 不合法", true)
        val deferred = CompletableDeferred<Map<Int, String>?>()
        pendingQuestion = deferred
        _uiState.value = _uiState.value.copy(pendingQuestion = questions)
        val answers = try {
            deferred.await()
        } finally {
            if (pendingQuestion === deferred) pendingQuestion = null
            if (_uiState.value.pendingQuestion != null) {
                _uiState.value = _uiState.value.copy(pendingQuestion = null)
            }
        }
        return if (answers == null) {
            ToolOutcome(
                "用户取消了回答，没有提供答案。请说明需要用户确认什么，或先暂停等待用户回复。",
                true,
            )
        } else {
            ToolOutcome(AskUser.formatAnswers(questions, answers))
        }
    }

    /** 解析工具参数 */
    private fun parseArguments(raw: String): JSONObject =
        runCatching { JSONObject(raw.ifBlank { "{}" }) }.getOrElse { JSONObject() }

    /** 操作项上显示的那一行摘要 */
    private fun opDetail(tool: AgentTool?, call: AiToolCall): String {
        val args = parseArguments(call.arguments)
        when (tool?.spec?.name) {
            CodeModeTools.SEARCH -> {
                val query = args.optString("query").trim()
                return "检索工具" + if (query.isNotEmpty()) " · " + query.take(40) else " · 全部工具"
            }
            CodeModeTools.DESCRIBE -> {
                val names = mutableListOf<String>()
                args.optString("name").trim().takeIf { it.isNotEmpty() }?.let { names += it }
                args.optJSONArray("names")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val name = arr.optString(i).trim()
                        if (name.isNotEmpty() && name !in names) names += name
                    }
                }
                return "查看工具说明" + if (names.isNotEmpty()) " · " + names.take(3).joinToString("、") else ""
            }
            CodeModeTools.EXECUTE -> return codeExecuteDetail(args)
        }
        if (tool?.spec?.name == "list_tools") return "列出容器内可用工具"
        if (tool?.spec?.name == CONTEXT_COMPRESS_TOOL) {
            val focus = args.optString("focus").trim()
            return if (focus.isNotEmpty()) "压缩上下文 · " + focus else "压缩更早的对话上下文"
        }
        when (tool?.spec?.name) {
            "job" -> {
                val action = args.optString("action").trim()
                val id = args.optString("id").trim()
                return when (action) {
                    "start" -> args.optString("command").trim().ifEmpty { "启动后台任务" }
                    "status" -> "查看任务状态" + if (id.isNotEmpty()) " · $id" else ""
                    "logs" -> "查看任务日志" + if (id.isNotEmpty()) " · $id" else ""
                    "stop" -> "停止后台任务" + if (id.isNotEmpty()) " · $id" else ""
                    "list" -> "列出后台任务"
                    else -> "后台任务"
                }
            }
            "memory_search" -> {
                val action = args.optString("action").trim()
                val query = args.optString("query").trim()
                return when (action) {
                    "search", "" -> "检索长期记忆" + if (query.isNotEmpty()) " · " + query.take(40) else ""
                    "recent" -> "查看最近记忆"
                    "status" -> "查看记忆库状态"
                    else -> "检索长期记忆"
                }
            }
            "memory_save" -> {
                val scope = args.optString("scope").trim()
                val content = args.optString("content").trim()
                val label = when (scope) {
                    "global" -> "保存全局记忆"
                    "conversation" -> "保存对话记忆"
                    else -> "保存工作区记忆"
                }
                return label + if (content.isNotEmpty()) " · " + content.take(36) else ""
            }
            "memory_review" -> {
                val action = args.optString("action").trim()
                val id = args.optString("id").trim()
                return when (action) {
                    "pending" -> "查看待审批全局记忆"
                    "approve" -> "批准写入全局记忆" + if (id.isNotEmpty()) " · #$id" else ""
                    "keep_local" -> "全局记忆留在工作区" + if (id.isNotEmpty()) " · #$id" else ""
                    "reject" -> "丢弃待审批记忆" + if (id.isNotEmpty()) " · #$id" else ""
                    "delete" -> "删除记忆" + if (id.isNotEmpty()) " · #$id" else ""
                    else -> "整理记忆"
                }
            }
            "memory_schema" -> "查看记忆库表结构"
            "attachment_list" -> "列出会话附件"
            "attachment_inspect" -> {
                val id = args.optString("id").trim()
                return "查看附件详情" + if (id.isNotEmpty()) " · #$id" else ""
            }
            "attachment_extract" -> {
                val id = args.optString("id").trim()
                return "提取附件产物" + if (id.isNotEmpty()) " · #$id" else ""
            }
            "attachment_read" -> {
                val id = args.optString("id").trim()
                return "分段读取附件" + if (id.isNotEmpty()) " · #$id" else ""
            }
            "document_extract" -> {
                val target = args.optString("id").trim().ifEmpty { args.optString("path").trim() }
                val file = args.optString("file").trim()
                val offset = args.optInt("offset", 1)
                val suffix = (if (file.isNotEmpty()) " · " + file.take(28) else "") + if (offset > 1) " · 第 $offset 行起" else ""
                "读取文档正文" + (if (target.isNotEmpty()) " · " + target.take(36) else "") + suffix
            }
            "image_slice" -> {
                val id = args.optString("id").trim()
                val region = args.optJSONObject("region")
                val blockHeight = args.optInt("block_height", 0)
                val regionText = region?.let {
                    val x = it.optInt("x", 0)
                    val y = it.optInt("y", 0)
                    val w = it.optInt("w", 0)
                    val h = it.optInt("h", 0)
                    " · ROI ($x,$y) ${w}x${h}"
                } ?: ""
                val blockText = if (region == null && blockHeight > 0) " · 块高 ${blockHeight}px" else ""
                return "切片/裁剪图片" + if (id.isNotEmpty()) " · #$id" else "" + regionText + blockText
            }
            "video_frames" -> {
                val id = args.optString("id").trim()
                val interval = args.optInt("interval_seconds", 30)
                val cursor = args.optInt("cursor", 0)
                val suffix = " · 间隔 ${interval}s" + if (cursor > 0) " · 从第 ${cursor + 1} 帧起" else ""
                return "视频抽帧" + (if (id.isNotEmpty()) " · #$id" else "") + suffix
            }
            "attachment_import" -> {
                val id = args.optString("id").trim()
                val target = args.optString("target").trim()
                return "导入附件到工作区" + if (id.isNotEmpty()) " · #$id" else "" + if (target.isNotEmpty()) " · " + target.take(30) else ""
            }
            "task_memory" -> {
                val action = args.optString("action").trim()
                val goal = args.optString("goal").trim()
                return if (action == "write") {
                    "更新任务临时记忆" + if (goal.isNotEmpty()) " · " + goal.take(36) else ""
                } else {
                    "读取任务临时记忆"
                }
            }
            "workspace_status" -> return "检查工作区状态"
            "checkpoint" -> {
                val action = args.optString("action").trim()
                val id = args.optString("id").trim()
                val note = args.optString("note").trim()
                return when (action) {
                    "create" -> "创建工作区检查点" + if (note.isNotEmpty()) " · $note" else ""
                    "list" -> "列出工作区检查点"
                    "restore" -> "恢复检查点" + if (id.isNotEmpty()) " · $id" else ""
                    else -> "工作区检查点"
                }
            }
            "todo" -> {
                val action = args.optString("action").trim()
                val explanation = args.optString("explanation").trim()
                return if (action == "write") {
                    "更新任务清单" + if (explanation.isNotEmpty()) " · $explanation" else ""
                } else {
                    "读取任务清单"
                }
            }
            "extract_data" -> {
                val action = args.optString("action").trim()
                val path = args.optString("path").trim()
                val key = args.optString("key").trim()
                val script = args.optString("script").trim()
                return when (action) {
                    "json_get" -> "读取 JSON 字段" + if (key.isNotEmpty()) " · $key" else " · $path"
                    "html_get" -> "提取网页内嵌数据" + if (script.isNotEmpty()) " · $script" else " · $path"
                    else -> "查看数据结构" + if (path.isNotEmpty()) " · $path" else ""
                }
            }
            "scratch" -> {
                val action = args.optString("action").trim()
                return when (action) {
                    "status" -> "查看临时目录"
                    "clear" -> "清理当前任务临时目录"
                    else -> "临时目录"
                }
            }
            "diff_file" -> {
                val path = args.optString("path").trim()
                val other = args.optString("other").trim()
                val cp = args.optString("checkpoint").trim()
                return when {
                    other.isNotEmpty() -> "比较文件 $path ↔ $other"
                    cp.isNotEmpty() -> "查看文件差异 · $path（$cp）"
                    else -> "查看文件差异 · $path"
                }
            }
            "ask_user" -> {
                val first = args.optJSONArray("questions")?.optJSONObject(0)?.optString("question")?.trim().orEmpty()
                return if (first.isEmpty()) "向用户提问" else "向用户提问 · " + first.take(40)
            }
        }
        val command = args.optString("command")
        if (command.isNotBlank()) return command
        val path = args.optString("path")
        if (path.isNotBlank()) return path
        val url = args.optString("url")
        if (url.isNotBlank()) return url
        return call.arguments.take(200)
    }

    /** 把这一段收进已完成的过程里 */
    private fun finalizeSegment() {
        val segmentId = currentSegmentId ?: return
        val thinking = ChatThinking(
            text = liveThinking?.toString().orEmpty(),
            durationMs = liveThinkingDone,
        )
        val replyText = liveReply?.toString().orEmpty()
        val reply = if (replyText.isNotEmpty()) {
            ChatReply(text = replyText, kind = liveReplyKind)
        } else {
            null
        }
        liveBlocks.add(ChatBlock.Segment(id = segmentId, thinking = thinking, reply = reply))
        currentSegmentId = null
        dirty = true
    }

    /** 更新操作子组的内容 */
    private fun publishOps(opsId: String, items: List<ChatOp>, durationMs: Long? = null) {
        val index = liveBlocks.indexOfFirst { it is ChatBlock.Operations && it.id == opsId }
        if (index >= 0) {
            val previous = liveBlocks[index] as ChatBlock.Operations
            liveBlocks[index] = ChatBlock.Operations(
                id = opsId,
                items = items,
                durationMs = durationMs ?: previous.durationMs,
            )
        }
        dirty = true
    }

    /** Code Mode 脚本操作卡片的一行摘要 */
    private fun codeExecuteDetail(args: JSONObject): String {
        val label = args.optString("label").trim()
        if (label.isNotEmpty()) return "执行脚本 · " + label.take(40)
        val code = args.optString("code").trim()
        val firstLine = code.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return if (firstLine.isEmpty()) "执行 Code Mode 脚本" else "执行脚本 · " + firstLine.take(48)
    }

    /** 工具参数还在流式生成时，给出贴近具体操作的文件/命令摘要 */
    private fun streamingOpDetail(event: AiChatEvent.ToolCallProgress): String {
        val path = event.pathHint.trim()
        return when (event.name) {
            CodeModeTools.SEARCH -> "准备检索工具"
            CodeModeTools.DESCRIBE -> "准备查看工具说明"
            CodeModeTools.EXECUTE -> "准备执行 Code Mode 脚本"
            "write_file" -> path.ifEmpty { "准备写入文件" }
            "edit_file" -> path.ifEmpty { "准备修改文件" }
            "read_file" -> path.ifEmpty { "准备读取文件" }
            "shell" -> partialCommand(event.argumentsPreview).ifEmpty { "准备执行命令" }
            "list_tools" -> "列出容器内可用工具"
            else -> when {
                path.isNotEmpty() -> path
                else -> partialCommand(event.argumentsPreview).ifEmpty { "准备调用 " + event.name }
            }
        }
    }

    private fun partialCommand(preview: String): String {
        if (preview.isBlank()) return ""
        val match = COMMAND_PATTERN.find(preview) ?: return ""
        return match.groupValues[1]
            .replace("\\n", " ")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .trim()
            .take(200)
    }

    private fun streamingOpProgress(event: AiChatEvent.ToolCallProgress): String {
        val unit = when (event.name) {
            "write_file", "edit_file" -> "文件内容"
            "shell" -> "命令"
            CodeModeTools.EXECUTE -> "脚本"
            else -> "调用参数"
        }
        if (event.argumentsLength <= 0) return "等待模型输出" + unit + "…"
        return "正在生成" + unit + " · 已输出 " + formatCount(event.argumentsLength) + " 字符"
    }

    private fun formatCount(value: Int): String {
        val raw = value.toString()
        val builder = StringBuilder()
        raw.forEachIndexed { index, ch ->
            if (index > 0 && (raw.length - index) % 3 == 0) builder.append(',')
            builder.append(ch)
        }
        return builder.toString()
    }

    private fun publishLive() {
        val id = liveMessageId ?: return
        val blocks = liveBlocks.toMutableList()
        currentSegmentId?.let { segmentId ->
            val thinking = ChatThinking(
                text = liveThinking?.toString().orEmpty(),
                durationMs = liveThinkingDone,
            )
            val replyText = liveReply?.toString().orEmpty()
            val reply = if (replyText.isNotEmpty()) {
                ChatReply(text = replyText, kind = liveReplyKind)
            } else {
                null
            }
            blocks.add(ChatBlock.Segment(id = segmentId, thinking = thinking, reply = reply))
        }
        val updated = ChatMessage(
            id = id,
            role = ChatRole.Assistant,
            createdAt = liveCreatedAt,
            model = liveModel,
            processMs = 0L,
            stopped = false,
            blocks = blocks,
        )
        val current = _uiState.value.messages
        _uiState.value = _uiState.value.copy(
            messages = if (current.any { it.id == id }) {
                current.map { if (it.id == id) updated else it }
            } else {
                current + updated
            },
        )
    }

    /** 停止或出错时把还没跑完的操作标记为中断，避免卡片仍停在「执行中 / 等待确认」 */
    private fun closeInterruptedOps(blocks: List<ChatBlock>): List<ChatBlock> = blocks.map { block ->
        if (block !is ChatBlock.Operations) return@map block
        block.copy(
            items = block.items.map { op ->
                val waitingApproval = op.approval == ChatApproval.Pending
                val inProgress = op.state == ChatOpState.Running || op.state == ChatOpState.Generating
                if (!inProgress && !waitingApproval) return@map op
                op.copy(
                    state = ChatOpState.Failed,
                    approval = if (waitingApproval) ChatApproval.Denied else op.approval,
                    progress = "",
                    progressPercent = null,
                    output = when {
                        waitingApproval -> "已停止，未执行这次调用。"
                        op.state == ChatOpState.Generating -> "已停止，没有生成完整参数，这次调用未执行。"
                        op.output.isNotBlank() -> op.output
                        else -> "已停止，没有拿到完整结果。"
                    },
                )
            },
        )
    }

    private fun finishLive(stopped: Boolean, failure: String?) {
        ticker?.cancel()
        ticker = null
        job = null
        pendingApproval?.let { deferred ->
            if (!deferred.isCompleted) deferred.complete(false)
        }
        pendingApproval = null
        pendingToolName = null
        pendingSuspend?.let { deferred ->
            if (!deferred.isCompleted) deferred.complete(CodeSuspendDecision.ABORT)
        }
        pendingSuspend = null
        suspendTakeoverJob?.cancel()
        suspendTakeoverJob = null
        pendingQuestion?.let { deferred ->
            if (!deferred.isCompleted) deferred.complete(null)
        }
        pendingQuestion = null
        if (_uiState.value.pendingQuestion != null) {
            _uiState.value = _uiState.value.copy(pendingQuestion = null)
        }
        if (_uiState.value.pendingSuspend != null) {
            _uiState.value = _uiState.value.copy(pendingSuspend = null)
        }
        finalizeSegment()
        val id = liveMessageId
        if (id != null) {
            val current = _uiState.value
            val rawBlocks = liveBlocks.toList()
            val blocks = if (stopped || failure != null) closeInterruptedOps(rawBlocks) else rawBlocks
            val hasContent = blocks.any { block ->
                when (block) {
                    is ChatBlock.Segment -> !block.thinking?.text.isNullOrBlank() || !block.reply?.text.isNullOrBlank()
                    is ChatBlock.Operations -> block.items.isNotEmpty()
                }
            }
            val finalFailure = failure ?: if (!hasContent && !stopped) "模型没有返回内容" else null
            val messages = if (!hasContent) {
                // 还没吐出任何内容就失败、被停止或上游返回空：不要留一个空白的助手气泡
                current.messages.filterNot { it.id == id }
            } else {
                val updated = ChatMessage(
                    id = id,
                    role = ChatRole.Assistant,
                    createdAt = liveCreatedAt,
                    model = liveModel,
                    processMs = if (liveReplyStart > 0L) {
                        (liveReplyStart - liveProcessStart).coerceAtLeast(0L)
                    } else {
                        0L
                    },
                    stopped = stopped,
                    blocks = blocks,
                )
                current.messages.map { if (it.id == id) updated else it }
            }
            _uiState.value = ChatUiState(
                messages = messages,
                generating = false,
                error = finalFailure,
            )
            if (!builtIn) {
                repo.saveConversationMessages(conversationId, messages)
                if (!stopped && finalFailure == null) {
                    val assistant = messages.firstOrNull { it.id == id }
                    val assistantText = assistant?.finalReplyText()?.trim().orEmpty().ifBlank {
                        assistant?.let { fallbackReplyContext(it) }.orEmpty()
                    }
                    val userId = liveUserMessageId
                    val userText = messages.firstOrNull { it.id == userId }?.text.orEmpty()
                    val provider = liveProvider
                    if (provider != null && userText.isNotBlank() && assistantText.isNotBlank()) {
                        repo.scheduleMemoryAudit(
                            provider = provider,
                            model = liveModel,
                            userText = userText,
                            assistantText = assistantText,
                            recentContext = buildMemoryAuditContext(messages, userId),
                            workspaceId = workspaceId,
                            conversationId = conversationId,
                        )
                    }
                }
            }
        } else {
            _uiState.value = _uiState.value.copy(
                generating = false,
                error = failure ?: _uiState.value.error,
            )
        }
        liveMessageId = null
        liveUserMessageId = null
        liveProvider = null
        currentSegmentId = null
        liveThinking = null
        liveReply = null
        dirty = false
    }

    /** 没有正式回复的中断消息（停止或超限）用最近一段文字或操作摘要接上，方便「继续」时模型知道做到哪了 */
    private fun fallbackReplyContext(message: ChatMessage): String {
        val lastReply = message.blocks
            .filterIsInstance<ChatBlock.Segment>()
            .lastOrNull { !it.reply?.text.isNullOrBlank() }
            ?.reply?.text?.trim()
        if (!lastReply.isNullOrEmpty()) return lastReply
        val ops = message.blocks
            .filterIsInstance<ChatBlock.Operations>()
            .flatMap { it.items }
        if (ops.isEmpty()) return ""
        val lines = ops.takeLast(8).map { op ->
            val state = if (op.state == ChatOpState.Failed) "失败" else "完成"
            val detail = op.detail.replace('\n', ' ').take(80)
            val output = normalizeLegacyCancellationMessage(op.output).replace('\n', ' ').take(240)
            "[" + state + "] " + op.name + " " + detail + " => " + output
        }
        return "（此前执行过的操作）\n" + lines.joinToString("\n")
    }

    /** 拼出一条条历史消息：用户消息带原文，助手消息只带最后一轮正式回复 */
    private fun buildHistory(messages: List<ChatMessage>): List<ChatMessage> {
        val history = mutableListOf<ChatMessage>()
        messages.forEach { message ->
            when (message.role) {
                ChatRole.User -> history += ChatMessage(
                    id = message.id,
                    role = ChatRole.User,
                    createdAt = message.createdAt,
                    text = AttachmentActionPolicy.userPromptText(message.text, message.attachments),
                    attachments = message.attachments,
                )

                ChatRole.Assistant -> {
                    val reply = message.finalReplyText().trim().ifEmpty { fallbackReplyContext(message) }
                    if (reply.isNotEmpty()) {
                        history += ChatMessage(
                            id = message.id,
                            role = ChatRole.Assistant,
                            createdAt = message.createdAt,
                            text = reply,
                        )
                    }
                }
            }
        }
        return history
    }

    /** 给记忆审计提供最近几轮对话的简短上下文，帮助理解代词和前后文 */
    private fun buildMemoryAuditContext(messages: List<ChatMessage>, currentUserId: String?): String {
        val cut = messages.indexOfFirst { it.id == currentUserId }.let { if (it < 0) messages.size else it }
        val lines = messages.subList(0, cut)
            .filter { it.role == ChatRole.User || it.finalReplyText().isNotBlank() }
            .takeLast(4)
            .map { message ->
                val body = if (message.role == ChatRole.User) message.text else message.finalReplyText()
                val label = if (message.role == ChatRole.User) "用户：" else "助手："
                label + body.replace(Regex("\\s+"), " ").trim().take(350)
            }
        return lines.joinToString("\n").take(1400)
    }

    /** 把 Code Mode 阶段账本落到会话 scratch 目录，续跑时跳过已完成的工具调用 */
    private inner class FileCodeStageStore : CodeStageStore {
        private val dir = File(
            ScratchWorkspace.taskDir(repo.linuxEnv.workDir(workspaceId), conversationId),
            "codemode",
        )

        override fun load(stageId: String): CodeStageRecord? {
            val file = File(dir, ScratchWorkspace.safeTaskId(stageId) + ".json")
            if (!file.isFile) return null
            val root = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull() ?: return null
            return decodeStageRecord(root)
        }

        override fun save(record: CodeStageRecord) {
            runCatching {
                dir.mkdirs()
                File(dir, ScratchWorkspace.safeTaskId(record.stageId) + ".json")
                    .writeText(encodeStageRecord(record).toString(), Charsets.UTF_8)
            }
        }
    }

    private fun encodeStageRecord(record: CodeStageRecord): JSONObject {
        val entries = JSONArray()
        record.entries.forEach { entry ->
            entries.put(
                JSONObject()
                    .put("index", entry.index)
                    .put("tool", entry.tool)
                    .put("args", entry.args)
                    .put("outcome", entry.outcome)
                    .put("isError", entry.isError)
                    .put("sideEffect", entry.sideEffect),
            )
        }
        return JSONObject()
            .put("stageId", record.stageId)
            .put("scriptHash", record.scriptHash)
            .put("status", record.status)
            .put("entries", entries)
            .put("finalOutput", record.finalOutput)
            .put("updatedAt", record.updatedAt)
    }

    private fun decodeStageRecord(root: JSONObject): CodeStageRecord {
        val array = root.optJSONArray("entries") ?: JSONArray()
        val entries = (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            CodeStageEntry(
                index = item.optInt("index"),
                tool = item.optString("tool"),
                args = item.optString("args"),
                outcome = item.optString("outcome"),
                isError = item.optBoolean("isError"),
                sideEffect = item.optBoolean("sideEffect"),
            )
        }
        return CodeStageRecord(
            stageId = root.optString("stageId"),
            scriptHash = root.optString("scriptHash"),
            status = root.optString("status"),
            entries = entries,
            finalOutput = root.optString("finalOutput"),
            updatedAt = root.optLong("updatedAt"),
        )
    }

    companion object {
        private const val TOOL_LOG_TAG = "RioluAgent"
        private const val CONTEXT_COMPRESS_TOOL = "context_compress"
        private const val ASK_USER_TOOL = "ask_user"
        private const val SUSPEND_TAKEOVER_TIMEOUT_MS = 3 * 60 * 1000L
        private val COMMAND_PATTERN = Regex("\"command\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)(?:\"|$)")

        /** 一轮回答里最多允许模型来回调用工具的次数，超过后给出提示并保留过程 */
        private const val MAX_ROUNDS = 24

        /** 工厂注入 Repository 与当前对话 id，不引入 DI 框架 */
        fun factory(repo: Repository, conversationId: String): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { ChatViewModel(repo, conversationId) }
            }
    }
}
