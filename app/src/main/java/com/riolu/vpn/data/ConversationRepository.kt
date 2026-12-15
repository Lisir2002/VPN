package com.riolu.vpn.data

import android.content.Context
import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/**
 * 对话列表仓储：agent 对话摘要的本地增删改与排序。
 *
 * 只落盘到本机 SharedPreferences，不随账号同步，退出登录也不会清掉；
 * 对话正文和消息收发还没做，这里先只管列表本身。
 */
class ConversationRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 当前列表，始终已按置顶与更新时间排好序 */
    val conversations = MutableStateFlow(
        ConversationCodec.sort(ConversationCodec.decode(prefs.getString(KEY_LIST, null))),
    )

    fun create(title: String? = null): AgentConversation {
        val name = title?.trim().orEmpty().ifBlank { ConversationCodec.DEFAULT_TITLE }
        val item = AgentConversation(
            id = UUID.randomUUID().toString(),
            title = name,
            updatedAt = System.currentTimeMillis(),
        )
        persist(listOf(item) + conversations.value)
        RioluLogger.i(TAG, "新建对话：$name")
        return item
    }

    fun rename(id: String, title: String) {
        val name = title.trim().ifBlank { ConversationCodec.DEFAULT_TITLE }
        val current = conversations.value
        if (current.none { it.id == id }) return
        persist(current.map { if (it.id == id) it.copy(title = name) else it })
        RioluLogger.i(TAG, "重命名对话：$name")
    }

    fun togglePin(id: String) {
        val current = conversations.value
        val target = current.firstOrNull { it.id == id } ?: return
        val pinned = !target.pinned
        persist(current.map { if (it.id == id) it.copy(pinned = pinned) else it })
        RioluLogger.i(TAG, if (pinned) "置顶对话：${target.title}" else "取消置顶：${target.title}")
    }

    fun delete(id: String) {
        val current = conversations.value
        val target = current.firstOrNull { it.id == id } ?: return
        persist(current.filterNot { it.id == id })
        RioluLogger.i(TAG, "删除对话：${target.title}")
    }

    private fun persist(list: List<AgentConversation>) {
        val sorted = ConversationCodec.sort(list)
        conversations.value = sorted
        prefs.edit().putString(KEY_LIST, ConversationCodec.encode(sorted)).apply()
    }

    private companion object {
        const val TAG = "Conversation"
        const val PREFS = "riolu_conversations"
        const val KEY_LIST = "list"
    }
}
