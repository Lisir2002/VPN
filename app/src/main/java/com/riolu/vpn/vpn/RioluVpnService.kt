package com.riolu.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.riolu.vpn.MainActivity
import com.riolu.vpn.R
import com.riolu.vpn.RioluApp
import com.riolu.vpn.core.model.VpnStatus
import com.riolu.vpn.core.model.formatBytes
import com.riolu.vpn.core.model.formatDuration
import com.riolu.vpn.core.model.formatSpeed
import com.riolu.vpn.core.tunnel.TunnelStateHolder
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.WebSocket

/**
 * 隧道服务。
 *
 * 路由与地址由 VpnService 建立，描述符交给内核接管；
 * 本应用自身排除在隧道之外，否则内核出站连接会绕回隧道形成回环。
 * 连接期间以常驻通知驻留前台，避免系统后台管控回收隧道。
 */
class RioluVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var logSocket: WebSocket? = null

    /** 交给内核的隧道描述符，用于确认系统建的网卡是否还活着 */
    private var tunnelFd: Int? = null

    override fun onCreate() {
        super.onCreate()
        // 覆盖安装或旧进程残留时，通知中心可能还挂着上一版的旧卡片；
        // 新通知挂上前先把同编号卡片撤掉，避免新旧图标叠在一起
        runCatching {
            getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == null) {
            // 进程被系统按粘性重建：隧道描述符与内核都随旧进程一起没了，
            // 留一个没有前台通知的空服务只会被再次清理，直接退出
            stopSelf(startId)
            return START_STICKY
        }
        // 无论用 startForegroundService 还是 startService 拉起，入口先满足前台服务契约：
        // 先驻留前台再处理动作，避免系统判定「未及时 startForeground」而杀进程
        when (action) {
            ACTION_CONNECT -> {
                // 进服务先挂常驻通知升到前台，再去拉订阅、建网卡，
                // 避免连接窗口期内服务还留在后台被系统回收
                promoteToForeground("正在连接…")
                connect(intent.getStringExtra(EXTRA_NODE), startId)
            }
            ACTION_SWITCH -> {
                promoteToForeground("正在切换…")
                switchNode(intent.getStringExtra(EXTRA_NODE), startId)
            }
            ACTION_DISCONNECT -> {
                promoteToForeground("正在断开…")
                RioluLogger.i("VpnService", "收到断开指令")
                disconnect("收到断开指令", startId)
            }
            ACTION_RECONNECT -> {
                promoteToForeground("正在重建…")
                reconnect(intent.getStringExtra(EXTRA_NODE), startId)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onRevoke() {
        // 系统收回隧道使用权：用户撤销授权、其他应用接管、或隧道接口失效
        RioluLogger.w(
            "VpnService",
            "系统收回了隧道：内核${if (CoreManager.running()) "仍在运行" else "已退出"}",
        )
        // 系统回调拿不到 startId，shutdown 里走 stopSelf() 兜底
        disconnect("系统收回隧道", null)
    }

    override fun onDestroy() {
        RioluLogger.i("VpnService", "服务销毁")
        logSocket?.cancel()
        logSocket = null
        CoreManager.stop()
        // 服务被系统回收时界面可能还停在「已连接」，这里让状态如实回落
        TunnelStateHolder.setStatus(VpnStatus.Disconnected)
        TunnelStateHolder.endSession()
        scope.cancel()
        super.onDestroy()
    }

    private fun connect(node: String?, startId: Int) {
        val current = TunnelStateHolder.status.value
        if (current is VpnStatus.Connecting || current is VpnStatus.Connected) return
        RioluLogger.i("VpnService", "发起隧道连接，节点 ${node ?: "默认"}")
        TunnelStateHolder.setStatus(VpnStatus.Connecting)
        scope.launch {
            if (AppRouting.mode(applicationContext) == AppRoutingMode.Allow &&
                AppRouting.allowed(applicationContext).isEmpty()
            ) {
                abandon("「仅选定」模式还没有选择应用，请先选择或改用全局模式", startId)
                return@launch
            }
            val container = (applicationContext as RioluApp).container
            if (!CoreManager.ensureConfig(applicationContext)) {
                abandon("本地没有订阅配置，请先同步订阅", startId)
                return@launch
            }
            val descriptor = runCatching { establish() }.getOrNull()
            if (descriptor == null) {
                abandon("无法建立隧道，请确认已授予 VPN 权限", startId)
                return@launch
            }
            // 描述符的所有权随 detachFd 转移给内核，由内核在关闭时释放
            val fd = descriptor.detachFd()
            tunnelFd = fd
            RioluLogger.i("VpnService", "隧道描述符 $fd 初始状态：${NativeWorkDir.inspectFd(fd)}")
            val started = CoreManager.start(applicationContext, container.secretStore, fd)
            if (!started.ok) {
                runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
                abandon("内核启动失败：${started.error ?: "未知原因"}", startId)
                return@launch
            }
            if (!node.isNullOrBlank()) {
                val group = CoreManager.mainGroup(applicationContext)
                val selected = container.coreApi.selectNode(group, node)
                if (selected) {
                    RioluLogger.i("VpnService", "已选中节点：$node（主分组 ${group ?: "自动识别"}）")
                } else {
                    RioluLogger.w("VpnService", "节点选择未生效，内核将沿用分组默认项：$node")
                }
            }
            watchCoreLogs()
            TunnelStateHolder.setStatus(VpnStatus.Connected(node.orEmpty()))
            TunnelStateHolder.beginSession()
            startTelemetry(node)
            watchTunnel()
        }
    }

    /**
     * 连接期间换节点：只改内核代理组的选中项，隧道与网卡保持不动。
     * 内核对新连接立即生效，已有的长连接会自然重连，用户不需要先断开。
     */
    private fun switchNode(node: String?, startId: Int) {
        if (node.isNullOrBlank()) return
        val current = TunnelStateHolder.status.value
        if (current !is VpnStatus.Connected) {
            RioluLogger.w("VpnService", "未连接时收到切换指令，忽略：$node")
            // 未连接无隧道可切：撤前台并回收服务本体，不留空壳
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf(startId)
            return
        }
        if (current.node == node) return
        RioluLogger.i("VpnService", "热切换节点：${current.node} → $node")
        scope.launch {
            val api = (applicationContext as RioluApp).container.coreApi
            val group = CoreManager.mainGroup(applicationContext)
            val ok = api.selectNode(group, node)
            if (!ok) {
                RioluLogger.w("VpnService", "节点切换失败，保留原连接：$node")
                return@launch
            }
            TunnelStateHolder.setStatus(VpnStatus.Connected(node))
            startTelemetry(node)
        }
    }

    /** 常驻通知：隧道期间驻留前台，提示用户 VPN 正在运行 */
    private fun promoteToForeground(text: String) {
        runCatching {
            val notification = buildNotification("精灵VPN", text)
            // 带类型的重载在高版本系统上才存在，低版本退回普通前台服务
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            RioluLogger.e("VpnService", "驻留前台失败", it)
        }
    }

    /**
     * 通知栏实时读数：上下行速率、本次已用流量、本次连接时长。
     *
     * 速率来自内核对外的流量回调，每秒推一次；通知已在前台，
     * 只更新文案不带提示音，避免每秒响一次。
     */
    private var telemetryJob: Job? = null

    private fun startTelemetry(node: String?) {
        telemetryJob?.cancel()
        val title = if (node.isNullOrBlank()) "已连接" else "已连接 · $node"
        telemetryJob = scope.launch {
            while (TunnelStateHolder.status.value is VpnStatus.Connected) {
                val session = TunnelStateHolder.session.value
                val elapsed = if (session.startedAt > 0L) System.currentTimeMillis() - session.startedAt else 0L
                val sub = "${formatDuration(elapsed)} · 已用 ${formatBytes(session.totalBytes)}"
                val text = "上行 ${formatSpeed(session.speedUp)} · 下行 ${formatSpeed(session.speedDown)}"
                publish(buildNotification(title, text, sub))
                delay(TELEMETRY_INTERVAL_MILLIS)
            }
        }
    }

    private fun stopTelemetry() {
        telemetryJob?.cancel()
        telemetryJob = null
    }

    private fun publish(notification: Notification) {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }.onFailure { RioluLogger.w("VpnService", "通知更新失败：${it.message}") }
    }

    private fun buildNotification(
        title: String,
        text: String,
        sub: String? = null,
    ): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "隧道状态",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) },
        )
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tunnel)
            // 展开后与应用图标保持一致，避免通知里还是旧标识
            .setLargeIcon(android.graphics.drawable.Icon.createWithResource(this, R.mipmap.ic_launcher))
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            // 每秒刷新读数，只有首次允许提示
            .setOnlyAlertOnce(true)
        if (sub != null) builder.setSubText(sub)
        return builder.build()
    }

    /** 把内核运行日志转存到应用日志，隧道出问题时能直接看到内核说了什么 */
    private fun watchCoreLogs() {
        val api = (applicationContext as RioluApp).container.coreApi
        logSocket?.cancel()
        logSocket = api.logs { line -> RioluLogger.i("core", line) }
        scope.launch {
            // 订阅里把日志级别关掉的话内核不会产生日志，运行期临时调到 info
            val level = api.logLevel()
            RioluLogger.i("VpnService", "内核日志级别：${level ?: "读取失败"}")
            if (level != null && level != "info" && level != "debug") {
                if (api.setLogLevel("info")) {
                    RioluLogger.i("VpnService", "内核日志级别已临时调到 info")
                }
            }
            RioluLogger.i("VpnService", "启动时内核隧道配置快照：${api.tunState() ?: "读取失败"}")
        }
    }

    /**
     * 连接后盯着隧道两侧的体征。
     *
     * 系统建的虚拟网卡必须有内核持续读写，否则会被系统判定为失效而回收，
     * 状态栏的 VPN 标志会一闪而过。这里分别记录：
     * 描述符是否还有效、内核是否还在运行、内核是否真的开了隧道监听。
     * 只在状态变化时写日志，避免刷屏。
     */
    private fun watchTunnel() {
        val api = (applicationContext as RioluApp).container.coreApi
        scope.launch {
            var lastAlive = true
            var lastFd: String? = null
            var lastTun: String? = null
            var tick = 0
            while (TunnelStateHolder.status.value is VpnStatus.Connected) {
                delay(2000)
                val alive = CoreManager.running()
                if (alive != lastAlive) {
                    RioluLogger.w("VpnService", if (alive) "内核恢复运行" else "内核在连接后退出")
                    lastAlive = alive
                }
                tunnelFd?.let { fd ->
                    val target = NativeWorkDir.inspectFd(fd)
                    if (target != lastFd) {
                        RioluLogger.i("VpnService", "隧道描述符 $fd 状态：$target")
                        lastFd = target
                    }
                }
                tick++
                if (tick % 3 == 1) {
                    val desc = api.tunState()?.let {
                        "enable=${it.enable} fd=${it.fileDescriptor} stack=${it.stack} device=${it.device}"
                    } ?: "读取失败"
                    if (desc != lastTun) {
                        RioluLogger.i("VpnService", "内核隧道配置快照：$desc")
                        lastTun = desc
                    }
                }
            }
        }
    }

    private fun disconnect(reason: String, startId: Int?) {
        scope.launch { shutdown(reason, startId) }
    }

    /** 连接中途失败：撤掉前台通知并退出服务，不留一个空壳驻留 */
    private fun abandon(message: String, startId: Int) {
        RioluLogger.w("VpnService", "连接放弃：$message")
        stopTelemetry()
        TunnelStateHolder.setStatus(VpnStatus.Failed(message))
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        // 只停本次 startId：期间若来了新的 start，系统不会销毁服务
        stopSelf(startId)
    }

    /**
     * 断开动作本身：停内核、撤通知、状态回落，供断开与重连共用。
     * 普通断开完成后回收服务本体，避免空壳 started Service 常驻；
     * 重连路径传 stopWhenDone = false，继续复用本服务完成重建。
     */
    private suspend fun shutdown(reason: String, startId: Int?, stopWhenDone: Boolean = true) {
        RioluLogger.i("VpnService", "断开隧道（${reason}）")
        stopTelemetry()
        logSocket?.cancel()
        logSocket = null
        CoreManager.stop()
        TunnelStateHolder.setStatus(VpnStatus.Disconnected)
        TunnelStateHolder.endSession()
        // 撤掉前台通知；普通断开再连服务本体一起回收
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        if (stopWhenDone) {
            if (startId != null) {
                // 只停本次 startId：DISCONNECT 异步收尾与紧随的 CONNECT 互不踩
                stopSelf(startId)
            } else {
                // 非 onStartCommand 触发（如 onRevoke）拿不到 startId，兜底直接停
                stopSelf()
            }
        }
    }

    /**
     * 应用名单变更后重建隧道：系统只在建立隧道那一刻登记包名，
     * 名单要生效必须重新建立，节点与内核配置沿用当前连接。
     */
    private fun reconnect(node: String?, startId: Int) {
        RioluLogger.i("VpnService", "重建隧道以应用新的分流名单")
        scope.launch {
            // 重连仍要复用本服务，中途不能 stopSelf 把后续 connect 踩掉
            shutdown("应用名单变更", startId, stopWhenDone = false)
            delay(500)
            // shutdown 已撤掉前台通知，建隧道前再挂回来
            promoteToForeground("正在重建…")
            connect(node, startId)
        }
    }

    private fun establish(): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("精灵VPN")
            .setMtu(TUN_MTU)
            .addAddress(TUN_IPV4, 30)
            .addAddress(TUN_IPV6, 126)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .addDnsServer("8.8.8.8")
        AppRouting.apply(builder, this)
        return builder.establish()
    }

    companion object {
        const val ACTION_CONNECT = "com.riolu.vpn.action.CONNECT"
        const val ACTION_SWITCH = "com.riolu.vpn.action.SWITCH"
        const val ACTION_DISCONNECT = "com.riolu.vpn.action.DISCONNECT"
        const val ACTION_RECONNECT = "com.riolu.vpn.action.RECONNECT"
        const val EXTRA_NODE = "node"

        private const val CHANNEL_ID = "tunnel_status"
        private const val NOTIFICATION_ID = 1
        private const val TELEMETRY_INTERVAL_MILLIS = 1_000L

        private const val TUN_IPV4 = "172.19.0.1"
        private const val TUN_IPV6 = "fdfe:dcba:9876::1"

        /** 与内核运行配置里的隧道段保持一致 */
        private const val TUN_MTU = 1280
    }
}
