package com.riolu.vpn.vpn

import android.content.Context
import android.net.ConnectivityManager
import com.riolu.vpn.log.Diagnostics
import com.riolu.vpn.log.RioluLogger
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

    private const val CONTROLLER = "127.0.0.1:9099"
    private const val SECRET_KEY = "core_secret"
    private const val TAG = "CoreManager"

    fun configFile(context: Context): File = File(context.filesDir, "config.yaml")

    /** 实际交给内核的运行配置：订阅原文补上隧道参数 */
    private fun runtimeConfig(context: Context): File = File(context.filesDir, "runtime.yaml")

    /** 删除本地订阅配置与运行时配置，退出登录时调用，避免换账号后沿用旧订阅 */
    fun clearLocalConfig(context: Context) {
        listOf(configFile(context), runtimeConfig(context)).forEach { file ->
            runCatching {
                if (file.exists() && !file.delete()) {
                    RioluLogger.w(TAG, "删除配置文件失败：" + file.name)
                }
            }
        }
    }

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
     * 检查本地订阅配置是否可用。
     *
     * 订阅拉取已上移到 data 层；连接前由 UI 经 data/NodeRepository 保证配置就位，
     * vpn 层只做本地检查，不再依赖门户客户端。
     */
    suspend fun ensureConfig(context: Context): Boolean = withContext(Dispatchers.IO) {
        val file = configFile(context)
        file.exists() && file.length() > 0
    }

    /** 用 data 层已拉取的订阅原文覆盖本地配置；vpn 层不感知订阅地址与门户协议 */
    suspend fun installSubscription(context: Context, yaml: String): Boolean =
        withContext(Dispatchers.IO) {
            repeat(2) {
                runCatching { configFile(context).writeText(yaml) }
                    .onSuccess { return@withContext true }
                    .onFailure { RioluLogger.e(TAG, "写入配置失败", it) }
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
     * 订阅原文经白名单过滤，只保留代理与规则相关段；控制接口、监听端口、
     * DNS 与 hosts 等顶层段一律丢弃后重写，防止订阅接管本机监听面或域名解析。
     */
    private fun prepareRuntimeConfig(
        source: File,
        target: File,
        tunFd: Int,
        controllerSecret: String,
    ): Boolean = runCatching {
        val cleaned = SubscriptionSanitizer.sanitize(source.readText())
        target.writeText(composeRuntimeConfig(cleaned, controllerSecret, tunFd))
        true
    }.getOrElse {
        RioluLogger.e(TAG, "写入运行配置失败", it)
        false
    }

    /** 拼装交给内核的完整运行配置：订阅净化结果 + 受控控制面、DNS 与隧道段 */
    internal fun composeRuntimeConfig(cleaned: String, controllerSecret: String, tunFd: Int): String {
        val head = if (cleaned.endsWith("\n")) cleaned else cleaned + "\n"
        return head + controlSection(controllerSecret) + dnsSection() + tunSection(tunFd) + "\n"
    }

    /**
     * 订阅 rules 段里兜底 MATCH 规则指向的分组名，也就是通常承载全部流量的主分组。
     * 读取失败或规则里没有 MATCH 时返回 null，由调用方回退到默认分组名。
     */
    suspend fun mainGroup(context: Context): String? = withContext(Dispatchers.IO) {
        runCatching {
            if (!configFile(context).exists()) return@runCatching null
            mainGroupFromYaml(SubscriptionSanitizer.sanitize(configFile(context).readText()))
        }.getOrNull()
    }

    internal fun mainGroupFromYaml(yaml: String): String? {
        var target: String? = null
        var inRules = false
        for (line in yaml.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            if (!line.first().isWhitespace()) {
                inRules = line.startsWith("rules:")
                continue
            }
            if (!inRules) continue
            val body = line.trim().removePrefix("-").trim().trim('\'', '"')
            if (!body.startsWith("MATCH", ignoreCase = true)) continue
            val rest = body.substring(5).trimStart()
            if (!rest.startsWith(",")) continue
            val name = rest.removePrefix(",").substringBefore('#').trim()
                .trim('\'', '"').substringBefore(',').trim()
            if (name.isNotEmpty()) target = name
        }
        return target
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
     * 域名解析段：订阅里的 DNS 段会被过滤掉，由应用强制写入受控配置。
     *
     * 隧道接管了所有 53 端口查询，内核的 DNS 必须打开；关闭时内核会直接拒绝
     * 应用发来的域名查询，表现就是「节点测速正常但网页打不开」。
     * 用 fake-ip 返回占位地址，域名交给代理节点侧解析，既避开本地污染，
     * 也能让规则继续按域名匹配；国内 DNS 只用于解析节点域名与少量例外域名。
     */
    private fun dnsSection(): String = """
        dns:
          enable: true
          ipv6: false
          enhanced-mode: fake-ip
          fake-ip-range: 198.18.0.1/16
          fake-ip-filter:
            - '*.lan'
            - '*.local'
            - '*.arpa'
            - 'localhost.ptlogin2.qq.com'
            - '+.msftconnecttest.com'
            - '+.msftncsi.com'
            - 'time.*.com'
            - 'ntp.*.com'
            - '+.time.edu.cn'
            - '+.ntp.org.cn'
            - '+.pool.ntp.org'
            - '+.market.xiaomi.com'
          default-nameserver:
            - 223.5.5.5
            - 119.29.29.29
          nameserver:
            - https://doh.pub/dns-query
            - https://dns.alidns.com/dns-query
            - 223.5.5.5
            - 119.29.29.29
          proxy-server-nameserver:
            - 223.5.5.5
            - 119.29.29.29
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
