package com.riolu.vpn.linux

import android.content.Context
import com.riolu.vpn.core.model.WorkspaceDefaults
import java.util.concurrent.ConcurrentHashMap

/**
 * 兜底执行面：命令直接跑在宿主进程里。
 *
 * 隔离服务连不上时用它顶上，功能不缺，只是隔离降级；
 * 界面要如实标出当前跑的是哪种模式。
 */
internal class LocalSessionHost(
    private val context: Context,
    private val store: LinuxEnvStore,
) : SessionTransport {

    private val host = LinuxEnvHost(context, store)
    private val sessions = ConcurrentHashMap<String, Local>()

    /**
     * 开一个会话。
     *
     * 事件通过 [onEvent] 回调给上层，顺序与远端一致。
     */
    fun open(
        id: String,
        argv: List<String>,
        cwd: String,
        cols: Int,
        rows: Int,
        workspaceId: String = WorkspaceDefaults.DEFAULT_ID,
        onEvent: (LinuxEvent) -> Unit,
    ): Boolean {
        val (prootArgv, env) = host.buildCommand(argv, bindProc = false, workspaceId = workspaceId)
        val envp = env.entries.map { (key, value) -> key + "=" + value }.toTypedArray()
        val started = runCatching {
            NativeExec.spawn(prootArgv.toTypedArray(), envp, cwd, cols, rows)
        }.getOrNull()
        if (started == null || started.size < 2) return false
        val local = Local(id, started[0], started[1])
        sessions[id] = local
        Thread({ pump(local, onEvent) }, "linux-env-local").start()
        return true
    }

    /** 读主端并把输出送出去 */
    private fun pump(local: Local, onEvent: (LinuxEvent) -> Unit) {
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = NativeExec.read(local.fd, buffer, 0, buffer.size, 200)
            if (read > 0) {
                onEvent(LinuxEvent.Output(buffer.copyOf(read)))
            } else if (read == -2) {
                onEvent(LinuxEvent.Exit(NativeExec.waitFor(local.pid)))
                break
            } else if (read == -1) {
                continue
            } else {
                break
            }
        }
        sessions.remove(local.id)
        NativeExec.closeFd(local.fd)
    }

    override fun write(id: String, data: ByteArray) {
        val local = sessions[id] ?: return
        var offset = 0
        while (offset < data.size) {
            val written = NativeExec.write(local.fd, data, offset, data.size - offset)
            if (written <= 0) break
            offset += written
        }
    }

    override fun resize(id: String, cols: Int, rows: Int) {
        val local = sessions[id] ?: return
        NativeExec.resize(local.fd, cols, rows)
    }

    override fun close(id: String) {
        val local = sessions.remove(id) ?: return
        runCatching { NativeExec.signal(local.pid, 15) }
        runCatching { NativeExec.closeFd(local.fd) }
    }

    private class Local(
        val id: String,
        val pid: Int,
        val fd: Int,
    )
}
