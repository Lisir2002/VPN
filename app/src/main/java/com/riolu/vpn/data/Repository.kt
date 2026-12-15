package com.riolu.vpn.data

import android.content.Context
import android.content.Intent
import com.riolu.vpn.BuildConfig
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.LineProbe
import com.riolu.vpn.net.LoginOutcome
import com.riolu.vpn.net.PortalClient
import com.riolu.vpn.net.PortalParser
import com.riolu.vpn.net.SecretStore
import com.riolu.vpn.net.SubscriptionParser
import com.riolu.vpn.vpn.AppDownloadProgress
import com.riolu.vpn.vpn.AppDownloader
import com.riolu.vpn.vpn.AppRelease
import com.riolu.vpn.vpn.AppRouting
import com.riolu.vpn.vpn.AppRoutingMode
import com.riolu.vpn.vpn.AppUpdater
import com.riolu.vpn.vpn.CoreApi
import com.riolu.vpn.vpn.CoreManager
import com.riolu.vpn.vpn.KernelManager
import com.riolu.vpn.vpn.KernelManifest
import com.riolu.vpn.vpn.KernelPackage
import com.riolu.vpn.vpn.KernelProgress
import com.riolu.vpn.vpn.KernelStage
import com.riolu.vpn.vpn.KernelStatus
import com.riolu.vpn.vpn.KernelUpdater
import com.riolu.vpn.vpn.RioluVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.WebSocket
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 应用状态与业务编排。
 *
 * 门户数据来自会话式网页接口；节点选择与实时速率来自本机内核的控制接口；
 * 延迟由本机直接对节点服务器做握手测量，不依赖内核。
 */
