package com.riolu.vpn.linux

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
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
 */
class LinuxSession internal constructor(
    val id: String,
    private val client: LinuxEnvClient,
) {

    private val _events = MutableSharedFlow<LinuxEvent>(extraBufferCapacity = 512)
    val events: SharedFlow<LinuxEvent> = _events.asSharedFlow()

    private val finished = CompletableDeferred<Int>()
    private val collected = StringBuilder()

    /** 往会话里写一段输入 */
    fun write(data: ByteArray) {
        client.write(id, data)
    }

    /** 改终端尺寸 */
    fun resize(cols: Int, rows: Int) {
        client.resize(id, cols, rows)
    }

    /** 关掉会话 */
    fun close() {
        client.close(id)
    }

    /** 内部：把服务推来的事件分发出去 */
    internal fun deliver(event: LinuxEvent) {
        when (event) {
            is LinuxEvent.Output -> {
                synchronized(collected) {
                    collected.append(String(event.bytes, Charsets.UTF_8))
                }
                _events.tryEmit(event)
            }

            is LinuxEvent.Exit -> {
                finished.complete(event.code)
                _events.tryEmit(event)
            }

            is LinuxEvent.Failure -> {
                finished.complete(-1)
                _events.tryEmit(event)
            }
        }
    }

    /**
     * 等这次执行结束并收下输出。
     *
     * 超时按失败处理：把会话关掉，避免命令赖着不走。
     */
    suspend fun waitFor(timeoutMs: Long): RunResult {
        val code = withTimeoutOrNull(timeoutMs) { finished.await() }
        if (code == null) {
            client.close(id)
        }
        val text = synchronized(collected) { collected.toString() }
        return RunResult(text, code ?: -1)
    }
}
