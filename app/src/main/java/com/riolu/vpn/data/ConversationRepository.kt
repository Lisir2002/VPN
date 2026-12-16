package com.riolu.vpn.data

import android.content.Context
import com.riolu.vpn.core.model.AgentConversation
import com.riolu.vpn.core.model.ChatBlock
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatRole
import com.riolu.vpn.core.model.ConversationContextSummary
import com.riolu.vpn.core.model.DemoConversation
import com.riolu.vpn.core.model.finalReplyText
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 对话列表与聊天消息仓储。
 *
 * 对话摘要与消息由 [SecretStore] 加密后落盘到本机，不随账号同步，退出登录也不会清掉。
 * 内置演示对话硬编码在 [DemoConversation] 里，始终排在列表最前，不落盘、
 * 不能重命名、置顶、删除或拖动；普通对话删除时会把它的消息一起删掉。
 */
class ConversationRepository(context: Context, private val store: SecretStore) {

    /** 旧版本明文保存的对话数据，首次读取时迁移进加密存储并清掉明文 */
    private val legacyListPrefs = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
    private val legacyMessagePrefs = context.getSharedPreferences(LEGACY_PREFS_MESSAGES, Context.MODE_PRIVATE)
    private val loaded = ConversationCodec.decode(readEncrypted(KEY_LIST, legacyListPrefs))
        .filterNot { it.builtIn || it.id == DemoConversation.ID }
    private var stored = loaded

    /** 当前列表：内置演示对话永远在最前，其余按置顶分组与手动顺序排好 */
    val conversations = MutableStateFlow(withBuiltIn(loaded))

    init {
        val raw = ConversationCodec.decode(readEncrypted(KEY_LIST, legacyListPrefs))
        if (raw.size != stored.size) {
            store.put(KEY_LIST, ConversationCodec.encode(stored))
        }
        migrateLegacyMessages()
    }

    /** 先读加密存储；没有时把旧明文迁移过来并清理 */
    private fun readEncrypted(key: String, legacy: android.content.SharedPreferences): String? {
        store.get(key)?.let { return it }
        val plain = legacy.getString(key, null) ?: return null
        store.put(key, plain)
        legacy.edit().remove(key).apply()
        return plain
    }

    /** 把旧版本留下的全部明文消息迁移进加密存储 */
    private fun migrateLegacyMessages() {
        val all = legacyMessagePrefs.all
        if (all.isEmpty()) return
        all.forEach { (key, value) ->
            if (value is String && store.get(key) == null) {
                store.put(key, value)
            }
        }
        legacyMessagePrefs.edit().clear().apply()
    }

    private fun withBuiltIn(list: List<AgentConversation>): List<AgentConversation> =
        listOf(DemoConversation.conversation) + ConversationCodec.sort(list)

