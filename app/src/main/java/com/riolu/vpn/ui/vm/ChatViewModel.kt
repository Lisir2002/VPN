package com.riolu.vpn.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.riolu.vpn.core.model.ChatBlock
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatReply
import com.riolu.vpn.core.model.ChatReplyKind
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.model.ChatThinking
import com.riolu.vpn.core.model.activeAiChat
import com.riolu.vpn.core.model.finalReplyText
import com.riolu.vpn.data.Repository
import com.riolu.vpn.net.AiChatEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/** 聊天页状态：消息列表、是否正在生成、最近一次错误 */
data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val generating: Boolean = false,
    val error: String? = null,
)

/**
 * 聊天页 ViewModel。
 *
 * 负责把流式事件增量写进一条助手消息：思考先展开着流，正文一到就把思考收起并开始流式输出正文；
 * 增量先攒在本地字符串里，每 48ms 最多刷新一次界面，避免每个 token 都触发整页重组。
 * 生成结束后消息落盘并更新对话列表里的预览与时间；内置演示对话只读，不发请求也不落盘。
 */
class ChatViewModel(
    private val repo: Repository,
    private val conversationId: String,
) : ViewModel() {

    private val builtIn: Boolean = repo.isBuiltInConversation(conversationId)

    private val _uiState = MutableStateFlow(
        ChatUiState(messages = repo.conversationMessages(conversationId)),
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var job: Job? = null
    private var ticker: Job? = null
    private var liveMessageId: String? = null
    private var liveSegmentId: String? = null
    private var liveCreatedAt = 0L
    private var liveModel = ""
    private var liveThinkingStart = 0L
    private var liveThinkingDone = 0L
    private var liveProcessStart = 0L
    private var liveReplyStart = 0L
    private var liveThinking: StringBuilder? = null
    private var liveReply: StringBuilder? = null
    private var dirty = false

    /** 清掉上一次的错误横幅 */
    fun dismissError() {
        val state = _uiState.value
        if (state.error != null) {
            _uiState.value = state.copy(error = null)
        }
    }

    /** 发送一条用户消息并开始流式回复；没有可用供应商时只提示，不往列表里塞消息 */
    fun send(raw: String) {
        if (builtIn || _uiState.value.generating) return
        val text = raw.trim()
        if (text.isEmpty()) return
        val active = activeAiChat(repo.aiProviders.value)
        if (active == null) {
            _uiState.value = _uiState.value.copy(
                error = "还没有可用的 AI 供应商：请到「我的 → AI 供应商」添加一家、填好密钥并选好默认模型。",
            )
            return
        }
        val now = System.currentTimeMillis()
        val userMessage = ChatMessage(
            id = UUID.randomUUID().toString(),
            role = ChatRole.User,
            createdAt = now,
            text = text,
        )
        val assistantId = UUID.randomUUID().toString()
        val segmentId = UUID.randomUUID().toString()
        val placeholder = ChatMessage(
            id = assistantId,
            role = ChatRole.Assistant,
            createdAt = now,
            model = active.model,
            blocks = listOf(
                ChatBlock.Segment(
                    id = segmentId,
                    thinking = ChatThinking(text = "", durationMs = 0L),
                    reply = null,
                ),
            ),
        )
        val base = _uiState.value.messages + userMessage
        val history = buildHistory(base)
        _uiState.value = _uiState.value.copy(
            messages = base + placeholder,
            generating = true,
            error = null,
        )
        liveMessageId = assistantId
        liveSegmentId = segmentId
        liveCreatedAt = now
        liveModel = active.model
        liveThinking = StringBuilder()
        liveReply = StringBuilder()
        liveThinkingStart = now
        liveThinkingDone = 0L
        liveProcessStart = now
        liveReplyStart = 0L
        dirty = false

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
                repo.streamAiChat(active.provider, active.model, history).collect { event ->
                    when (event) {
                        is AiChatEvent.Thinking -> {
                            if (event.delta.isNotEmpty()) {
                                liveThinking?.append(event.delta)
                                dirty = true
                            }
                        }

                        is AiChatEvent.Text -> {
                            if (liveThinkingDone == 0L) {
                                liveThinkingDone = (System.currentTimeMillis() - liveThinkingStart).coerceAtLeast(1L)
                                liveReplyStart = System.currentTimeMillis()
                            }
                            if (event.delta.isNotEmpty()) {
                                liveReply?.append(event.delta)
                                dirty = true
                            }
                        }

                        AiChatEvent.Done -> dirty = true
                        is AiChatEvent.Error -> failure = event.message
                    }
                }
            } catch (error: CancellationException) {
                stopped = true
            } catch (error: Throwable) {
                failure = error.message?.takeIf { it.isNotBlank() } ?: "请求失败，请稍后重试"
            } finally {
                finishLive(stopped = stopped, failure = failure)
            }
        }
    }

    /** 停止生成：取消请求，已流出的部分保留并标记「已停止」 */
    fun stop() {
        if (!_uiState.value.generating) return
        job?.cancel()
    }

    private fun publishLive() {
        val id = liveMessageId ?: return
        val segmentId = liveSegmentId ?: return
        val thinkText = liveThinking?.toString().orEmpty()
        val replyText = liveReply?.toString().orEmpty()
        val thinking = ChatThinking(text = thinkText, durationMs = liveThinkingDone)
        val reply = if (replyText.isNotEmpty()) {
            ChatReply(text = replyText, kind = ChatReplyKind.Final)
        } else {
            null
        }
        val updated = ChatMessage(
            id = id,
            role = ChatRole.Assistant,
            createdAt = liveCreatedAt,
            model = liveModel,
            processMs = 0L,
            stopped = false,
            blocks = listOf(ChatBlock.Segment(id = segmentId, thinking = thinking, reply = reply)),
        )
        _uiState.value = _uiState.value.copy(
            messages = _uiState.value.messages.map { if (it.id == id) updated else it },
        )
    }

    private fun finishLive(stopped: Boolean, failure: String?) {
        ticker?.cancel()
        ticker = null
        job = null
        val id = liveMessageId
        val segmentId = liveSegmentId
        if (id != null && segmentId != null) {
            val thinkText = liveThinking?.toString().orEmpty()
            val replyText = liveReply?.toString().orEmpty()
            val hasContent = thinkText.isNotBlank() || replyText.isNotBlank()
            val finalFailure = failure ?: if (!hasContent && !stopped) "模型没有返回内容" else null
            val current = _uiState.value
            val messages = if (!hasContent) {
                // 还没吐出任何内容就失败、被停止或上游返回空：不要留一个空白的助手气泡
                current.messages.filterNot { it.id == id }
            } else {
                val now = System.currentTimeMillis()
                val thinking = if (thinkText.isNotBlank()) {
                    ChatThinking(
                        text = thinkText,
                        durationMs = if (liveThinkingDone > 0L) {
                            liveThinkingDone
                        } else {
                            (now - liveThinkingStart).coerceAtLeast(1L)
                        },
                    )
                } else {
                    null
                }
                val reply = if (replyText.isNotEmpty()) {
                    ChatReply(text = replyText, kind = ChatReplyKind.Final)
                } else {
                    null
                }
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
                    blocks = listOf(ChatBlock.Segment(id = segmentId, thinking = thinking, reply = reply)),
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
            }
        } else {
            _uiState.value = _uiState.value.copy(
                generating = false,
                error = failure ?: _uiState.value.error,
            )
        }
        liveMessageId = null
        liveSegmentId = null
        liveThinking = null
        liveReply = null
        dirty = false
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
                    text = message.text,
                )

                ChatRole.Assistant -> {
                    val reply = message.finalReplyText().trim()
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

    companion object {
        /** 工厂注入 Repository 与当前对话 id，不引入 DI 框架 */
        fun factory(repo: Repository, conversationId: String): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { ChatViewModel(repo, conversationId) }
            }
    }
}
