package com.riolu.vpn.data

import android.content.Context
import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/**
 * 对话列表仓储：agent 对话摘要的本地增删改、置顶与手动排序。
 *
 * 只落盘到本机 SharedPreferences，不随账号同步，退出登录也不会清掉；
 * 对话正文和消息收发在对话页里做，这里先只管列表本身。
 */
class ConversationRepository(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 当前列表，始终已按置顶分组与手动顺序排好 */
    val conversations = MutableStateFlow(
        ConversationCodec.sort(ConversationCodec.decode(prefs.getString(KEY_LIST, null))),
    )

    fun create(title: String? = null): AgentConversation {
        val name = title?.trim().orEmpty().ifBlank { ConversationCodec.DEFAULT_TITLE }
        val current = conversations.value
        val item = AgentConversation(
            id = UUID.randomUUID().toString(),
            title = name,
            updatedAt = System.currentTimeMillis(),
            order = topOrder(current, pinned = false),
        )
        persist(listOf(item) + current)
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

    /** 置顶与取消置顶：切到目标分组后放到该组最上面 */
    fun togglePin(id: String) {
        val current = conversations.value
        val target = current.firstOrNull { it.id == id } ?: return
        val pinned = !target.pinned
        val order = topOrder(current.filterNot { it.id == id }, pinned)
        persist(
            current.map {
                if (it.id == id) it.copy(pinned = pinned, order = order) else it
            },
        )
        RioluLogger.i(TAG, if (pinned) "置顶对话：${target.title}" else "取消置顶：${target.title}")
    }

    fun delete(id: String) {
        val current = conversations.value
        val target = current.firstOrNull { it.id == id } ?: return
        persist(current.filterNot { it.id == id })
        RioluLogger.i(TAG, "删除对话：${target.title}")
    }

    /** 按界面上的最终顺序落盘，仅调整手动顺序，不动置顶与时间 */
    fun reorder(orderedIds: List<String>) {
        if (orderedIds.isEmpty()) return
        persist(ConversationCodec.reorder(conversations.value, orderedIds))
        RioluLogger.i(TAG, "调整对话顺序：${orderedIds.size} 条")
    }

    /** 目标分组的顶部序号：取该组最小 order 再往前一位，空组从 0 开始 */
    private fun topOrder(current: List<AgentConversation>, pinned: Boolean): Long {
        val min = current.filter { it.pinned == pinned }.minOfOrNull { it.order } ?: return 0L
        return min - 1L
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