    fun isBuiltIn(id: String): Boolean = id == DemoConversation.ID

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
        if (isBuiltIn(id)) return
        val name = title.trim().ifBlank { ConversationCodec.DEFAULT_TITLE }
        val current = conversations.value
        if (current.none { it.id == id }) return
        persist(current.map { if (it.id == id) it.copy(title = name) else it })
        RioluLogger.i(TAG, "重命名对话：$name")
    }

    /** 置顶与取消置顶：切到目标分组后放到该组最上面 */
    fun togglePin(id: String) {
        if (isBuiltIn(id)) return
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
        if (isBuiltIn(id)) return
        val current = conversations.value
        val target = current.firstOrNull { it.id == id } ?: return
        persist(current.filterNot { it.id == id })
        store.remove(messageKey(id))
        store.remove(summaryKey(id))
        RioluLogger.i(TAG, "删除对话：${target.title}")
    }

    /** 按界面上的最终顺序落盘，仅调整手动顺序，不动置顶与时间 */
    fun reorder(orderedIds: List<String>) {
        if (orderedIds.isEmpty()) return
        val ids = orderedIds.filterNot { it == DemoConversation.ID }
        if (ids.isEmpty()) return
        persist(ConversationCodec.reorder(conversations.value, ids))
        RioluLogger.i(TAG, "调整对话顺序：${ids.size} 条")
    }

    // —— 聊天消息 ——

    /** 读取某个对话的消息；内置演示对话返回硬编码内容，不读本地存储 */
    fun messages(id: String): List<ChatMessage> {
        if (isBuiltIn(id)) return DemoConversation.messages
        return ChatCodec.decode(readEncrypted(messageKey(id), legacyMessagePrefs))
    }

    /** 保存某个对话的消息，同时把列表里的预览与更新时间刷新成最后一条内容 */
    fun saveMessages(id: String, messages: List<ChatMessage>) {
        if (isBuiltIn(id)) return
        store.put(messageKey(id), ChatCodec.encode(messages))
        val preview = previewOf(messages)
        val current = conversations.value
        if (current.none { it.id == id }) return
        persist(
            current.map {
                if (it.id == id) {
                    it.copy(preview = preview, updatedAt = System.currentTimeMillis())
                } else {
                    it
                }
            },
        )
    }

    /** 清空某个对话的消息（留给后续清空记录用） */
    fun clearMessages(id: String) {
        if (isBuiltIn(id)) return
        store.remove(messageKey(id))
        store.remove(summaryKey(id))
    }

    // —— 上下文压缩摘要 ——

    /** 读取某个对话的上下文摘要；没有压缩过返回 null */
    fun contextSummary(id: String): ConversationContextSummary? {
        if (isBuiltIn(id)) return null
        val raw = store.get(summaryKey(id)) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            val text = obj.optString("text")
            if (text.isBlank()) return@runCatching null
            val ids = mutableListOf<String>()
            obj.optJSONArray("coveredIds")?.let { array ->
                for (index in 0 until array.length()) {
                    val value = array.optString(index)
                    if (value.isNotEmpty()) ids += value
                }
            }
            if (ids.isEmpty()) return@runCatching null
            ConversationContextSummary(
                text = text,
                coveredIds = ids,
                updatedAt = obj.optLong("updatedAt", 0L),
                originalTokens = obj.optInt("originalTokens", 0),
                compressedTokens = obj.optInt("compressedTokens", 0),
            )
        }.getOrNull()
    }

    fun saveContextSummary(id: String, summary: ConversationContextSummary) {
        if (isBuiltIn(id)) return
        val json = JSONObject().apply {
            put("text", summary.text)
            put("coveredIds", JSONArray().apply { summary.coveredIds.forEach { put(it) } })
            put("updatedAt", summary.updatedAt)
            put("originalTokens", summary.originalTokens)
            put("compressedTokens", summary.compressedTokens)
        }.toString()
        store.put(summaryKey(id), json)
    }

    fun clearContextSummary(id: String) {
        if (isBuiltIn(id)) return
        store.remove(summaryKey(id))
    }

    private fun messageKey(id: String): String = "messages_$id"
    private fun summaryKey(id: String): String = "context_summary_$id"

    private fun previewOf(messages: List<ChatMessage>): String {
        val last = messages.lastOrNull() ?: return ""
        val raw = when (last.role) {
            ChatRole.User -> last.text
            ChatRole.Assistant -> last.finalReplyText().ifBlank {
                last.blocks.filterIsInstance<ChatBlock.Segment>().lastOrNull()?.let { segment ->
                    segment.reply?.text?.ifBlank { segment.thinking?.text }
                        ?: segment.thinking?.text
                }.orEmpty()
            }
        }
        val cleaned = raw
            .replace("```", " ")
            .replace("$$", " ")
            .replace(Regex("[#>*`_]"), "")
            .replace('$', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.take(60)
    }

    /** 目标分组的顶部序号：取该组最小 order 再往前一位，空组从 0 开始；内置演示不参与 */
    private fun topOrder(current: List<AgentConversation>, pinned: Boolean): Long {
        val min = current
            .filter { !it.builtIn && it.pinned == pinned }
            .minOfOrNull { it.order }
            ?: return 0L
        return min - 1L
    }

    private fun persist(list: List<AgentConversation>) {
        val users = list.filterNot { it.builtIn || it.id == DemoConversation.ID }
        stored = users
        conversations.value = withBuiltIn(users)
        store.put(KEY_LIST, ConversationCodec.encode(users))
    }

    private companion object {
        const val TAG = "Conversation"
        const val LEGACY_PREFS = "riolu_conversations"
        const val LEGACY_PREFS_MESSAGES = "riolu_conversation_messages"
        const val KEY_LIST = "conv_list"
    }
}
