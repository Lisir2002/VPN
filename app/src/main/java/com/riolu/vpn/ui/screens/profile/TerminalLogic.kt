package com.riolu.vpn.ui.screens.profile

/** 终端标签的界面状态 */
internal sealed interface TerminalPhase {
    data object Starting : TerminalPhase
    data object Running : TerminalPhase
    data class Ended(val code: Int) : TerminalPhase
    data class Failed(val message: String) : TerminalPhase
    data object NeedInstall : TerminalPhase
}

/** 终端快捷栏的粘滞修饰键 */
internal enum class TerminalModifier(val label: String) {
    NONE(""),
    CTRL("CTRL"),
    ALT("ALT"),
}

/** 快捷栏按键执行的动作类型 */
internal enum class TerminalKeyAction {
    SEND,
    MODIFIER,
    HISTORY_PREV,
    HISTORY_NEXT,
    PASTE,
    CLEAR,
}

/** 一个快捷栏按键定义 */
internal data class TerminalQuickKey(
    val label: String,
    val sequence: String = "",
    val modifier: TerminalModifier? = null,
    val action: TerminalKeyAction = TerminalKeyAction.SEND,
)

/**
 * 终端按键、修饰键与发送内容的纯逻辑，便于单测覆盖。
 *
 * 快捷栏直接向 PTY 发送控制序列；输入条则整行发送，并在粘滞修饰键
 * 处于按下状态且输入为单个字符时转换成对应的控制序列或 ESC 前缀序列。
 */
internal object TerminalKeyLogic {

    val baseKeys: List<TerminalQuickKey> = listOf(
        TerminalQuickKey("ESC", "\u001b"),
        TerminalQuickKey("TAB", "\t"),
        TerminalQuickKey("CTRL", modifier = TerminalModifier.CTRL, action = TerminalKeyAction.MODIFIER),
        TerminalQuickKey("ALT", modifier = TerminalModifier.ALT, action = TerminalKeyAction.MODIFIER),
        TerminalQuickKey("←", "\u001b[D"),
        TerminalQuickKey("↑", "\u001b[A"),
        TerminalQuickKey("↓", "\u001b[B"),
        TerminalQuickKey("→", "\u001b[C"),
        TerminalQuickKey("CTRL-C", "\u0003"),
        TerminalQuickKey("CTRL-D", "\u0004"),
        TerminalQuickKey("-", "-"),
        TerminalQuickKey("/", "/"),
        TerminalQuickKey("|", "|"),
        TerminalQuickKey("~", "~"),
        TerminalQuickKey("历史↑", action = TerminalKeyAction.HISTORY_PREV),
        TerminalQuickKey("历史↓", action = TerminalKeyAction.HISTORY_NEXT),
        TerminalQuickKey("粘贴", action = TerminalKeyAction.PASTE),
        TerminalQuickKey("清屏", action = TerminalKeyAction.CLEAR),
    )

    /** 修饰键按下后临时展示的可组合按键 */
    fun modifierKeys(modifier: TerminalModifier): List<TerminalQuickKey> = when (modifier) {
        TerminalModifier.NONE -> emptyList()
        TerminalModifier.CTRL -> listOf("C", "D", "Z", "L", "A", "E", "U", "R", "K").map { letter ->
            TerminalQuickKey(letter, controlSequence(letter.single()).orEmpty())
        }
        TerminalModifier.ALT -> listOf("B" to "b", "F" to "f", "D" to "d", "." to ".", "~" to "~").map { (label, char) ->
            TerminalQuickKey(label, "\u001b$char")
        }
    }

    /** 单个字符对应的 Ctrl 组合序列；不是可组合字符时返回 null */
    fun controlSequence(char: Char): String? {
        val lower = char.lowercaseChar()
        if (lower in 'a'..'z') {
            return (lower.code - 'a'.code + 1).toChar().toString()
        }
        return when (char) {
            '@' -> "\u0000"
            '[' -> "\u001b"
            '\\' -> "\u001c"
            ']' -> "\u001d"
            '^' -> "\u001e"
            '_' -> "\u001f"
            else -> null
        }
    }

    /** 把输入文本按当前粘滞修饰键转换；多字符输入不强行改写 */
    fun transform(text: String, modifier: TerminalModifier): String? = when (modifier) {
        TerminalModifier.NONE -> text
        TerminalModifier.CTRL -> text.singleOrNull()?.let(::controlSequence)
        TerminalModifier.ALT -> text.singleOrNull()?.let { "\u001b$it" }
    }

    /** 多行输入统一换行符，并在末尾追加回车送到 PTY */
    fun commandPayload(line: String): String {
        val normalized = line.replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\r")
        return normalized + "\r"
    }

    /** 输入条一次发送的完整字节序列；修饰键成功转换时直接发送控制序列，不再追加回车 */
    fun sendPayload(line: String, modifier: TerminalModifier): String {
        if (modifier == TerminalModifier.NONE) return commandPayload(line)
        return transform(line, modifier) ?: commandPayload(line)
    }
}

/** 每个标签独立维护的命令历史，支持上下键回看并恢复未发送的草稿 */
internal class TerminalCommandHistory(private val limit: Int = 100) {

    private val entries = ArrayList<String>()
    private var index = -1
    private var draft = ""

    fun add(command: String) {
        val normalized = command.trimEnd()
        if (normalized.isBlank()) {
            reset()
            return
        }
        if (entries.lastOrNull() == normalized) {
            reset()
            return
        }
        entries.add(normalized)
        while (entries.size > limit) {
            entries.removeAt(0)
        }
        reset()
    }

    fun previous(current: String): String? {
        if (entries.isEmpty()) return null
        if (index == -1) {
            draft = current
            index = entries.lastIndex
        } else if (index > 0) {
            index -= 1
        }
        return entries.getOrNull(index)
    }

    fun next(): String? {
        if (index == -1) return null
        if (index < entries.lastIndex) {
            index += 1
            return entries.getOrNull(index)
        }
        index = -1
        return draft
    }

    fun reset() {
        index = -1
        draft = ""
    }

    fun size(): Int = entries.size
}

/** 标签命名与关闭后的活动标签选择 */
internal object TerminalTabLogic {

    fun title(number: Int): String = "term-$number"

    /**
     * 关闭某个标签后应激活的标签：
     * 关闭非活动标签时保持当前活动标签；关闭活动标签时优先选右侧相邻标签，否则选左侧。
     */
    fun activeAfterClose(ids: List<String>, closedId: String, currentActive: String): String? {
        val remaining = ids.filter { it != closedId }
        if (remaining.isEmpty()) return null
        if (currentActive != closedId && currentActive in remaining) return currentActive
        val closedIndex = ids.indexOf(closedId).coerceAtLeast(0)
        return remaining.getOrNull(closedIndex) ?: remaining.last()
    }
}
