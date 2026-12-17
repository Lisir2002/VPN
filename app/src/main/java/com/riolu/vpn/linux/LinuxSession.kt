package com.riolu.vpn.linux

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeoutOrNull

/** 会话里发生的事 */
sealed interface LinuxEvent {
    /** 有一段输出 */
    data class Output(val bytes: ByteArray) : LinuxEvent

    /** 程序退出了 */
    data class Exit(val code: Int) : LinuxEvent

    /** 出问题了 */
    data class Failure(val message: String) : LinuxEvent
}

/**
 * 环境里的一个会话。
 *
 * 终端页与命令执行共用这一套：写入走 stdin，输出从事件流里读，
 * 结束时带上退出码。
 *
 * 输出缓冲全部有上限：供命令执行取回的文本最多攒 [MAX_CAPTURE_CHARS] 个字符，
 * 事件通道容量有限，消费端跟不上时丢弃最早的一条输出，
 * 避免一次大输出把主进程内存撑爆。
 */
class LinuxSession internal constructor(
    val id: String,
    private val transport: SessionTransport,
    /** 这个会话跑在哪里：隔离进程还是宿主进程 */
    val mode: String = MODE_ISOLATED,
    /** 是否把输出同时攒成一份文本，供 waitFor 取回 */
    private val capture: Boolean = true,
) {

    /*
     * 事件放进有界通道而不是 SharedFlow：
     * 会话刚开时 shell 的启动输出就在路上，订阅者还没来得及收集，
     * 共享流没订阅时会直接丢掉这些事件，终端就会停在空屏。
     */
    private val eventChannel = Channel<LinuxEvent>(EVENT_BUFFER_CAPACITY)
    val events: Flow<LinuxEvent> = eventChannel.receiveAsFlow()

    private val finished = CompletableDeferred<Int>()
    private val collected = StringBuilder()
    private var truncated = false

    /** 往会话里写一段输入 */
    fun write(data: ByteArray) {
        transport.write(id, data)
    }

    /** 改终端尺寸 */
    fun resize(cols: Int, rows: Int) {
        transport.resize(id, cols, rows)
    }

    /** 关掉会话 */
    fun close() {
        eventChannel.close()
        transport.close(id)
    }

    /** 内部：把服务推来的事件分发出去 */
    internal fun deliver(event: LinuxEvent) {
        when (event) {
            is LinuxEvent.Output -> {
                if (capture) appendBounded(event.bytes)
                enqueue(event)
            }

            is LinuxEvent.Exit -> {
                finished.complete(event.code)
                eventChannel.trySend(event)
                eventChannel.close()
            }

            is LinuxEvent.Failure -> {
                finished.complete(-1)
                eventChannel.trySend(event)
                eventChannel.close()
            }
        }
    }

    /** 攒取回文本时只保留前面的内容，超出上限后写一句省略提示 */
    private fun appendBounded(bytes: ByteArray) {
        synchronized(collected) {
            if (truncated) return
            val text = String(bytes, Charsets.UTF_8)
            val remaining = MAX_CAPTURE_CHARS - collected.length
            if (text.length <= remaining) {
                collected.append(text)
            } else {
                if (remaining > 0) collected.append(text, 0, remaining)
                collected.append(TRUNCATED_NOTICE)
                truncated = true
            }
        }
    }

    /** 放事件：通道满了就丢掉最旧的一条，保证写入方永远不被卡住 */
    private fun enqueue(event: LinuxEvent) {
        if (eventChannel.trySend(event).isSuccess) return
        eventChannel.tryReceive()
        eventChannel.trySend(event)
    }

    /**
     * 等这次执行结束并收下输出。
     *
     * 超时按失败处理：把会话关掉，避免命令赖着不走。
     */
    suspend fun waitFor(timeoutMs: Long): RunResult {
        val code = withTimeoutOrNull(timeoutMs) { finished.await() }
        if (code == null) {
            transport.close(id)
        }
        val (text, cut) = synchronized(collected) { collected.toString() to truncated }
        return RunResult(text, code ?: -1, cut)
    }

    companion object {
        /** 跑在隔离进程里的会话 */
        const val MODE_ISOLATED = "isolated"

        /** 退回宿主进程执行的会话 */
        const val MODE_LOCAL = "local"

        /** 单次命令输出最多攒多少字符，供工具结果截断使用 */
        const val MAX_CAPTURE_CHARS = 64 * 1024

        /** 事件通道容量：按 8KB 读块估算最多缓存的输出量 */
        private const val EVENT_BUFFER_CAPACITY = 256

        private const val TRUNCATED_NOTICE = "\n…（输出过长，后续内容已省略）\n"
    }
}