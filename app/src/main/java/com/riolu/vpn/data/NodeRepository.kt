package com.riolu.vpn.data

import android.content.Context
import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.core.model.PortalResult
import com.riolu.vpn.core.model.TestProgress
import com.riolu.vpn.log.Diagnostics
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.PortalClient
import com.riolu.vpn.net.PortalParser
import com.riolu.vpn.net.SecretStore
import com.riolu.vpn.net.SubscriptionFailure
import com.riolu.vpn.net.SubscriptionIssue
import com.riolu.vpn.net.SubscriptionOutcome
import com.riolu.vpn.net.SubscriptionParser
import com.riolu.vpn.net.dashboardSubscriptionFailure
import com.riolu.vpn.net.diagnosticSummary
import com.riolu.vpn.vpn.CoreApi
import com.riolu.vpn.vpn.CoreManager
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
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 节点域仓储：节点列表 / 收藏 / 测速 / 端点 / 选优 / 自动测速。
 *
 * 与账号域仅在「订阅同步 → 刷新节点」一处衔接；
 * UI 反馈（notice/lastError/busy）经 facade 注入的同一引用上报。
 */
class NodeRepository(
    private val context: Context,
    private val store: SecretStore,
    private val portal: PortalClient,
    private val coreApi: CoreApi,
    private val notice: MutableStateFlow<String?>,
    private val lastError: MutableStateFlow<String?>,
    private val busy: MutableStateFlow<Boolean>,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 旧版本明文保存的收藏与节点快照，首次读取时迁移进加密存储并清掉明文 */
    private val legacyFavoritePrefs = context.getSharedPreferences("riolu_favorites", Context.MODE_PRIVATE)
    private val legacyCachePrefs = context.getSharedPreferences("riolu_cache", Context.MODE_PRIVATE)

    val nodes = MutableStateFlow<List<NodeInfo>>(emptyList())
    val delays = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** 测速超时的节点：列表上标红，与「还没测过」的灰状态区分开 */
    val timeouts = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** 正在测速的节点，卡片上转圈而不是把延迟清空 */
    val measuringNames = MutableStateFlow<Set<String>>(emptySet())

    /** 全量测速的进度，非空表示正在测：done 为已测完的节点数，total 为总数 */
    val testProgress = MutableStateFlow<TestProgress?>(null)
    val selected = MutableStateFlow<String?>(null)
    val favorites = MutableStateFlow(loadFavorites())
    val testing = MutableStateFlow(false)

    /** 本机订阅配置的最后写入时间，0 表示还没拉过订阅 */
    val subscribedAt = MutableStateFlow(0L)

    private var endpoints: Map<String, SubscriptionParser.Endpoint> = emptyMap()
    private var autoTestJob: Job? = null

    init {
        refreshSubscribedAt()
        restoreNodesCache()
    }

    /** 把上次看到的节点读回内存，界面可以先显示内容再等刷新 */
    fun restoreNodesCache() {
        readEncrypted(KEY_NODES, legacyCachePrefs)?.let { raw ->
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
        store.put(KEY_NODES, array.toString())
    }

    /** 先读加密存储；没有时把旧明文迁移过来并清理 */
    private fun readEncrypted(key: String, legacy: android.content.SharedPreferences): String? {
        store.get(key)?.let { return it }
        val plain = legacy.getString(key, null) ?: return null
        store.put(key, plain)
        legacy.edit().remove(key).apply()
        return plain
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

    /**
     * 从门户拉取订阅原文；订阅地址解析、网络请求与本地配置写入都收口在 data 层。
     */
    suspend fun fetchSubscriptionYaml(): SubscriptionOutcome = withContext(Dispatchers.IO) {
        repeat(2) {
            val dashboard = when (val r = portal.dashboardHtml()) {
                is PortalResult.Ok -> r.value
                is PortalResult.NetworkError, is PortalResult.Denied ->
                    return@withContext checkNotNull(dashboardSubscriptionFailure(r))
            }
            val url = PortalParser.subscriptionUrl(dashboard)
                ?: return@withContext SubscriptionOutcome.Failed(
                    SubscriptionIssue.ParseFailed,
                    "订阅地址解析失败，门户页面可能已更新",
                )
            when (val subscription = portal.subscriptionYaml(url)) {
                is SubscriptionOutcome.Success -> return@withContext subscription
                is SubscriptionOutcome.Failed -> return@withContext subscription
            }
        }
        SubscriptionOutcome.Failed(SubscriptionIssue.Unknown, "订阅获取失败，请稍后重试")
    }

    /**
     * 连接前保证本地有可用订阅配置：已有配置直接复用，缺失时才拉取并交给内核侧写入。
     */
    suspend fun ensureSubscriptionConfig(): SubscriptionOutcome {
        if (CoreManager.ensureConfig(context)) return SubscriptionOutcome.Success("")
        return when (val fetched = fetchSubscriptionYaml()) {
            is SubscriptionOutcome.Success -> {
                if (CoreManager.installSubscription(context, fetched.yaml)) {
                    fetched
                } else {
                    val failure = SubscriptionFailure(
                        SubscriptionIssue.LocalWriteFailed,
                        "本地配置写入失败",
                    )
                    reportFailure(failure)
                    SubscriptionOutcome.Failed(failure)
                }
            }
            is SubscriptionOutcome.Failed -> {
                reportFailure(fetched.failure)
                fetched
            }
        }
    }

    /**
     * 重新拉取订阅并同步节点列表。
     *
     * 已建立的隧道不会被打断：新配置只对下一次连接生效，
     * 正在用的时候更新订阅不应该让用户掉线；失败时保留旧节点与缓存。
     */
    suspend fun updateSubscription(): SubscriptionOutcome {
        if (busy.value) {
            return SubscriptionOutcome.Failed(
                SubscriptionIssue.Unknown,
                "正在同步订阅，请稍后重试",
            )
        }
        busy.value = true
        val result = try {
            when (val fetched = fetchSubscriptionYaml()) {
                is SubscriptionOutcome.Success -> {
                    if (!CoreManager.installSubscription(context, fetched.yaml)) {
                        val failure = SubscriptionFailure(
                            SubscriptionIssue.LocalWriteFailed,
                            "本地配置写入失败",
                        )
                        reportFailure(failure)
                        SubscriptionOutcome.Failed(failure)
                    } else {
                        endpoints = emptyMap()
                        delays.value = emptyMap()
                        refreshSubscribedAt()
                        refreshNodes()
                        if (CoreManager.running()) {
                            notice.value = "订阅已更新，重新连接后生效"
                        }
                        fetched
                    }
                }
                is SubscriptionOutcome.Failed -> {
                    reportFailure(fetched.failure)
                    fetched
                }
            }
        } finally {
            busy.value = false
        }
        return result
    }

    /** 订阅文件写入时间，作为「上次更新」的显示依据 */
    fun refreshSubscribedAt() {
        val file = CoreManager.configFile(context)
        subscribedAt.value = if (file.exists()) file.lastModified() else 0L
    }

    /** 单个节点延迟，单位毫秒；失败记为超时，不保留旧值 */
    suspend fun measure(name: String) {
        if (name in measuringNames.value) return
        measuringNames.value = measuringNames.value + name
        try {
            val value = measureNode(name)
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
        RioluLogger.i("Repository", "开始全量测速：${nodes.value.size} 个节点")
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
                    scope.async(Dispatchers.IO) { endpoint.name to measureNode(endpoint.name, endpoint) }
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
            RioluLogger.i(
                "Repository",
                "全量测速结束：成功 ${delays.value.size} 个，超时 ${timeouts.value.count { it.value }} 个",
            )
        }
    }

    suspend fun selectNode(name: String) {
        RioluLogger.i("Repository", "选择节点：$name")
        selected.value = name
        if (CoreManager.running()) {
            val group = CoreManager.mainGroup(context)
            if (!coreApi.selectNode(group, name)) {
                RioluLogger.w("Repository", "内核节点选择未生效：$name")
            }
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

    fun markSelected(name: String) {
        selected.value = name
    }

    fun toggleFavorite(name: String) {
        val next = favorites.value.toMutableSet().apply {
            if (!add(name)) remove(name)
        }
        favorites.value = next
        saveFavorites(next)
    }

    private fun saveFavorites(names: Set<String>) {
        val array = JSONArray()
        names.forEach { array.put(it) }
        store.put(KEY_FAVORITES, array.toString())
    }

    /**
     * 连接期间持续测当前节点：连上先测一次，之后每十秒一次。
     * 隧道已建立时走内核的延迟接口，测到的是经过节点的真实延迟；
     * 内核接口不可用时退回直接对节点服务器做握手测量。
     */
    fun startAutoTest(node: String) {
        autoTestJob?.cancel()
        autoTestJob = scope.launch {
            while (isActive) {
                val target = selected.value?.takeIf { it.isNotBlank() } ?: node
                if (target.isNotBlank()) measureCurrent(target)
                delay(AUTO_TEST_INTERVAL_MILLIS)
            }
        }
    }

    fun stopAutoTest() {
        autoTestJob?.cancel()
        autoTestJob = null
    }

    suspend fun measureCurrent(name: String) {
        val value = measureNode(name)
        if (value != null) {
            delays.value = delays.value + (name to value)
            // 当前节点能测通，说明之前记下的超时已经失效
            if (timeouts.value[name] == true) timeouts.value = timeouts.value + (name to false)
        } else if (CoreManager.running()) {
            timeouts.value = timeouts.value + (name to true)
        }
    }

    /** 退出登录时清节点侧会话态与本地订阅配置；收藏是用户本地偏好，保留 */
    fun clearOnLogout() {
        nodes.value = emptyList()
        delays.value = emptyMap()
        timeouts.value = emptyMap()
        measuringNames.value = emptySet()
        selected.value = null
        subscribedAt.value = 0L
        endpoints = emptyMap()
        stopAutoTest()
        store.remove(KEY_NODES)
        legacyCachePrefs.edit().remove("nodes").apply()
        CoreManager.clearLocalConfig(context)
    }

    private suspend fun loadEndpoints(): Map<String, SubscriptionParser.Endpoint> {
        if (endpoints.isNotEmpty()) return endpoints
        val file = CoreManager.configFile(context)
        when (val config = ensureSubscriptionConfig()) {
            is SubscriptionOutcome.Failed -> {
                reportFailure(config.failure)
                return emptyMap()
            }
            is SubscriptionOutcome.Success -> Unit
        }
        val parsed = runCatching { SubscriptionParser.endpoints(file.readText()) }
            .onFailure { report("订阅解析失败：${it.message}") }
            .getOrDefault(emptyList())
        endpoints = parsed.associateBy { it.name }
        return endpoints
    }

    /**
     * 测一个节点的延迟：内核运行时走控制接口的真实代理延迟测试，
     * 能反映节点是否真的可用；内核未运行时只能退回 TCP 握手，仅代表端口可达。
     */
    private suspend fun measureNode(
        name: String,
        endpoint: SubscriptionParser.Endpoint? = null,
    ): Int? {
        if (CoreManager.running()) return coreApi.delay(name)
        val target = endpoint ?: withContext(Dispatchers.IO) { loadEndpoints()[name] } ?: return null
        return withContext(Dispatchers.IO) { handshakeDelay(target) }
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

    private fun report(message: String) {
        lastError.value = message
        Diagnostics.note("portal", message)
    }

    private fun reportFailure(failure: SubscriptionFailure) {
        lastError.value = failure.message
        Diagnostics.note("portal", "订阅失败：${failure.diagnosticSummary()}")
    }

    private fun loadFavorites(): Set<String> {
        readEncrypted(KEY_FAVORITES, legacyFavoritePrefs)?.let { raw ->
            val parsed = runCatching {
                val array = JSONArray(raw)
                buildSet {
                    for (index in 0 until array.length()) add(array.optString(index))
                }.filterTo(mutableSetOf()) { it.isNotBlank() }
            }.getOrNull()
            if (parsed != null) return parsed
        }
        val legacy = legacyFavoritePrefs.getStringSet("favorites", emptySet()).orEmpty()
        if (legacy.isNotEmpty()) {
            saveFavorites(legacy)
            legacyFavoritePrefs.edit().remove("favorites").apply()
        }
        return legacy
    }

    /**
     * 订阅里有三条 vmess 记录是站点公告（客服邮箱、官网地址、支持范围），
     * 它们指向同一个占位服务器，不能当节点用。
     * 真实节点的名字里也会带「官网https」，所以只按开头与邮箱特征识别。
     */
    private fun isNoticeNode(name: String): Boolean =
        name.contains("@") || name.startsWith("官网") || name.startsWith("支持AI")

    private companion object {
        const val KEY_NODES = "node_cache"
        const val KEY_FAVORITES = "node_favorites"
        const val HANDSHAKE_TIMEOUT_MILLIS = 3000
        const val AUTO_TEST_INTERVAL_MILLIS = 10_000L
    }
}