class Repository(
    private val context: Context,
    private val portal: PortalClient,
    private val coreApi: CoreApi,
    private val store: SecretStore,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val favoritePrefs = context.getSharedPreferences("riolu_favorites", Context.MODE_PRIVATE)

    /** 冷启动快照：账号与节点先拿上次的顶上，站点校验在后台慢慢跑 */
    private val cachePrefs = context.getSharedPreferences("riolu_cache", Context.MODE_PRIVATE)

    val auth = MutableStateFlow<AuthState>(AuthState.Checking)
    val user = MutableStateFlow<UserSummary?>(null)
    val nodes = MutableStateFlow<List<NodeInfo>>(emptyList())
    val flowRecords = MutableStateFlow<List<FlowRecord>>(emptyList())
    val delays = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** 测速超时的节点：列表上标红，与「还没测过」的灰状态区分开 */
    val timeouts = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** 正在测速的节点，卡片上转圈而不是把延迟清空 */
    val measuringNames = MutableStateFlow<Set<String>>(emptySet())

    /** 全量测速的进度，非空表示正在测：done 为已测完的节点数，total 为总数 */
    val testProgress = MutableStateFlow<TestProgress?>(null)
    val selected = MutableStateFlow<String?>(null)
    val favorites = MutableStateFlow(loadFavorites())
    val subscriptionUrl = MutableStateFlow<String?>(null)
    val speed = MutableStateFlow(Speed())
    val sessionTraffic = MutableStateFlow(0L)

    /** 本次连接的计时起点，0 表示当前没有连接 */
    val sessionStartedAt = MutableStateFlow(0L)
    val notice = MutableStateFlow<String?>(null)
    val lastError = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val testing = MutableStateFlow(false)
    val kernelStatus = MutableStateFlow(KernelStatus.Missing)
    val kernelProgress = MutableStateFlow<KernelProgress?>(null)
    val kernelStage = MutableStateFlow(KernelStage.Connecting)
    val kernelDownloading = MutableStateFlow(false)
    val kernelError = MutableStateFlow<String?>(null)
    val kernelInstalledTag = MutableStateFlow<String?>(null)
    val kernelChecking = MutableStateFlow(false)
    val kernelUpdate = MutableStateFlow<KernelPackage?>(null)
    val kernelUpdateNote = MutableStateFlow<String?>(null)
    val kernelNeedsRestart = MutableStateFlow(false)
    /** 应用分流：模式与两份名单，名单变更要重建隧道才生效 */
    val routingMode = MutableStateFlow(AppRouting.mode(context))
    val routingAllowed = MutableStateFlow(AppRouting.allowed(context))
    val routingDenied = MutableStateFlow(AppRouting.denied(context))

    val planRefreshing = MutableStateFlow(false)
    val planUpdatedAt = MutableStateFlow(0L)

    /** 本机订阅配置的最后写入时间，0 表示还没拉过订阅 */
    val subscribedAt = MutableStateFlow(0L)

    /** 启动动画上的提示：选择线路、校验会话、同步数据 */
    val startupHint = MutableStateFlow("正在选择可用线路")

    /** 当前线路名与全部线路的探测结果 */
    val lineName = MutableStateFlow(portal.activeLineName)
    val lineProbes = MutableStateFlow<List<LineProbe>>(emptyList())

    /** 发布页上的全部版本，软件更新页按这里展示更新日志 */
    val appReleases = MutableStateFlow<List<AppRelease>>(emptyList())

    /** 比当前版本新的那个版本；为空表示已是最新 */
    val appUpdate = MutableStateFlow<AppRelease?>(null)

    val appChecking = MutableStateFlow(false)
    val appCheckNote = MutableStateFlow<String?>(null)
    val appDownloading = MutableStateFlow(false)
    val appDownloadProgress = MutableStateFlow<AppDownloadProgress?>(null)
    val appDownloadError = MutableStateFlow<String?>(null)

    /** 已下载好、等待系统安装的文件路径 */
    val appApkPath = MutableStateFlow<String?>(null)

    /** 启动时只静默检查一次，避免每次回到前台都请求发布页 */
    private var silentChecked = false

    private var trafficSocket: WebSocket? = null
    private var endpoints: Map<String, SubscriptionParser.Endpoint> = emptyMap()
    private var planJob: Job? = null
    private var autoTestJob: Job? = null

    init {
        Diagnostics.init(context)
        refreshKernelStatus()
        refreshSubscribedAt()
        restoreCache()
        scope.launch {
            RioluVpnService.statusFlow.collect { status ->
                RioluLogger.i("VpnService", "隧道状态变更：${status::class.simpleName}")
                if (status is VpnStatus.Connected) {
                    startTrafficWatch()
                    startAutoTest(status.node)
                } else {
                    stopTrafficWatch()
                    stopAutoTest()
                }
                // 隧道建立或断开都会消耗流量，顺手把套餐余量刷新一次
                if (auth.value is AuthState.LoggedIn) scope.launch { refreshUser(quiet = true) }
            }
        }
    }

    /** 上次校验通过距今是否还在可信期内 */
    private fun cacheTrusted(): Boolean {
        val verified = cachePrefs.getLong(KEY_VERIFIED, 0L)
        return user.value != null && System.currentTimeMillis() - verified < CACHE_TRUST_MILLIS
    }

    private fun markVerified() {
        cachePrefs.edit().putLong(KEY_VERIFIED, System.currentTimeMillis()).apply()
    }

    /** 把上次看到的账号与节点读回内存，界面可以先显示内容再等刷新 */
    private fun restoreCache() {
        cachePrefs.getString(KEY_NODES, null)?.let { raw ->
            runCatching {
                val array = JSONArray(raw)
                val list = buildList {
                    for (index in 0 until array.length()) {
                        val item = array.getJSONObject(index)
                        add(
                            NodeInfo(
                                id = item.optLong("id"),
                                type = item.optString("type"),
                                name = item.optString("name"),
                                rate = item.optString("rate"),
                                online = item.optBoolean("online"),
                            )
                        )
                    }
                }
                if (list.isNotEmpty()) nodes.value = list
            }.onFailure { RioluLogger.w("Repository", "节点快照读取失败：${it.message}") }
        }
        cachePrefs.getString(KEY_USER, null)?.let { raw ->
            runCatching {
                val json = JSONObject(raw)
                user.value = UserSummary(
                    email = json.optString("email"),
                    balance = json.optString("balance"),
                    plan = json.optString("plan"),
                    expiredAt = json.optString("expiredAt"),
                    usedGb = json.optString("usedGb"),
                    totalGb = json.optString("totalGb"),
                )
            }.onFailure { RioluLogger.w("Repository", "账号快照读取失败：${it.message}") }
        }
    }

    private fun saveNodesCache(list: List<NodeInfo>) {
        val array = JSONArray()
        list.forEach { node ->
            array.put(
                JSONObject()
                    .put("id", node.id)
                    .put("type", node.type)
                    .put("name", node.name)
                    .put("rate", node.rate)
                    .put("online", node.online)
            )
        }
        cachePrefs.edit().putString(KEY_NODES, array.toString()).apply()
    }

    private fun saveUserCache(summary: UserSummary?) {
        val editor = cachePrefs.edit()
        if (summary == null) {
            editor.remove(KEY_USER)
        } else {
            editor.putString(
                KEY_USER,
                JSONObject()
                    .put("email", summary.email)
                    .put("balance", summary.balance)
                    .put("plan", summary.plan)
                    .put("expiredAt", summary.expiredAt)
                    .put("usedGb", summary.usedGb)
                    .put("totalGb", summary.totalGb)
                    .toString(),
            )
        }
        editor.apply()
    }

    /** 只查文件存在与大小，不读文件内容，界面刷新不会卡顿 */
    fun refreshKernelStatus() {
        kernelStatus.value = KernelManager.quickStatus(context)
        kernelInstalledTag.value = KernelManager.installedTag(context)
        kernelError.value = null
    }

    /**
     * 下载并部署内核。点击后立即进入下载中状态，
     * 连接服务器、传输、解压校验各阶段的进度都推给界面。
     */
    suspend fun downloadKernel() = installKernel(KernelManifest.builtin, "开始下载内核")

    /** 部署指定版本的内核；更新前先停掉正在运行的内核 */
    suspend fun updateKernel() {
        val pkg = kernelUpdate.value ?: return
        kernelUpdate.value = null
        runCatching { CoreManager.stop() }
        installKernel(pkg, "开始更新内核到 ${pkg.tag}")
    }

    private suspend fun installKernel(pkg: KernelPackage, action: String) {
        if (kernelDownloading.value) return
        kernelDownloading.value = true
        kernelError.value = null
        kernelStage.value = KernelStage.Connecting
        kernelProgress.value = KernelProgress(0, pkg.gzipSize, 0)
        RioluLogger.i("Kernel", action)

        val result = KernelManager.install(
            context = context,
            pkg = pkg,
            onStage = { kernelStage.value = it },
            onProgress = { kernelProgress.value = it },
        )

        kernelDownloading.value = false
        kernelProgress.value = null
        refreshKernelStatus()
        result.onSuccess {
            kernelUpdateNote.value = "内核已更新到 ${pkg.tag}"
            // 已加载的内核文件无法在进程内替换，只有重启后才会真正用上新版本
            if (KernelManager.isLoaded()) kernelNeedsRestart.value = true
        }.onFailure { kernelError.value = it.message ?: "下载失败，请检查网络后重试" }
    }

    /** 向仓库查询最新内核版本，与本机版本比对 */
    suspend fun checkKernelUpdate() {
        if (kernelChecking.value || kernelDownloading.value) return
        kernelChecking.value = true
        kernelUpdateNote.value = null
        RioluLogger.i("Kernel", "检查内核更新")
        val result = KernelUpdater.latest()
        kernelChecking.value = false
        result.onSuccess { pkg ->
            val installed = KernelManager.installedTag(context)
                ?: if (KernelManager.status(context) == KernelStatus.Ready) {
                    // 早先部署的内核没有版本记录，校验通过就按内置版本认
                    KernelManifest.builtin.tag
                } else {
                    null
                }
            if (installed == pkg.tag) {
                kernelUpdate.value = null
                kernelUpdateNote.value = "内核已是最新版本"
            } else {
                kernelUpdate.value = pkg
                RioluLogger.i("Kernel", "发现新内核：${pkg.tag}，本机 $installed")
            }
        }.onFailure {
            kernelUpdateNote.value = "检查更新失败：${it.message ?: "无法连接仓库"}"
        }
    }

    fun dismissKernelNote() {
        kernelUpdateNote.value = null
    }

    /**
     * 套餐余量与节点订阅一起同步。
     *
     * 两件事都从门户来，分两次点没有意义；结果按实际成败给一句话，
     * 一项失败不拖累另一项。
     */
    suspend fun syncAccountAndSubscription(): Boolean {
        if (busy.value || planRefreshing.value) return false
        val userOk = refreshUser(quiet = true)
        val subOk = updateSubscription()
        notice.value = when {
            userOk && subOk -> "套餐与订阅已同步"
            subOk -> "订阅已更新，账号信息稍后重试"
            userOk -> "套餐已刷新，订阅更新失败"
            else -> "同步失败，请检查网络后重试"
        }
        return userOk || subOk
    }

    /**
     * 检查应用版本。
     *
     * quiet 用于启动时的静默检查：只更新状态，不写提示，避免打断；
     * 手动检查才把「已是最新」或失败原因显示出来。
     */
    suspend fun checkAppUpdate(quiet: Boolean = false) {
        if (appChecking.value || appDownloading.value) return
        appChecking.value = true
        if (!quiet) appCheckNote.value = null
        val result = AppUpdater.releases()
        appChecking.value = false
        result.onSuccess { list ->
            appReleases.value = list
            val newer = AppUpdater.findNewer(list, BuildConfig.VERSION_NAME)
            appUpdate.value = newer
            if (newer == null) {
                if (!quiet) appCheckNote.value = "已是最新版本"
            } else {
                RioluLogger.i("Updater", "发现新版本：${newer.version}")
            }
        }.onFailure { error ->
            if (!quiet) appCheckNote.value = error.message ?: "检查更新失败"
            RioluLogger.w("Updater", "检查更新失败：${error.message}")
        }
    }

    /** 登录进主界面后静默检查一次，每个进程只做一次 */
    fun scheduleSilentUpdateCheck() {
        if (silentChecked) return
        silentChecked = true
        scope.launch { checkAppUpdate(quiet = true) }
    }

    /** 下载新版安装包，进度推给更新页 */
    suspend fun downloadAppUpdate() {
        val release = appUpdate.value ?: return
        if (appDownloading.value) return
        appDownloading.value = true
        appDownloadError.value = null
        appApkPath.value = null
        val result = AppDownloader.download(context, release) { appDownloadProgress.value = it }
        appDownloading.value = false
        appDownloadProgress.value = null
        result.onSuccess { file ->
            appApkPath.value = file.absolutePath
            notice.value = "安装包已下载，点「安装」继续"
        }.onFailure { error ->
            appDownloadError.value = error.message ?: "下载失败，请稍后重试"
        }
    }

    fun cancelAppDownload() {
        AppDownloader.cancel()
    }

    /** 把下载好的安装包交给系统安装器 */
    fun installAppUpdate() {
        val path = appApkPath.value ?: return
        AppDownloader.install(context, File(path)).onFailure { error ->
            appDownloadError.value = "无法启动安装：${error.message}"
        }
    }

    fun cancelKernelDownload() {
        KernelManager.cancelDownload()
    }

    /** 重启应用进程，让新部署的内核生效 */
    fun restartApp() {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (intent == null) {
            kernelUpdateNote.value = "请手动关闭应用后重新打开"
            return
        }
        context.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }

    /**
     * 启动时确认会话。
     *
     * 保存过凭据且上次校验在可信期内时，直接用本地快照进主界面，
     * 站点校验与数据刷新放到后台——门户的访问校验固定要等几秒，
     * 让这几秒发生在用户看不见的地方。
     */
    suspend fun bootstrap() {
        auth.value = AuthState.Checking
        startupHint.value = "正在选择可用线路"
        try {
            val lineName = portal.selectLine()
            this.lineName.value = lineName
            startupHint.value = "线路已就绪 · $lineName"
            if (portal.savedEmail() == null) {
                auth.value = AuthState.LoggedOut
                scope.launch { runCatching { portal.prepare() } }
                return
            }
            if (cacheTrusted()) {
                RioluLogger.i("Repository", "本地快照可用，先进入主界面")
                startupHint.value = "正在同步账号与节点"
                auth.value = AuthState.LoggedIn
                startPlanWatch()
                scheduleSilentUpdateCheck()
                scope.launch { verifySession() }
                backgroundLineOptimize()
                return
            }
            startupHint.value = "正在验证会话"
            if (!portal.prepare()) {
                RioluLogger.w("Repository", "站点校验未放行，回到登录页")
                auth.value = AuthState.LoggedOut
                return
            }
            val alive = portal.sessionAlive() || silentRelogin()
            if (!alive) {
                RioluLogger.w("Repository", "会话已失效，回到登录页")
                auth.value = AuthState.LoggedOut
                return
            }
            RioluLogger.i("Repository", "会话有效，进入主界面")
            startupHint.value = "正在同步账号与节点"
            auth.value = AuthState.LoggedIn
            markVerified()
            startPlanWatch()
            scheduleSilentUpdateCheck()
            refreshAll()
            backgroundLineOptimize()
        } catch (error: Exception) {
            // 网络 IO 边界：弱网时不能让启动协程裸崩；仍在校验中就退回登录页
            RioluLogger.e("Repository", "启动流程异常", error)
            if (auth.value is AuthState.Checking) {
                startupHint.value = "网络异常，未能完成启动校验"
                auth.value = AuthState.LoggedOut
            }
        }
    }

    /**
     * 后台补校验：先过站点校验，再读账号确认会话。
     * 站点暂时不可达时保留本地快照，不把用户踢回登录页。
     */
    private suspend fun verifySession() {
        try {
            if (!portal.prepare()) {
                RioluLogger.w("Repository", "站点暂不可达，沿用本地快照")
                return
            }
            if (!refreshUser(quiet = true)) {
                RioluLogger.w("Repository", "后台校验发现会话失效，回到登录页")
                auth.value = AuthState.LoggedOut
                return
            }
            markVerified()
            refreshNodes()
            refreshFlow()
        } catch (error: Exception) {
            // 保持本地登录态与快照，只记日志
            RioluLogger.w("Repository", "后台校验异常，沿用本地快照", error)
        }
    }

    private suspend fun silentRelogin(): Boolean =
        portal.savedEmail() != null && portal.loginWithSaved() is LoginOutcome.Success

    /** 登录页预填用：上次记住的账号 */
    fun savedEmail(): String? = portal.savedEmail()

    suspend fun login(email: String, password: String, remember: Boolean): String? {
        busy.value = true
        return try {
            when (val outcome = portal.login(email, password, remember)) {
                is LoginOutcome.Success -> {
                    RioluLogger.i("Repository", "登录成功")
                    auth.value = AuthState.LoggedIn
                    startPlanWatch()
                    refreshAll()
                    null
                }
                is LoginOutcome.Failure -> {
                    RioluLogger.w("Repository", "登录失败：${outcome.message}")
                    outcome.message
                }
            }
        } catch (error: Exception) {
            // 网络 IO 边界：把异常转成登录页可展示的失败文案
            RioluLogger.e("Repository", "登录异常", error)
            "网络异常，请稍后重试"
        } finally {
            busy.value = false
        }
    }

    suspend fun refreshAll() {
        busy.value = true
        try {
            refreshUser()
            refreshNodes()
            refreshFlow()
            refreshSubscribedAt()
        } catch (error: Exception) {
            report("数据刷新失败：${error.message}")
            RioluLogger.w("Repository", "刷新异常", error)
        } finally {
            busy.value = false
        }
    }

    /** 只读账号信息：我的页面与签到后只需要这一项；quiet 时不弹错误提示 */
    suspend fun refreshUser(quiet: Boolean = false): Boolean {
        planRefreshing.value = true
        try {
            val html = fetchDashboard() ?: run {
                if (!quiet) report("账号信息读取失败，会话可能已失效")
                return false
            }
            user.value = PortalParser.userSummary(html)
            subscriptionUrl.value = PortalParser.subscriptionUrl(html)
            planUpdatedAt.value = System.currentTimeMillis()
            saveUserCache(user.value)
            return true
        } catch (error: Exception) {
            if (!quiet) report("账号信息读取失败：${error.message}")
            RioluLogger.w("Repository", "账号信息读取异常", error)
            return false
        } finally {
            planRefreshing.value = false
        }
    }

    /** 套餐余量与门户保持同步：登录期间每半分钟读一次 */
    private fun startPlanWatch() {
        if (planJob?.isActive == true) return
        planJob = scope.launch {
            while (isActive) {
                delay(PLAN_REFRESH_MILLIS)
                if (auth.value is AuthState.LoggedIn) refreshUser(quiet = true)
            }
        }
    }

    private fun stopPlanWatch() {
        planJob?.cancel()
        planJob = null
    }

    /**
     * 连接期间持续测当前节点：连上先测一次，之后每十秒一次。
     * 隧道已建立时走内核的延迟接口，测到的是经过节点的真实延迟；
     * 内核接口不可用时退回直接对节点服务器做握手测量。
     */
    private fun startAutoTest(node: String) {
        autoTestJob?.cancel()
        autoTestJob = scope.launch {
            while (isActive) {
                val target = selected.value?.takeIf { it.isNotBlank() } ?: node
                if (target.isNotBlank()) measureCurrent(target)
                delay(AUTO_TEST_INTERVAL_MILLIS)
            }
        }
    }

    private fun stopAutoTest() {
        autoTestJob?.cancel()
        autoTestJob = null
    }

    private suspend fun measureCurrent(name: String) {
        val value = coreApi.delay(name)
            ?: withContext(Dispatchers.IO) { loadEndpoints()[name]?.let { handshakeDelay(it) } }
            ?: return
        delays.value = delays.value + (name to value)
        // 当前节点能测通，说明之前记下的超时已经失效
        if (timeouts.value[name] == true) timeouts.value = timeouts.value + (name to false)
    }

    suspend fun refreshNodes(): Boolean = try {
        val list = portal.nodes().filterNot { isNoticeNode(it.name) }
        nodes.value = list
        lastError.value = null
        saveNodesCache(list)
        RioluLogger.i("Repository", "节点读取成功：${list.size} 个")
        // 名称里可能只有旗帜或不可见字符，列表会显示成空白；这类节点单独记下来便于排查
        val nameless = list.filter { it.displayName.length <= 2 }
        if (nameless.isNotEmpty()) {
            RioluLogger.w(
                "Repository",
                "名称异常节点：" + nameless.joinToString { "${it.id}=${it.name}" },
            )
        }
        true
    } catch (error: Exception) {
        report("节点读取失败：${error.message}")
        RioluLogger.e("Repository", "节点读取失败", error)
        false
    }

    suspend fun refreshFlow(): Boolean = try {
        val html = portal.flowHtml()
        flowRecords.value = html?.let { PortalParser.flowRecords(it) }.orEmpty()
        true
    } catch (error: Exception) {
        report("流量明细读取失败：${error.message}")
        false
    }

    /**
     * 重新拉取订阅并同步节点列表。
     *
     * 已建立的隧道不会被打断：新配置只对下一次连接生效，
     * 正在用的时候更新订阅不应该让用户掉线。
     */
    suspend fun updateSubscription(): Boolean {
        if (busy.value) return false
        busy.value = true
        return try {
            val pulled = CoreManager.pullSubscription(context, portal)
            if (pulled) {
                endpoints = emptyMap()
                delays.value = emptyMap()
                refreshSubscribedAt()
                refreshNodes()
                if (CoreManager.running()) {
                    notice.value = "订阅已更新，重新连接后生效"
                }
            } else {
                report("订阅拉取失败")
            }
            pulled
        } finally {
            busy.value = false
        }
    }

    /** 逐条探测线路，设置页打开时刷新一次 */
    suspend fun refreshLineProbes() {
        lineProbes.value = portal.probeLines()
        lineName.value = portal.activeLineName
    }

    /**
     * 进主界面后的后台线路优化：全量探测刷新快照；
     * 当前线路探测不通时才切到延迟最低的可达通道，避免会话中途无谓重建。
     */
    private fun backgroundLineOptimize() {
        scope.launch {
            runCatching {
                val probes = portal.probeLines()
                lineProbes.value = probes
                val currentAlive = probes
                    .firstOrNull { it.base == portal.activeBase }?.latencyMs != null
                if (!currentAlive) {
                    val best = probes.filter { it.latencyMs != null }.minByOrNull { it.latencyMs!! }
                    if (best != null && best.base != portal.activeBase) {
                        RioluLogger.w("Repository", "后台探测发现当前线路不可达，切换到 ${best.name}")
                        switchLine(best.base)
                    }
                }
            }.onFailure { RioluLogger.w("Repository", "后台线路探测失败：${it.message}") }
        }
    }

    /** 手动切换线路：换通道等于换站点，重新过校验并静默重登 */
    suspend fun switchLine(target: String) {
        if (!portal.switchLine(target)) return
        lineName.value = portal.activeLineName
        val name = portal.activeLineName
        busy.value = true
        try {
            if (portal.prepare()) {
                val alive = portal.sessionAlive() || silentRelogin()
                if (alive) {
                    markVerified()
                    refreshAll()
                    notice.value = "已切换到$name"
                    lineProbes.value = portal.lineSnapshot()
                    return
                }
            }
            notice.value = "已切换到${name}，会话需要重新登录"
            auth.value = AuthState.LoggedOut
        } catch (error: Exception) {
            // 网络 IO 边界：切线失败不崩，保留提示与当前登录态
            RioluLogger.w("Repository", "切换线路异常", error)
            notice.value = "已切换到${name}，网络异常请稍后重试"
        } finally {
            busy.value = false
        }
    }

    /** 订阅文件写入时间，作为「上次更新」的显示依据 */
    fun refreshSubscribedAt() {
        val file = CoreManager.configFile(context)
        subscribedAt.value = if (file.exists()) file.lastModified() else 0L
    }

    /** 单个节点延迟：TCP 握手耗时，单位毫秒；失败记为超时，不保留旧值 */
    suspend fun measure(name: String) {
        if (name in measuringNames.value) return
        measuringNames.value = measuringNames.value + name
        try {
            val endpoint = loadEndpoints()[name] ?: return
            val value = withContext(Dispatchers.IO) { handshakeDelay(endpoint) }
            if (value != null) {
                delays.value = delays.value + (name to value)
                timeouts.value = timeouts.value + (name to false)
            } else {
                timeouts.value = timeouts.value + (name to true)
            }
        } finally {
            measuringNames.value = measuringNames.value - name
        }
    }

    suspend fun measureAll() {
        if (testing.value) return
        testing.value = true
        try {
            val map = loadEndpoints()
            val targets = nodes.value.mapNotNull { map[it.name] }
            if (targets.isEmpty()) {
                report("本地没有订阅配置，无法测速")
                return
            }
            measuringNames.value = targets.map { it.name }.toSet()
            testProgress.value = TestProgress(done = 0, total = targets.size)
            targets.chunked(6).forEach { chunk ->
                val results = chunk.map { endpoint ->
                    scope.async(Dispatchers.IO) { endpoint.name to handshakeDelay(endpoint) }
                }.awaitAll()
                val ok = results.filter { it.second != null }
                    .associate { it.first to it.second!! }
                val failed = results.filter { it.second == null }
                    .map { it.first }
                if (ok.isNotEmpty()) delays.value = delays.value + ok
                if (failed.isNotEmpty()) {
                    timeouts.value = timeouts.value + failed.associateWith { true }
                }
                if (ok.isNotEmpty()) {
                    timeouts.value = timeouts.value + ok.keys.associateWith { false }
                }
                measuringNames.value = measuringNames.value - chunk.map { it.name }.toSet()
                testProgress.value = testProgress.value?.let { it.copy(done = it.done + chunk.size) }
            }
        } finally {
            measuringNames.value = emptySet()
            testProgress.value = null
            testing.value = false
        }
    }

    suspend fun selectNode(name: String) {
        selected.value = name
        if (CoreManager.running()) {
            coreApi.select(CoreManager.GROUP, name)
        }
    }

    /**
     * 还没有指定节点时的选线：先全量测速，再取延迟最低且没有超时的那一个。
     *
     * 每次都重新测，网络状况随时会变，复用旧结果容易挑到已经不快的节点；
     * 全部测速都失败时退回列表首个节点，由连接流程去暴露实际不可用。
     */
    suspend fun pickBestNode(): String? {
        val candidates = nodes.value
        if (candidates.isEmpty()) return null
        measureAll()
        val best = candidates
            .filter { timeouts.value[it.name] != true }
            .mapNotNull { node -> delays.value[node.name]?.let { node to it } }
            .minByOrNull { it.second }
            ?.first
        val picked = best ?: candidates.first()
        RioluLogger.i("Repository", "未指定节点，测速后选中 ${picked.displayName}")
        return picked.name
    }

    /** 只更新界面上的选中态，实际切换由隧道服务在连接时完成 */
    /** 保存分流设置：只落盘与更新界面状态，隧道重建由调用方决定 */
    fun saveRouting(mode: AppRoutingMode, allowed: Set<String>, denied: Set<String>) {
        val self = context.packageName
        AppRouting.save(context, mode, allowed, denied)
        routingMode.value = mode
        routingAllowed.value = allowed - self
        routingDenied.value = denied - self
    }

    /** 首页与设置页共用的一句话结论 */
    fun routingSummary(): String =
        AppRouting.summary(routingMode.value, routingAllowed.value, routingDenied.value)

    fun markSelected(name: String) {
        selected.value = name
    }

    fun toggleFavorite(name: String) {
        val next = favorites.value.toMutableSet().apply {
            if (!add(name)) remove(name)
        }
        favorites.value = next
        favoritePrefs.edit().putStringSet(KEY_FAVORITES, next).apply()
    }

    suspend fun checkin(): String {
        return try {
            val result = portal.checkin()
            RioluLogger.i("Repository", "签到：${result.message}")
            if (result.ok) refreshUser()
            notice.value = result.message
            result.message
        } catch (error: Exception) {
            val message = "签到失败：${error.message}"
            RioluLogger.w("Repository", "签到异常", error)
            notice.value = message
            message
        }
    }

    fun logout() {
        RioluLogger.i("Repository", "退出登录")
        stopTrafficWatch()
        stopAutoTest()
        stopPlanWatch()
        CoreManager.stop()
        portal.logout()
        user.value = null
        nodes.value = emptyList()
        flowRecords.value = emptyList()
        delays.value = emptyMap()
        selected.value = null
        subscriptionUrl.value = null
        subscribedAt.value = 0L
        planUpdatedAt.value = 0L
        cachePrefs.edit().clear().apply()
        lastError.value = null
        auth.value = AuthState.LoggedOut
    }

    fun postNotice(text: String) {
        notice.value = text
    }

    fun clearNotice() {
        notice.value = null
    }

    private suspend fun fetchDashboard(): String? {
        portal.dashboardHtml()?.let { return it }
        // 会话失效时用保存的凭据重登一次再读
        if (portal.savedEmail() != null && portal.loginWithSaved() is LoginOutcome.Success) {
            return portal.dashboardHtml()
        }
        return null
    }

    private suspend fun loadEndpoints(): Map<String, SubscriptionParser.Endpoint> {
        if (endpoints.isNotEmpty()) return endpoints
        val file = CoreManager.configFile(context)
        if (!file.exists() && !CoreManager.pullSubscription(context, portal)) {
            report("订阅拉取失败，无法测速")
            return emptyMap()
        }
        val parsed = runCatching { SubscriptionParser.endpoints(file.readText()) }
            .onFailure { report("订阅解析失败：${it.message}") }
            .getOrDefault(emptyList())
        endpoints = parsed.associateBy { it.name }
        return endpoints
    }

    private fun handshakeDelay(endpoint: SubscriptionParser.Endpoint): Int? = runCatching {
        // 先解析域名，测到的就只剩握手本身
        val address = InetAddress.getByName(endpoint.server)
        val socket = Socket()
        try {
            val start = System.nanoTime()
            socket.connect(InetSocketAddress(address, endpoint.port), HANDSHAKE_TIMEOUT_MILLIS)
            ((System.nanoTime() - start) / 1_000_000L).toInt()
        } finally {
            runCatching { socket.close() }
        }
    }.getOrNull()

    private fun startTrafficWatch() {
        trafficSocket?.cancel()
        sessionTraffic.value = 0L
        sessionStartedAt.value = System.currentTimeMillis()
        trafficSocket = coreApi.traffic { up, down ->
            speed.value = Speed(up, down)
            sessionTraffic.value = sessionTraffic.value + up + down
        }
    }

    private fun stopTrafficWatch() {
        trafficSocket?.cancel()
        trafficSocket = null
        speed.value = Speed()
        sessionStartedAt.value = 0L
    }

    private fun report(message: String) {
        lastError.value = message
        Diagnostics.note("portal", message)
    }

    private fun loadFavorites(): Set<String> =
        favoritePrefs.getStringSet(KEY_FAVORITES, emptySet()).orEmpty()

    /**
     * 订阅里有三条 vmess 记录是站点公告（客服邮箱、官网地址、支持范围），
     * 它们指向同一个占位服务器，不能当节点用。
     * 真实节点的名字里也会带「官网https」，所以只按开头与邮箱特征识别。
     */
    private fun isNoticeNode(name: String): Boolean =
        name.contains("@") || name.startsWith("官网") || name.startsWith("支持AI")

    private companion object {
        /** 快照可信期：这段时间内冷启动不阻塞在站点校验上 */
        const val CACHE_TRUST_MILLIS = 12 * 60 * 60 * 1000L
        const val KEY_NODES = "nodes"
        const val KEY_USER = "user"
        const val KEY_VERIFIED = "verified_at"

        const val KEY_FAVORITES = "favorites"
        const val HANDSHAKE_TIMEOUT_MILLIS = 3000
        const val PLAN_REFRESH_MILLIS = 30_000L
        const val AUTO_TEST_INTERVAL_MILLIS = 10_000L
    }
}
