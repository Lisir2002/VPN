package com.riolu.vpn.vpn

import android.content.Context
import android.net.ConnectivityManager
import com.riolu.vpn.log.Diagnostics
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.PortalClient
import com.riolu.vpn.net.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import mobilecore.Mobilecore
import java.io.File

/** 内核启动结果，失败时带上内核给出的原因 */
data class CoreStartResult(val ok: Boolean, val error: String? = null)

/**
 * 内核生命周期与配置文件。
 *
 * 配置文件就是订阅原文：节点、分组、规则全部由订阅提供，
 * 隧道参数与控制接口凭据在启动时由内核侧覆盖，不改写订阅内容。
 */
object CoreManager {

    /** 订阅里承载全部节点的选择分组 */
    const val GROUP = "Proxies"

    private const val CONTROLLER = "127.0.0.1:9099"
    private const val SECRET_KEY = "core_secret"
    private const val TAG = "CoreManager"

    fun configFile(context: Context): File = File(context.filesDir, "config.yaml")

    /** 实际交给内核的运行配置：订阅原文补上隧道参数 */
    private fun runtimeConfig(context: Context): File = File(context.filesDir, "runtime.yaml")

    /** 控制接口凭据，只存在本机，随机生成一次后复用 */
    fun secret(store: SecretStore): String {
        store.get(SECRET_KEY)?.let { return it }
        val generated = java.util.UUID.randomUUID().toString().replace("-", "")
        store.put(SECRET_KEY, generated)
        return generated
    }

    /**
     * 内核是否在运行。内核未加载前不触碰 Mobilecore 类，
     * 避免其静态初始化块里的原生方法因找不到 .so 而失败。
     */
    fun running(): Boolean {
        if (!KernelManager.isLoaded()) return false
        return runCatching { Mobilecore.running() }.getOrDefault(false)
    }

    /**
     * 保证本地有一份可用的订阅配置。
     * 订阅地址可能已经轮换，所以每次都回到首页重新解析，失败时再重试一次。
     */
    suspend fun ensureConfig(context: Context, portal: PortalClient): Boolean =
        withContext(Dispatchers.IO) {
            val file = configFile(context)
            if (file.exists() && file.length() > 0) return@withContext true
            pullSubscription(context, portal)
        }

    /** 重新拉取订阅并覆盖本地配置 */
    suspend fun pullSubscription(context: Context, portal: PortalClient): Boolean =
        withContext(Dispatchers.IO) {
            repeat(2) {
                val dashboard = when (val r = portal.dashboardHtml()) {
                    is com.riolu.vpn.core.model.PortalResult.Ok -> r.value
                    else -> return@withContext false
                }
                val url = com.riolu.vpn.net.PortalParser.subscriptionUrl(dashboard)
                    ?: return@withContext false
                val yaml = portal.subscriptionYaml(url) ?: return@repeat
                runCatching { configFile(context).writeText(yaml) }
                    .onFailure { RioluLogger.e(TAG, "写入配置失败", it) }
                    .onSuccess { return@withContext true }
            }
            false
        }

    /**
     * 启动内核。tunFd 为 0 时只起控制接口与本地代理，不建立隧道。
     *
     * 描述符写进运行配置交给内核接管，不作为启动参数传入，
     * 否则内核会用写死的协议栈覆盖配置里的设置。
     * 内核的诊断信息直接写进程的标准错误，这里在启动期间接出来，
     * 启动后转存到应用日志，隧道异常断开时能据此判断内核侧的原因。
     */
    suspend fun start(context: Context, store: SecretStore, tunFd: Int): CoreStartResult =
        withContext(Dispatchers.IO) {
            if (running()) {
                runCatching { Mobilecore.stop() }
                // 等上一次实例释放监听端口，否则重启会撞端口
                delay(400)
            }
            // 内核本体不在安装包内，先确认已部署并加载
            val loaded = runCatching { KernelManager.ensureLoaded(context) }
            if (loaded.isFailure) {
                val message = loaded.exceptionOrNull()?.message ?: "内核未加载"
                RioluLogger.e(TAG, message, loaded.exceptionOrNull())
                return@withContext CoreStartResult(false, message)
            }
            // 内核初始化时会用相对路径探测并创建配置文件，
            // 进程默认工作目录是只读的根目录，必须先切到应用目录
            val home = context.filesDir.absolutePath
            if (!NativeWorkDir.set(home)) {
                val message = "无法切换工作目录到 $home"
                RioluLogger.e(TAG, message)
                return@withContext CoreStartResult(false, message)
            }
            RioluLogger.i(TAG, "工作目录已切换到 $home")

            // 订阅原文里没有隧道段，内核即使拿到描述符也不会开监听，
            // 必须在运行配置里把隧道开关打开，地址与系统建的虚拟网卡保持一致。
            // 控制接口的地址、开关与凭据也必须由本应用强制写入，不能信订阅原文
            val controllerSecret = secret(store)
            val runtime = runtimeConfig(context)
            if (!prepareRuntimeConfig(configFile(context), runtime, tunFd, controllerSecret)) {
                val message = "无法生成运行配置"
                RioluLogger.e(TAG, message)
                return@withContext CoreStartResult(false, message)
            }

            val coreLog = coreLogFile(context)
            runCatching { coreLog.writeText("") }
            val capturing = NativeWorkDir.redirect(coreLog.absolutePath)

            val dnsServers = systemDnsServers(context).joinToString(",")
            val result = runCatching {
                Mobilecore.start(
                    home,
                    runtime.absolutePath,
                    // 描述符写进运行配置，这里传 0：
                    // 内核收到非零描述符时会用写死的协议栈覆盖配置里的设置
                    0L,
                    CONTROLLER,
                    controllerSecret,
                    dnsServers,
                )
            }
            // 内核的收尾工作与首轮连接都发生在启动返回之后，留一点时间再断开接出
            if (capturing) delay(1200)
            NativeWorkDir.restore()
            if (capturing) dumpCoreLog(coreLog)

            val error = result.exceptionOrNull()
            if (error != null) {
                RioluLogger.e(TAG, "内核启动失败", error)
                Diagnostics.note("core", "启动失败：${error.message}")
            } else if (running()) {
                RioluLogger.i(TAG, "内核启动完成，控制器 $CONTROLLER")
            } else {
                RioluLogger.e(TAG, "内核启动后已退出，请查看内核日志")
                return@withContext CoreStartResult(false, "内核启动后退出，请查看日志")
            }
            CoreStartResult(result.isSuccess, error?.message)
        }

