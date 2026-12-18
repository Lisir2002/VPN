package com.riolu.vpn.core.model

/** 聊天消息的发送方 */
enum class ChatRole { User, Assistant }

/** 回复是过程里的中间说明，还是最终正式回复 */
enum class ChatReplyKind { Intermediate, Final }

/** 操作子组里一项操作的类别 */
enum class ChatOpKind(val label: String) {
    Tool("工具"),
    Skill("技能"),
    Plugin("插件"),
}

/** 操作项的执行状态 */
enum class ChatOpState { Generating, Running, Done, Failed }

/**
 * 一段思考：文字与用时。流式输出期间文字逐步追加，结束后补上用时；
 * 它总是和同一轮产出的回复成对出现，不单独拆出去。
 */
data class ChatThinking(
    val text: String = "",
    val durationMs: Long = 0L,
)

/**
 * 一段回复：中间回复会引出后续操作，正式回复是最终交出的答案。
 */
data class ChatReply(
    val text: String = "",
    val kind: ChatReplyKind = ChatReplyKind.Intermediate,
)

/** 工具调用的确认状态：null 表示这类工具不需要用户点头 */
enum class ChatApproval { Pending, Allowed, Denied }

/**
 * 工具、技能或插件的一次调用记录。
 *
 * 除了名字与状态，还记下这次调用的参数原文、执行输出、退出码与耗时，
 * 方便在时间线上回看模型到底做了什么。
 */
data class ChatOp(
    val id: String,
    val kind: ChatOpKind = ChatOpKind.Tool,
    val name: String = "",
    val detail: String = "",
    val state: ChatOpState = ChatOpState.Done,
    val args: String = "",
    val output: String = "",
    /** 流式生成参数或执行过程中的实时进度说明，例如已生成字符数或安装阶段 */
    val progress: String = "",
    /** 可确定百分比时的实时进度，例如软件包下载安装进度 */
    val progressPercent: Int? = null,
    val exitCode: Int? = null,
    val durationMs: Long = 0L,
    val approval: ChatApproval? = null,
)

/**
 * 助手一轮回答里按时间线排列的节点。
 *
 * Segment 把「同一轮的思考 + 它对应的回复」绑成一个不可拆的成对单元；
 * Operations 是夹在两段中间回复之间的一组操作，界面上会单独做子折叠。
 */
sealed interface ChatBlock {

    data class Segment(
        val id: String,
        val thinking: ChatThinking? = null,
        val reply: ChatReply? = null,
    ) : ChatBlock

    data class Operations(
        val id: String,
        val items: List<ChatOp> = emptyList(),
        val durationMs: Long = 0L,
    ) : ChatBlock
}

/**
 * 一条聊天消息。
 *
 * 用户消息用 [text]；助手消息用 [blocks] 记录整轮过程，[processMs] 是正式回复开始前
 * 那一段处理过程的用时，[stopped] 表示生成被用户中途取消。
 */
data class ChatMessage(
    val id: String,
    val role: ChatRole,
    val createdAt: Long = 0L,
    val text: String = "",
    val attachments: List<ChatAttachment> = emptyList(),
    val blocks: List<ChatBlock> = emptyList(),
    val model: String = "",
    val processMs: Long = 0L,
    val stopped: Boolean = false,
)

/** 随一条消息一起发送的附件引用：记录收件箱编号与基础元信息，正文副本经附件工具读取 */
data class ChatAttachment(
    val id: String,
    val originalName: String,
    val mainType: String,
    val mime: String,
    val size: Long = 0L,
    val status: String = "",
)

/** 助手这一轮最终交出的正文：取最后一段正式回复；用户消息直接取 text */
fun ChatMessage.finalReplyText(): String = when (role) {
    ChatRole.User -> text
    ChatRole.Assistant -> blocks
        .filterIsInstance<ChatBlock.Segment>()
        .lastOrNull { it.reply?.kind == ChatReplyKind.Final }
        ?.reply?.text
        .orEmpty()
}

/** 聊天当前固定使用的模型：第一家已启用且选好默认模型的供应商 */
data class ActiveAiChat(
    val provider: AiProvider,
    val model: String,
)

/** 按供应商列表顺序挑出第一家可用的，没有可用配置时返回 null */
fun activeAiChat(providers: List<AiProvider>): ActiveAiChat? {
    val provider = providers.firstOrNull { it.enabled && it.defaultModel.isNotBlank() } ?: return null
    return ActiveAiChat(provider = provider, model = provider.defaultModel.trim())
}
