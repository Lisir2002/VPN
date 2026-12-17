package com.riolu.vpn.data

import android.content.Context
import com.riolu.vpn.core.model.AuthState
import com.riolu.vpn.core.model.FlowRecord
import com.riolu.vpn.core.model.UserSummary
import com.riolu.vpn.core.model.PortalResult
import com.riolu.vpn.log.Diagnostics
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.LineProbe
import com.riolu.vpn.net.LoginOutcome
import com.riolu.vpn.net.PortalClient
import com.riolu.vpn.net.PortalParser
import com.riolu.vpn.net.SecretStore
import com.riolu.vpn.vpn.CoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/** refreshUser 的三态返回：区分网络失败与会话失效，调用方据此决定是否登出 */
enum class RefreshOutcome { Ok, NetworkError, SessionExpired }

/**
 * 账号域仓储：登录 / 会话 / 用户 / 签到 / 流量明细 / 线路 / 快照缓存。
 *
 * 三态（Ok / NetworkError / Denied）下只有业务确认（Denied）才登出，
 * 网络瞬断一律保留本地状态与快照；退出登录会清掉本地订阅配置。
 */
class AccountRepository(
    private val context: Context,
    private val portal: PortalClient,
    private val store: SecretStore,
    val notice: MutableStateFlow<String?>,
    val lastError: MutableStateFlow<String?>,
    val busy: MutableStateFlow<Boolean>,
    private val nodes: NodeRepository,
    private val appUpdate: AppUpdateRepository,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 冷启动快照：账号先拿上次的顶上，站点校验在后台慢慢跑 */
    private val cachePrefs = context.getSharedPreferences("riolu_cache", Context.MODE_PRIVATE)

    /** 游客模式偏好：单独存放，退出登录清缓存时不会把它一起清掉 */
    private val guestPrefs = context.getSharedPreferences("riolu_guest", Context.MODE_PRIVATE)

    val auth = MutableStateFlow<AuthState>(AuthState.Checking)
    val user = MutableStateFlow<UserSummary?>(null)
    val flowRecords = MutableStateFlow<List<FlowRecord>>(emptyList())
    val planRefreshing = MutableStateFlow(false)
    val planUpdatedAt = MutableStateFlow(0L)
    val subscriptionUrl = MutableStateFlow<String?>(null)

    /** 启动动画上的提示：选择线路、校验会话、同步数据 */
    val startupHint = MutableStateFlow("正在选择可用线路")

    /** 当前线路名与全部线路的探测结果 */
    val lineName = MutableStateFlow(portal.activeLineName)
    val lineProbes = MutableStateFlow<List<LineProbe>>(emptyList())

    private var planJob: Job? = null

    init {
        restoreUserCache()
    }

    /** 上次校验通过距今是否还在可信期内 */
    fun cacheTrusted(): Boolean {
        val verified = cachePrefs.getLong(KEY_VERIFIED, 0L)
        return user.value != null && System.currentTimeMillis() - verified < CACHE_TRUST_MILLIS
    }

    fun markVerified() {
        cachePrefs.edit().putLong(KEY_VERIFIED, System.currentTimeMillis()).apply()
    }

    /** 把上次看到的账号读回内存，界面可以先显示内容再等刷新 */
    private fun restoreUserCache() {
        store.get(KEY_USER_CACHE)?.let { raw ->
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

    fun saveUserCache(summary: UserSummary?) {
        if (summary == null) {
            store.remove(KEY_USER_CACHE)
            return
        }
        store.put(
            KEY_USER_CACHE,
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
                if (guestMode()) {
                    RioluLogger.i("Repository", "游客模式进入，未登录使用本地功能")
                    auth.value = AuthState.Guest
                } else {
                    auth.value = AuthState.LoggedOut
                }
                scope.launch { runCatching { portal.prepare() } }
                return
            }
            if (cacheTrusted()) {
                RioluLogger.i("Repository", "本地快照可用，先进入主界面")
                startupHint.value = "正在同步账号与节点"
                auth.value = AuthState.LoggedIn
                startPlanWatch()
                appUpdate.scheduleSilentUpdateCheck()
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
            when (val alive = portal.sessionAlive()) {
                is PortalResult.Ok -> {
                    if (alive.value) {
                        proceedToMain("会话有效，进入主界面")
                    } else {
                        when (silentRelogin()) {
                            LoginOutcome.Success -> proceedToMain("静默重登成功，进入主界面")
                            LoginOutcome.NetworkError -> handleBootstrapNetworkError()
                            is LoginOutcome.Failure -> fallbackToLogin("会话已失效，回到登录页")
                        }
                    }
                }
                is PortalResult.NetworkError -> handleBootstrapNetworkError()
                is PortalResult.Denied -> {
                    when (silentRelogin()) {
                        LoginOutcome.Success -> proceedToMain("静默重登成功，进入主界面")
                        LoginOutcome.NetworkError -> handleBootstrapNetworkError()
                        is LoginOutcome.Failure -> fallbackToLogin("会话已失效，回到登录页")
                    }
                }
            }
        } catch (error: Exception) {
            // 网络 IO 边界：弱网时不能让启动协程裸崩；仍在校验中就退回登录页
            RioluLogger.e("Repository", "启动流程异常", error)
            if (auth.value is AuthState.Checking) {
                startupHint.value = "网络异常，未能完成启动校验"
                auth.value = AuthState.LoggedOut
            }
        }
    }

    /** 启动校验通过，进入主界面并开始后台同步 */
    private fun proceedToMain(log: String) {
        RioluLogger.i("Repository", log)
        startupHint.value = "正在同步账号与节点"
        auth.value = AuthState.LoggedIn
        markVerified()
        startPlanWatch()
        appUpdate.scheduleSilentUpdateCheck()
        scope.launch { refreshAll() }
        backgroundLineOptimize()
    }

    /** 启动时网络异常：有快照进快照，无快照给网络提示而非「会话失效」 */
    private fun handleBootstrapNetworkError() {
        if (cacheTrusted()) {
            RioluLogger.w("Repository", "启动时网络异常，沿用本地快照")
            startupHint.value = "正在同步账号与节点"
            auth.value = AuthState.LoggedIn
            startPlanWatch()
            appUpdate.scheduleSilentUpdateCheck()
            scope.launch { verifySession() }
            backgroundLineOptimize()
        } else {
            startupHint.value = "网络异常，请检查网络后重试"
            auth.value = AuthState.LoggedOut
        }
    }

    private fun fallbackToLogin(log: String) {
        RioluLogger.w("Repository", log)
        auth.value = AuthState.LoggedOut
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
            when (refreshUser(quiet = true)) {
                RefreshOutcome.Ok -> {
                    markVerified()
                    nodes.refreshNodes()
                    refreshFlow()
                }
                RefreshOutcome.NetworkError -> {
                    // 瞬断不登出，沿用本地快照，下次周期再验
                    RioluLogger.w("Repository", "后台校验遇网络异常，沿用本地快照")
                }
                RefreshOutcome.SessionExpired -> {
                    RioluLogger.w("Repository", "后台校验确认会话失效，回到登录页")
                    auth.value = AuthState.LoggedOut
                }
            }
        } catch (error: Exception) {
            // 保持本地登录态与快照，只记日志
            RioluLogger.w("Repository", "后台校验异常，沿用本地快照", error)
        }
    }

    private suspend fun silentRelogin(): LoginOutcome {
        if (portal.savedEmail() == null) return LoginOutcome.Failure("未保存账号")
        return portal.loginWithSaved()
    }

    /** 登录页预填用：上次记住的账号 */
    fun savedEmail(): String? = portal.savedEmail()

    /** 是否处于游客模式：不登录也能进入应用 */
    fun guestMode(): Boolean = guestPrefs.getBoolean(KEY_GUEST, false)

    /** 不登录直接进入应用；已登录时忽略 */
    fun enterGuest() {
        if (auth.value is AuthState.LoggedIn) return
        guestPrefs.edit().putBoolean(KEY_GUEST, true).apply()
        stopPlanWatch()
        RioluLogger.i("Repository", "选择游客模式，不登录进入应用")
        auth.value = AuthState.Guest
    }

    suspend fun login(email: String, password: String, remember: Boolean): String? {
        busy.value = true
        val error: String? = try {
            when (val outcome = portal.login(email, password, remember)) {
                is LoginOutcome.Success -> {
                    RioluLogger.i("Repository", "登录成功")
                    guestPrefs.edit().putBoolean(KEY_GUEST, false).apply()
                    auth.value = AuthState.LoggedIn
                    startPlanWatch()
                    refreshAll()
                    null
                }
                is LoginOutcome.Failure -> {
                    RioluLogger.w("Repository", "登录失败：${outcome.message}")
                    outcome.message
                }
                LoginOutcome.NetworkError -> {
                    RioluLogger.w("Repository", "登录网络异常")
                    "网络异常，请检查网络后重试"
                }
            }
        } catch (error: Exception) {
            // 网络 IO 边界：把异常转成登录页可展示的失败文案
            RioluLogger.e("Repository", "登录异常", error)
            "网络异常，请稍后重试"
        } finally {
            busy.value = false
        }
        if (error == null) {
            // 换账号登录后强制用新账号的订阅覆盖本地配置，不沿用旧账号的节点
            nodes.updateSubscription()
        }
        return error
    }

    suspend fun refreshAll() {
        busy.value = true
        try {
            refreshUser()
            nodes.refreshNodes()
            refreshFlow()
            nodes.refreshSubscribedAt()
        } catch (error: Exception) {
            report("数据刷新失败：${error.message}")
            RioluLogger.w("Repository", "刷新异常", error)
        } finally {
            busy.value = false
        }
    }

    /** 只读账号信息：我的页面与签到后只需要这一项；quiet 时不弹错误提示 */
    suspend fun refreshUser(quiet: Boolean = false): RefreshOutcome {
        planRefreshing.value = true
        try {
            return when (val r = fetchDashboard()) {
                is PortalResult.Ok -> {
                    user.value = PortalParser.userSummary(r.value)
                    subscriptionUrl.value = PortalParser.subscriptionUrl(r.value)
                    planUpdatedAt.value = System.currentTimeMillis()
                    saveUserCache(user.value)
                    RefreshOutcome.Ok
                }
                is PortalResult.NetworkError -> {
                    if (!quiet) report("账号信息读取失败：网络异常，已保留上次数据")
                    RefreshOutcome.NetworkError
                }
                is PortalResult.Denied -> {
                    if (!quiet) report("账号信息读取失败，会话可能已失效")
                    RefreshOutcome.SessionExpired
                }
            }
        } catch (error: Exception) {
            if (!quiet) report("账号信息读取失败：${error.message}")
            RioluLogger.w("Repository", "账号信息读取异常", error)
            return RefreshOutcome.NetworkError
        } finally {
            planRefreshing.value = false
        }
    }

    suspend fun refreshFlow(): Boolean = when (val r = portal.flowHtml()) {
        is PortalResult.Ok -> {
            flowRecords.value = PortalParser.flowRecords(r.value)
            true
        }
        is PortalResult.NetworkError -> {
            // 瞬断保留旧列表，不清空、不报会话失效
            report("流量明细刷新失败（网络异常），已保留上次数据")
            false
        }
        is PortalResult.Denied -> {
            // 会话异常交由 verifySession 统一裁决，这里同样保留旧数据
            report("流量明细读取失败，会话可能已失效")
            false
        }
    }

    /**
     * 套餐余量与节点订阅一起同步。
     *
     * 两件事都从门户来，分两次点没有意义；结果按实际成败给一句话，
     * 一项失败不拖累另一项。
     */
    suspend fun syncAccountAndSubscription(): Boolean {
        if (busy.value || planRefreshing.value) return false
        val userOutcome = refreshUser(quiet = true)
        val userOk = userOutcome == RefreshOutcome.Ok
        val subResult = nodes.updateSubscription()
        val subOk = subResult is com.riolu.vpn.net.SubscriptionOutcome.Success
        val subMessage = (subResult as? com.riolu.vpn.net.SubscriptionOutcome.Failed)
            ?.failure
            ?.message
        notice.value = when {
            userOk && subOk -> "套餐与订阅已同步"
            subOk -> "订阅已更新，账号信息稍后重试"
            userOk -> "套餐已刷新，订阅更新失败"
            else -> subMessage ?: when (userOutcome) {
                RefreshOutcome.NetworkError -> "网络异常，请检查网络后重试"
                RefreshOutcome.SessionExpired -> "登录态已过期，请重新登录"
                RefreshOutcome.Ok -> "同步失败，请稍后重试"
            }
        }
        return userOk || subOk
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
        guestPrefs.edit().putBoolean(KEY_GUEST, false).apply()
        stopPlanWatch()
        nodes.clearOnLogout()
        CoreManager.stop()
        portal.logout()
        user.value = null
        flowRecords.value = emptyList()
        subscriptionUrl.value = null
        planUpdatedAt.value = 0L
        store.remove(KEY_USER_CACHE)
        cachePrefs.edit().clear().apply()
        lastError.value = null
        auth.value = AuthState.LoggedOut
    }

    /** 套餐余量与门户保持同步：登录期间每半分钟读一次 */
    fun startPlanWatch() {
        if (planJob?.isActive == true) return
        planJob = scope.launch {
            while (isActive) {
                delay(PLAN_REFRESH_MILLIS)
                if (auth.value is AuthState.LoggedIn) refreshUser(quiet = true)
            }
        }
    }

    fun stopPlanWatch() {
        planJob?.cancel()
        planJob = null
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
    fun backgroundLineOptimize() {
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
                when (val alive = portal.sessionAlive()) {
                    is PortalResult.Ok -> {
                        val ok = alive.value || silentRelogin() is LoginOutcome.Success
                        if (ok) {
                            markVerified()
                            refreshAll()
                            notice.value = "已切换到$name"
                            lineProbes.value = portal.lineSnapshot()
                            return
                        }
                    }
                    is PortalResult.NetworkError -> {
                        notice.value = "已切换到${name}，网络异常请稍后重试"
                        return
                    }
                    is PortalResult.Denied -> {
                        if (silentRelogin() is LoginOutcome.Success) {
                            markVerified()
                            refreshAll()
                            notice.value = "已切换到$name"
                            lineProbes.value = portal.lineSnapshot()
                            return
                        }
                    }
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

    private suspend fun fetchDashboard(): PortalResult<String> =
        when (val first = portal.dashboardHtml()) {
            is PortalResult.Ok -> first
            is PortalResult.NetworkError -> first
            is PortalResult.Denied -> when (val re = silentRelogin()) {
                LoginOutcome.Success ->
                    when (val retry = portal.dashboardHtml()) {
                        is PortalResult.Ok -> retry
                        is PortalResult.NetworkError -> retry
                        is PortalResult.Denied -> retry
                    }
                LoginOutcome.NetworkError -> PortalResult.NetworkError("网络异常")
                is LoginOutcome.Failure -> first
            }
        }

    private fun report(message: String) {
        lastError.value = message
        Diagnostics.note("portal", message)
    }

    private companion object {
        /** 快照可信期：这段时间内冷启动不阻塞在站点校验上 */
        const val CACHE_TRUST_MILLIS = 12 * 60 * 60 * 1000L
        const val KEY_USER_CACHE = "account_user"
        const val KEY_VERIFIED = "verified_at"
        const val KEY_GUEST = "guest_mode"
        const val PLAN_REFRESH_MILLIS = 30_000L
    }
}
