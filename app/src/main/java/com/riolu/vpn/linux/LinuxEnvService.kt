package com.riolu.vpn.linux

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 独立进程里的 Linux 环境服务。
 *
 * 注意：这里只是 android:process=":linux" 的独立进程，与应用主进程共享同一 UID，
 * 并不是 uid 隔离沙箱，也不是安全边界。它只用于把终端/Linux 环境与主进程的崩溃和
 * 阻塞隔开；guest 内命令仍以应用身份运行，安全约束依赖 proot 路径映射与 seccomp。
 * 主进程把命令行送进来，这里负责起进程、收输出，再把输出推回去。
 */
class LinuxEnvService : Service() {

    private val sessions = ConcurrentHashMap<String, Running>()

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            return try {
                when (code) {
                    LinuxEnvBinder.CODE_OPEN -> {
                        handleOpen(data)
                        true
                    }

                    LinuxEnvBinder.CODE_WRITE -> {
                        handleWrite(data)
                        true
                    }

                    LinuxEnvBinder.CODE_RESIZE -> {
                        handleResize(data)
                        true
                    }

                    LinuxEnvBinder.CODE_CLOSE -> {
                        handleClose(data)
                        true
                    }

                    LinuxEnvBinder.CODE_PROBE -> {
                        handleProbe(data, reply)
                        true
                    }

                    else -> super.onTransact(code, data, reply, flags)
                }
            } catch (error: Throwable) {
                // 客户端发来的数据不完整时不要把服务带崩
                true
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        closeAll()
        return true
    }

    override fun onDestroy() {
        closeAll()
        super.onDestroy()
    }

    /** 起一个进程，把主端描述符留着读写 */
    private fun handleOpen(data: Parcel) {
        val id = data.readString().orEmpty()
        val argv = data.createStringArray()?.toList() ?: emptyList()
        val envCount = data.readInt()
        val env = mutableMapOf<String, String>()
        repeat(envCount) {
            env[data.readString().orEmpty()] = data.readString().orEmpty()
        }
        val cwd = data.readString().orEmpty()
        val cols = data.readInt()
        val rows = data.readInt()
        val callback = data.readStrongBinder() ?: return
        if (id.isEmpty() || argv.isEmpty()) return
        val envp = env.entries.map { (key, value) -> key + "=" + value }.toTypedArray()
        val started = try {
            NativeExec.spawn(argv.toTypedArray(), envp, cwd, cols, rows)
        } catch (error: Throwable) {
            Log.w("LinuxEnvService", "启动会话异常", error)
            send(callback, id, LinuxEnvBinder.EVENT_FAILURE, "启动失败：" + (error.message ?: "未知原因"))
            return
        }
        if (started == null || started.size < 2) {
            Log.w("LinuxEnvService", "启动失败：无法创建本地进程，nativeLoaded=" + NativeExec.loaded)
            send(callback, id, LinuxEnvBinder.EVENT_FAILURE, "启动失败：无法创建本地进程")
            return
        }
        val running = Running(id, started[0], started[1], callback)
        sessions[id] = running
        Log.i("LinuxEnvService", "会话已启动 pid=" + running.pid + " argv=" + argv.firstOrNull())
        Thread({ pump(running) }, "linux-env-reader").start()
    }

    /** 往会话的标准输入写数据 */
    private fun handleWrite(data: Parcel) {
        val id = data.readString().orEmpty()
        val bytes = data.createByteArray() ?: return
        val running = sessions[id] ?: return
        var offset = 0
        while (offset < bytes.size) {
            val written = NativeExec.write(running.fd, bytes, offset, bytes.size - offset)
            if (written <= 0) break
            offset += written
        }
    }

    /** 检查指定路径在当前进程身份下能不能读写 */
    private fun handleProbe(data: Parcel, reply: Parcel?) {
        val readPaths = data.createStringArray() ?: emptyArray()
        val writePaths = data.createStringArray() ?: emptyArray()
        val readable = readPaths.all { File(it).canRead() }
        val writable = writePaths.all { File(it).canWrite() }
        reply?.writeInt(if (readable && writable) 1 else 0)
    }

    /** 改终端尺寸 */
    private fun handleResize(data: Parcel) {
        val id = data.readString().orEmpty()
        val cols = data.readInt()
        val rows = data.readInt()
        val running = sessions[id] ?: return
        NativeExec.resize(running.fd, cols, rows)
    }

    /** 关掉会话 */
    private fun handleClose(data: Parcel) {
        val id = data.readString().orEmpty()
        closeSession(id)
    }

    /**
     * 读主端并把输出推回主进程。
     *
     * 读到流末尾说明程序退出了，这时取退出码通知主进程。
     */
    private fun pump(running: Running) {
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = NativeExec.read(running.fd, buffer, 0, buffer.size, 200)
            if (read > 0) {
                send(running.callback, running.id, LinuxEnvBinder.EVENT_OUTPUT, buffer.copyOf(read))
            } else if (read == -2) {
                val code = NativeExec.waitFor(running.pid)
                Log.i("LinuxEnvService", "会话结束 id=" + running.id + " exit=" + code)
                send(running.callback, running.id, LinuxEnvBinder.EVENT_EXIT, code)
                break
            } else if (read == -1) {
                // 只是暂时没有数据，继续等
                continue
            } else {
                break
            }
        }
        sessions.remove(running.id)
        NativeExec.closeFd(running.fd)
    }

    /** 把事件推回主进程 */
    private fun send(callback: IBinder, id: String, kind: Int, payload: Any) {
        val parcel = Parcel.obtain()
        try {
            parcel.writeString(id)
            parcel.writeInt(kind)
            when (kind) {
                LinuxEnvBinder.EVENT_OUTPUT -> parcel.writeByteArray(payload as ByteArray)
                LinuxEnvBinder.EVENT_EXIT -> parcel.writeInt(payload as Int)
                else -> parcel.writeString(payload.toString())
            }
            callback.transact(LinuxEnvBinder.CODE_EVENT, parcel, null, 0)
        } catch (error: Throwable) {
            // 主进程已经走了，推不出去就算了
        } finally {
            parcel.recycle()
        }
    }

    private fun closeSession(id: String) {
        val running = sessions.remove(id) ?: return
        runCatching { NativeExec.signal(running.pid, 15) }
        runCatching { NativeExec.closeFd(running.fd) }
    }

    private fun closeAll() {
        sessions.keys.toList().forEach { closeSession(it) }
    }

    /** 一个正在跑的会话 */
    private class Running(
        val id: String,
        val pid: Int,
        val fd: Int,
        val callback: IBinder,
    )
}
