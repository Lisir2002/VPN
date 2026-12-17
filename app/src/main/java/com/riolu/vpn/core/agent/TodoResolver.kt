package com.riolu.vpn.core.agent

import com.riolu.vpn.core.model.ChatBlock
import com.riolu.vpn.core.model.ChatMessage
import com.riolu.vpn.core.model.ChatOp
import com.riolu.vpn.core.model.ChatOpState
import com.riolu.vpn.core.model.ChatRole

/**
 * 把聊天记录里的 todo 工具调用还原成最新的任务清单状态。
 *
 * 状态完全由已有消息推导，不新增持久化字段，因此缓存结果、历史对话和实时流式更新
 * 都走同一条路径；失败的调用不会覆盖上一份有效清单。
 */
object TodoResolver {

    /** 解析单次 todo 调用的状态；执行中可用写入参数即时预览 */
    fun stateForOp(op: ChatOp): TodoState? {
        if (op.name != TODO_TOOL_NAME || op.state == ChatOpState.Failed) return null
        if (op.state == ChatOpState.Done) {
            val fromOutput = TodoList.parseRendered(op.output)
            if (fromOutput != null) return fromOutput
        }
        return TodoList.parseWriteArgs(op.args)
    }

    /** 查找整个对话里最近一次有效的任务清单 */
    fun latest(messages: List<ChatMessage>): TodoState? {
        messages.asReversed().forEach { message ->
            message.blocks.asReversed().forEach { block ->
                if (block !is ChatBlock.Operations) return@forEach
                block.items.asReversed().forEach { op ->
                    val state = stateForOp(op)
                    if (state != null) return state
                }
            }
        }
        return null
    }

    /**
     * 输入框上方吸附组件使用的状态：
     * 新一轮任务开始、模型还没写新清单时，上一轮的已完成清单不再挂在输入框上方；
     * 未完成的清单仍会保留，方便继续任务。
     */
    fun forComposer(messages: List<ChatMessage>, generating: Boolean): TodoState? {
        val state = latest(messages) ?: return null
        if (!generating) return state
        val last = messages.lastOrNull() ?: return state
        val currentTurnHasTodo = last.role == ChatRole.Assistant && last.blocks
            .filterIsInstance<ChatBlock.Operations>()
            .flatMap { it.items }
            .any { it.name == TODO_TOOL_NAME && it.state != ChatOpState.Failed }
        if (!currentTurnHasTodo && TodoList.progress(state.items).allDone) return null
        return state
    }

    const val TODO_TOOL_NAME = "todo"
}
