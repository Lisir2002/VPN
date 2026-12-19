package com.riolu.vpn.linux

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 主进程侧的隔离服务客户端。
 *
 * 绑定隔离进程里的 [LinuxEnvService]，把命令送进去、把输出收回来。
 * 会话本身跑在隔离进程里，主进程只拿到输入输出。
 */
class LinuxEnvClient(private val context: Context) : SessionTransport {

    @Volatile
    private var binder: IBinder? = null
    private var connected = CompletableDeferred<IBinder>()
    @Volatile
    private var binding = false
    private val lock = Any()
    private val counter = AtomicLong(0L)
    private val sessions = ConcurrentHashMap<String, LinuxSession>()

    /** 服务把输出推回来时走这里 */
    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != LinuxEnvBinder.CODE_EVENT) return super.onTransact(code, data, reply, flags)
            val id = data.readString().orEmpty()
            val kind = data.readInt()
            when (kind) {
                LinuxEnvBinder.EVENT_OUTPUT -> {
                    val bytes = data.createByteArray() ?: ByteArray(0)
                    sessions[id]?.deliver(LinuxEvent.Output(bytes))
                }

                LinuxEnvBinder.EVENT_EXIT -> {
                    val exit = data.readInt()
                    // 会话结束后立刻从表里移除，避免会话对象与历史输出一直留在内存
                    sessions.remove(id)?.deliver(LinuxEvent.Exit(exit))
                }

                LinuxEnvBinder.EVENT_FAILURE -> {
                    val message = data.readString().orEmpty()
                    sessions.remove(id)?.deliver(LinuxEvent.Failure(message))
                }
            }
            return true
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null) return
            binder = service
            if (!connected.isCompleted) connected.complete(service)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // 服务进程被回收后旧 binder 已失效，下一次调用需要重新绑定
            binder = null
            binding = false
        }
    }

    /** 绑定隔离服务；返回 false 表示连不上 */
    suspend fun ensureBound(timeoutMs: Long = 3_000L): Boolean {
        binder?.takeIf { it.isBinderAlive }?.let { return true }
        val waiter: CompletableDeferred<IBinder>
        synchronized(lock) {
            binder = null
            if (!binding) {
                connected = CompletableDeferred()
                binding = true
                val intent = Intent(context, LinuxEnvService::class.java)
                val ok = runCatching {
                    context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
                }.getOrDefault(false)
                if (!ok) {
                    binding = false
                    RioluLogger.w("LinuxEnvClient", "绑定隔离服务失败：系统拒绝 bindService")
                    return false
                }
            }
            waiter = connected
        }
        val service = withTimeoutOrNull(timeoutMs) { waiter.await() }
        if (service == null) {
            synchronized(lock) {
                if (binding) {
                    runCatching { context.unbindService(connection) }
                    binding = false
                }
            }
            RioluLogger.w("LinuxEnvClient", "绑定隔离服务超时")
            return false
        }
        binder = service
        return true
    }

    /**
     * 问一下隔离进程能不能读到 rootfs 与运行时库、能不能写工作目录。
     *
     * 独立进程与应用共享 UID；这里只探测文件是否可访问，失败时由调用方决定是否退回宿主进程，
     * 免得一路把失败的 proot 启动当成终端里的报错。
     */
    fun canAccess(readPaths: List<String>, writePaths: List<String>): Boolean {
        val service = binder ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeStringArray(readPaths.toTypedArray())
            data.writeStringArray(writePaths.toTypedArray())
            if (!service.transact(LinuxEnvBinder.CODE_PROBE, data, reply, 0)) {
                return false
            }
            reply.setDataPosition(0)
            reply.readInt() == 1
        } catch (error: Throwable) {
            RioluLogger.w("LinuxEnvClient", "隔离服务探测异常", error)
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** 开一个会话执行命令 */
    fun open(
        argv: List<String>,
        env: Map<String, String>,
        cwd: String,
        cols: Int,
        rows: Int,
        capture: Boolean,
    ): LinuxSession? {
        val service = binder ?: return null
        val id = "s" + System.currentTimeMillis() + "_" + counter.incrementAndGet()
        val session = LinuxSession(
            id = id,
            transport = this,
            mode = LinuxSession.MODE_ISOLATED,
            capture = capture,
        )
        sessions[id] = session
        val data = Parcel.obtain()
        try {
            data.writeString(id)
            data.writeStringArray(argv.toTypedArray())
            data.writeInt(env.size)
            env.forEach { (key, value) ->
                data.writeString(key)
                data.writeString(value)
            }
            data.writeString(cwd)
            data.writeInt(cols)
            data.writeInt(rows)
            data.writeStrongBinder(callback)
            service.transact(LinuxEnvBinder.CODE_OPEN, data, null, 0)
        } catch (error: Throwable) {
            sessions.remove(id)
            return null
        } finally {
            data.recycle()
        }
        return session
    }

    /** 往会话里写输入 */
    override fun write(id: String, data: ByteArray) {
        val service = binder ?: return
        val parcel = Parcel.obtain()
        try {
            parcel.writeString(id)
            parcel.writeByteArray(data)
            service.transact(LinuxEnvBinder.CODE_WRITE, parcel, null, 0)
        } catch (error: Throwable) {
            // 会话已经没了，写不进去就算了
        } finally {
            parcel.recycle()
        }
    }

    /** 改终端尺寸 */
    override fun resize(id: String, cols: Int, rows: Int) {
        val service = binder ?: return
        val parcel = Parcel.obtain()
        try {
            parcel.writeString(id)
            parcel.writeInt(cols)
            parcel.writeInt(rows)
            service.transact(LinuxEnvBinder.CODE_RESIZE, parcel, null, 0)
        } catch (error: Throwable) {
            // 忽略：尺寸变化不是关键路径
        } finally {
            parcel.recycle()
        }
    }

    /** 关掉会话 */
    override fun close(id: String) {
        val service = binder ?: return
        val parcel = Parcel.obtain()
        try {
            parcel.writeString(id)
            service.transact(LinuxEnvBinder.CODE_CLOSE, parcel, null, 0)
        } catch (error: Throwable) {
            // 忽略
        } finally {
            parcel.recycle()
        }
        sessions.remove(id)
    }

    /** 断开绑定，并释放所有还在表里的会话对象 */
    fun close() {
        sessions.keys.toList().forEach { sessions.remove(it)?.close() }
        runCatching { context.unbindService(connection) }
        binding = false
        binder = null
    }
}