    /** 内核本次启动的原始输出 */
    fun coreLogFile(context: Context): File =
        File(KernelManager.kernelDir(context).apply { mkdirs() }, "core.log")

    /**
     * 生成运行配置：订阅原文去掉自带的隧道段与控制接口相关键，
     * 强制写入本应用的隧道参数、控制接口地址/开关与随机凭据。
     *
     * 描述符必须写进配置而不是作为启动参数：内核收到非零描述符参数时，
     * 会用写死的协议栈覆盖配置里的设置，而这个预编译内核没有 gVisor，
     * 被覆盖成的协议栈无法建立监听，虚拟网卡随即被系统回收。
     * 路由与地址由系统建立，所以这里关闭内核的自动路由，只打开监听。
     *
     * 订阅原文里的 external-controller / secret / allow-lan / bind-address
     * 一律剥离后重写，防止订阅把控制接口暴露到局域网或换掉鉴权凭据。
     */
    private fun prepareRuntimeConfig(
        source: File,
        target: File,
        tunFd: Int,
        controllerSecret: String,
    ): Boolean = runCatching {
        val text = source.readText()
        val cleaned = STRIP_TOP_LEVEL_KEYS.fold(text) { acc, key ->
            stripTopLevelSection(acc, key)
        }
        target.writeText(cleaned + controlSection(controllerSecret) + tunSection(tunFd))
        true
    }.getOrElse {
        RioluLogger.e(TAG, "写入运行配置失败", it)
        false
    }

    /** 删除顶层配置段（如 tun）或顶层标量键，其下缩进行一并移除，其余内容保持原样 */
    private fun stripTopLevelSection(text: String, key: String): String {
        val out = StringBuilder()
        var skipping = false
        for (line in text.lineSequence()) {
            val topKey = Regex("""^([A-Za-z0-9_-]+):""").find(line)?.groupValues?.get(1)
            if (topKey != null) skipping = topKey == key
            if (!skipping) out.appendLine(line)
        }
        return out.toString()
    }

    /**
     * 控制接口段：只监听回环地址、关闭局域网共享，凭据用本机随机值。
     * 覆盖订阅原文里可能存在的同名键，保证控制面不被订阅接管。
     */
    private fun controlSection(secret: String): String = """
        external-controller: $CONTROLLER
        allow-lan: false
        secret: $secret

    """.trimIndent() + "\n"

    /**
     * 隧道段：接管系统建好的虚拟网卡，声明监听方式与网卡地址。
     *
     * 协议栈用 mips：预编译内核没有带 gVisor，gvisor 与 mixed 都会在建栈时报
     * gVisor is not included 并放弃监听；mips 是内核里编入的用户态协议栈。
     */
    private fun tunSection(tunFd: Int): String = """
        tun:
          enable: true
          stack: mips
          mtu: $TUN_MTU
          auto-route: false
          auto-detect-interface: false
          dns-hijack:
            - any:53
          inet4-address:
            - 172.19.0.1/30
          inet6-address:
            - fdfe:dcba:9876::1/126
          file-descriptor: $tunFd
    """.trimIndent()

    /** 把内核原始输出转存到应用日志，过滤控制字符，单次最多保留末尾若干行 */
    private fun dumpCoreLog(file: File) {
        val lines = runCatching { file.readLines() }.getOrNull() ?: return
        val cleaned = lines
            .map { it.replace(Regex("\u001B\\[[0-9;]*[A-Za-z]"), "").trim() }
            .filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return
        RioluLogger.i(TAG, "内核输出共 ${cleaned.size} 行")
        cleaned.takeLast(MAX_CORE_LOG_LINES).forEach { RioluLogger.i("core", it) }
    }

    private const val MAX_CORE_LOG_LINES = 120

    /**
     * 生成运行配置时必须从订阅原文剥离的顶层键：
     * 隧道段由本应用重写；控制接口与共享开关不允许订阅覆盖。
     */
    private val STRIP_TOP_LEVEL_KEYS = listOf(
        "tun",
        "external-controller",
        "secret",
        "allow-lan",
        "bind-address",
    )

    /** 与系统建的虚拟网卡保持一致 */
    private const val TUN_MTU = 1280

    fun stop() {
        if (!KernelManager.isLoaded()) return
        runCatching { Mobilecore.stop() }
    }

    private fun systemDnsServers(context: Context): List<String> {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val network = manager.activeNetwork ?: return emptyList()
        val properties = manager.getLinkProperties(network) ?: return emptyList()
        return properties.dnsServers.mapNotNull { it.hostAddress }
    }
}
