package com.riolu.vpn.net

import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.core.model.PortalResult
import com.riolu.vpn.log.RioluLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed interface LoginOutcome {
    data object Success : LoginOutcome
    data class Failure(val message: String) : LoginOutcome
    /** 网络层失败：IOException 时返回，不再伪装成业务失败 */
    data object NetworkError : LoginOutcome
}

/** 门户接口失败：消息可以直接展示给用户 */
class PortalException(message: String) : Exception(message)

/** 签到结果：成功时带上当日排名与获得的流量 */
data class CheckinResult(
    val ok: Boolean,
    val top: String?,
    val traffic: String?,
    val message: String,
)

/**
 * 门户客户端。
 *
 * 站点是会话式的网页门户：先过 WAF 的等待页拿到挑战 Cookie，再从登录页取 CSRF，
 * 之后所有请求带 Cookie 与 CSRF 访问。
 */
class PortalClient(
    private val cookieJar: PersistentCookieJar,
    private val store: SecretStore,
) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        // 重定向由 execute 逐跳校验后手动跟随，这里关闭 OkHttp 的自动跟随
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val prepareMutex = Mutex()

    /** 探测线路用的短超时客户端，避免某条死线拖住整个启动 */
    private val probeClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /**
     * 当前请求使用的线路。四条线的后端是同一套门户，
     * 区别只在网络通道，换线等于换站点，会话 Cookie 需要重新建立。
     */
    @Volatile
    private var base: String = store.get(KEY_LINE) ?: LINES.first().base

    /** 当前线路的通道名，界面上只用这一句 */
    val activeLineName: String
        get() = LINES.firstOrNull { it.base == base }?.name ?: LINES.first().name

    /** 当前线路地址 */
    val activeBase: String
        get() = base

    /** 各线路最近一次的探测结果，未探测过为 null */
    @Volatile
    private var lastProbes: Map<String, Long?> = emptyMap()

    /** 全部线路的当前快照，不发起网络请求 */
    fun lineSnapshot(): List<LineProbe> = LINES.map { line ->
        LineProbe(
            name = line.name,
            base = line.base,
            latencyMs = lastProbes[line.base],
            active = line.base == base,
        )
    }

    /** 逐条探测并刷新快照，设置页打开时调用 */
    suspend fun probeLines(): List<LineProbe> = withContext(Dispatchers.IO) {
        val results = LINES.map { line -> async { line to probeLatency(line.base) } }.awaitAll()
        lastProbes = results.associate { it.first.base to it.second }
        lineSnapshot()
    }

    /** 手动切换线路；换了通道等于换了站点，会话要重新建立 */
    fun switchLine(target: String): Boolean {
        if (target == base || LINES.none { it.base == target }) return false
        base = target
        csrfToken = ""
        store.put(KEY_LINE, target)
        RioluLogger.w("Portal", "手动切换线路：${activeLineName}")
        return true
    }

    @Volatile
    private var csrfToken: String = ""

    /** 站点校验是否已放行；放行后本次进程内不必再等 */
    @Volatile
    private var gateReady: Boolean = false

    /**
     * 启动时选定线路。
     *
     * 先只探上一次保存的线路：通了就直接沿用，不等其余通道的探测结果，
     * 把全量探测留到进主界面之后的后台做；上次线路超时再全量探测挑最优。
     */
    suspend fun selectLine(): String = withContext(Dispatchers.IO) {
        val current = base
        if (probeLatency(current) != null) {
            RioluLogger.i("Portal", "上次线路可用：$activeLineName")
            return@withContext activeLineName
        }
        RioluLogger.w("Portal", "上次线路超时，全量探测其余通道")
        val results = LINES.map { line -> async { line to probeLatency(line.base) } }.awaitAll()
        val reachable = results.filter { it.second != null }
        val chosen = reachable.minByOrNull { it.second!! }?.first?.base
        if (chosen != null && chosen != current) {
            base = chosen
            csrfToken = ""
            store.put(KEY_LINE, chosen)
            RioluLogger.w("Portal", "线路切换：${LINES.first { it.base == chosen }.name}")
        } else {
            RioluLogger.w("Portal", "无可用新线路，保留 $activeLineName")
        }
        activeLineName
    }

    /** 门户自带的轻量探测端点，不受等待页拦截；失败返回 null */
    private suspend fun probeLatency(target: String): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url("$target/LatencyTest?nocache=${System.currentTimeMillis()}")
                .get()
                .build()
            val start = System.nanoTime()
            val ok = probeClient.newCall(request).execute().use { response ->
                response.code / 100 == 2
            }
            if (!ok) null else (System.nanoTime() - start) / 1_000_000L
        }.getOrNull()
    }

    /**
     * 启动时就把站点校验跑起来，一直重试到放行。
     *
     * 放行条件是服务端按挑战 Cookie 里的时间戳开门，这段等待无法缩短，
     * 但可以在后台跑完，让界面不必阻塞在这五秒上。
     */
    suspend fun warmUp() = withContext(Dispatchers.IO) {
        var page = runCatching { execute(getRequest("/")) }.getOrNull() ?: return@withContext
        var waited = 0L
        while (page.code == 503 && waited < CHALLENGE_MAX_MILLIS) {
            delay(CHALLENGE_STEP_MILLIS)
            waited += CHALLENGE_STEP_MILLIS
            page = runCatching { execute(getRequest("/")) }.getOrNull() ?: break
        }
        gateReady = page.code == 200
        Unit
    }

    /**
     * 过 WAF 等待页并取得 CSRF。
     * 挑战未放行时每半秒重试一次，放行即返回，不会多等。
     * 网络异常按失败返回，不向上抛，弱网时调用方不崩溃。
     */
    suspend fun prepare(): Boolean = prepareMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                var page = execute(getRequest("/login"))
                var waited = 0L
                while (page.code == 503 && waited < CHALLENGE_MAX_MILLIS) {
                    delay(CHALLENGE_STEP_MILLIS)
                    waited += CHALLENGE_STEP_MILLIS
                    page = execute(getRequest("/login"))
                }
                gateReady = page.code == 200
                if (page.code != 200) {
                    RioluLogger.w("Portal", "站点校验未通过：HTTP ${page.code}")
                    return@withContext false
                }
                csrfToken = PortalParser.csrf(page.body).orEmpty()
                csrfToken.isNotEmpty()
            } catch (error: IOException) {
                RioluLogger.w("Portal", "站点校验失败：${error.message}")
                false
            }
        }
    }

    suspend fun login(email: String, password: String, remember: Boolean): LoginOutcome =
        withContext(Dispatchers.IO) {
            try {
                if (csrfToken.isEmpty() && !prepare()) {
                    return@withContext LoginOutcome.Failure("无法连接站点")
                }
                val payload = JSONObject()
                    .put("email", email)
                    .put("password", password)
                    .put("remember", remember)
                    .toString()
                var result = execute(postJson("/login", payload))
                if (result.code == 419) {
                    if (!prepare()) return@withContext LoginOutcome.Failure("会话已过期，请重试")
                    result = execute(postJson("/login", payload))
                }
                val json = runCatching { JSONObject(result.body) }.getOrNull()
                if (json?.optInt("code") == 1) {
                    if (remember) {
                        store.put(KEY_EMAIL, email)
                        store.put(KEY_PASSWORD, password)
                    } else {
                        store.remove(KEY_EMAIL)
                        store.remove(KEY_PASSWORD)
                    }
                    LoginOutcome.Success
                } else {
                    RioluLogger.w("Portal", "登录失败：HTTP ${result.code}")
                    val message = json?.optString("message")?.takeIf { it.isNotBlank() }
                    LoginOutcome.Failure(message ?: "登录失败（HTTP ${result.code}）")
                }
            } catch (error: IOException) {
                RioluLogger.w("Portal", "登录请求异常：${error.message}")
                LoginOutcome.NetworkError
            }
        }

    /** 用保存的凭据静默重新登录 */
    suspend fun loginWithSaved(): LoginOutcome {
        val email = store.get(KEY_EMAIL) ?: return LoginOutcome.Failure("未保存账号")
        val password = store.get(KEY_PASSWORD) ?: return LoginOutcome.Failure("未保存账号")
        return login(email, password, true)
    }

    fun savedEmail(): String? = store.get(KEY_EMAIL)

    suspend fun sessionAlive(): PortalResult<Boolean> = withContext(Dispatchers.IO) {
        try {
            val result = execute(getRequest("/dashboard"))
            if (result.code == 200 && result.body.contains("var user")) {
                PortalResult.Ok(true)
            } else {
                // 200 无 "var user" 或 419 均为业务上会话已死，不是网络问题
                PortalResult.Ok(false)
            }
        } catch (error: IOException) {
            RioluLogger.w("Portal", "会话校验异常：${error.message}")
            PortalResult.NetworkError("网络异常：${error.message}")
        }
    }

    /** 首页内容；未登录时会被重定向到登录页，这里只认真正的首页 */
    suspend fun dashboardHtml(): PortalResult<String> = withContext(Dispatchers.IO) {
        try {
            val result = execute(getRequest("/dashboard"))
            if (result.code == 200 && result.body.contains("var user")) {
                PortalResult.Ok(result.body)
            } else {
                PortalResult.Denied("未登录或会话已失效（HTTP ${result.code}）")
            }
        } catch (error: IOException) {
            RioluLogger.w("Portal", "读取首页失败：${error.message}")
            PortalResult.NetworkError("网络异常：${error.message}")
        }
    }

    suspend fun flowHtml(): PortalResult<String> = withContext(Dispatchers.IO) {
        try {
            val result = execute(getRequest("/flow"))
            if (result.code == 200 && result.body.contains("<table")) {
                PortalResult.Ok(result.body)
            } else {
                PortalResult.Denied("流量明细页异常（HTTP ${result.code}）")
            }
        } catch (error: IOException) {
            RioluLogger.w("Portal", "读取流量明细失败：${error.message}")
            PortalResult.NetworkError("网络异常：${error.message}")
        }
    }

    suspend fun nodes(): List<NodeInfo> = withContext(Dispatchers.IO) {
        val result = try {
            execute(ajaxRequest("/ajax/header/servers"))
        } catch (error: IOException) {
            throw PortalException("节点接口网络异常：${error.message}")
        }
        if (result.code != 200) {
            throw PortalException("节点接口返回 HTTP ${result.code}")
        }
        val json = runCatching { JSONObject(result.body) }.getOrNull()
            ?: throw PortalException("节点接口返回的不是 JSON，会话可能已失效")
        val array = json.optJSONArray("data")
            ?: throw PortalException("节点接口缺少数据段")
        buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(
                    NodeInfo(
                        id = item.optLong("id"),
                        type = item.optString("type"),
                        name = item.optString("name"),
                        rate = item.optString("rate"),
                        online = item.optInt("is_online") == 1,
                    )
                )
            }
        }
    }

    /** 每日签到 */
    suspend fun checkin(): CheckinResult = withContext(Dispatchers.IO) {
        val result = try {
            execute(postJson("/ajax/checkin", "{}"))
        } catch (error: IOException) {
            RioluLogger.w("Portal", "签到请求异常：${error.message}")
            return@withContext CheckinResult(false, null, null, "签到失败：网络异常")
        }
        val json = runCatching { JSONObject(result.body) }.getOrNull()
            ?: return@withContext CheckinResult(false, null, null, "签到失败（HTTP ${result.code}）")
        if (json.optInt("code") != 1) {
            val message = json.optString("message").takeIf { it.isNotBlank() } ?: "签到失败"
            return@withContext CheckinResult(false, null, null, message)
        }
        val top = json.opt("top")?.toString()?.takeIf { it != "null" && it.isNotBlank() }
        val traffic = when (val data = json.opt("data")) {
            is JSONObject -> data.opt("traffic")?.toString() ?: data.opt("data")?.toString()
            null -> null
            else -> data.toString()
        }?.takeIf { it != "null" && it.isNotBlank() }
        val message = buildString {
            append("签到成功")
            if (top != null) append("，你是今天第 $top 位签到的用户")
            if (traffic != null) append("，获得 $traffic MB 流量")
        }
        CheckinResult(true, top, traffic, message)
    }

    /**
     * 拉取订阅。订阅服务只认 Clash 风格的 User-Agent，
     * 默认 UA 会返回 403 与 PLEASE CHANGE CLIENT。
     *
     * 订阅地址取自门户页面，属于外部输入：只放行 https 且 host 在
     * 门户线路域名白名单内的地址，其余一律按失败返回，防止被篡改的
     * 页面把客户端引去任意站点。
     */
    suspend fun subscriptionYaml(url: String): SubscriptionOutcome = withContext(Dispatchers.IO) {
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null || !isAllowedSubscriptionUrl(url)) {
            // 订阅地址带凭据参数，只记 scheme/host，不落完整 URL
            val failure = SubscriptionFailure(
                SubscriptionIssue.HostBlocked,
                "订阅域名未在放行范围内",
                scheme = parsed?.scheme,
                host = parsed?.host,
            )
            RioluLogger.w("Portal", "订阅地址校验未通过，已拒绝：${failure.diagnosticSummary()}")
            return@withContext SubscriptionOutcome.Failed(failure)
        }
        val request = Request.Builder()
            .url(parsed)
            .header("User-Agent", CLASH_USER_AGENT)
            .get()
            .build()
        try {
            val result = execute(request)
            if (result.code != 200) {
                val failure = SubscriptionFailure(
                    SubscriptionIssue.HttpError,
                    "订阅接口返回 HTTP ${result.code}",
                    httpCode = result.code,
                    scheme = parsed.scheme,
                    host = parsed.host,
                )
                RioluLogger.w("Portal", "拉取订阅失败：${failure.diagnosticSummary()}")
                return@withContext SubscriptionOutcome.Failed(failure)
            }
            if (result.body.isBlank()) {
                val failure = SubscriptionFailure(
                    SubscriptionIssue.EmptyBody,
                    "订阅内容为空",
                    scheme = parsed.scheme,
                    host = parsed.host,
                )
                RioluLogger.w("Portal", "拉取订阅失败：${failure.diagnosticSummary()}")
                return@withContext SubscriptionOutcome.Failed(failure)
            }
            if (isSubscriptionChallengePage(result.body)) {
                val failure = SubscriptionFailure(
                    SubscriptionIssue.EmptyBody,
                    "订阅内容为空或被挑战页拦截",
                    scheme = parsed.scheme,
                    host = parsed.host,
                )
                RioluLogger.w("Portal", "拉取订阅失败：${failure.diagnosticSummary()}")
                return@withContext SubscriptionOutcome.Failed(failure)
            }
            SubscriptionOutcome.Success(result.body)
        } catch (error: IOException) {
            val failure = SubscriptionFailure(
                SubscriptionIssue.Network,
                "网络异常，请检查网络后重试",
                scheme = parsed.scheme,
                host = parsed.host,
            )
            RioluLogger.w("Portal", "拉取订阅网络异常：${failure.diagnosticSummary()}")
            SubscriptionOutcome.Failed(failure)
        }
    }

    private fun isSubscriptionChallengePage(body: String): Boolean {
        val lower = body.trimStart().lowercase()
        return lower.startsWith("<html") ||
            lower.startsWith("<!doctype html") ||
            lower.contains("please change client")
    }

    fun logout() {
        cookieJar.clear()
        store.remove(KEY_EMAIL)
        store.remove(KEY_PASSWORD)
        csrfToken = ""
    }

    private fun getRequest(path: String): Request = Request.Builder()
        .url("$base$path")
        .header("Referer", "$base$path")
        .get()
        .build()

    private fun ajaxRequest(path: String): Request = Request.Builder()
        .url("$base$path")
        .header("Accept", "application/json")
        .header("X-Requested-With", "XMLHttpRequest")
        .header("Referer", "$base/dashboard")
        .get()
        .build()

    private fun postJson(path: String, body: String): Request = Request.Builder()
        .url("$base$path")
        .header("Accept", "application/json")
        .header("Content-Type", "application/json")
        .header("X-Requested-With", "XMLHttpRequest")
        .header("X-CSRF-TOKEN", csrfToken)
        .header("Referer", "$base/dashboard")
        .post(body.toRequestBody(JSON_MEDIA))
        .build()

    private data class HttpResult(val code: Int, val body: String)

    /**
     * 执行请求并手动跟随重定向：每一跳都要求 https 且主机在门户域名白名单内，
     * 避免被篡改的响应把带凭据的请求引到其它域名或明文通道。
     */
    private fun execute(request: Request): HttpResult {
        var current = request
        var hops = 0
        while (true) {
            client.newCall(current).execute().use { response ->
                val location = response.header("Location")
                if (response.code !in REDIRECT_CODES || location.isNullOrBlank()) {
                    return HttpResult(response.code, response.body?.string().orEmpty())
                }
                if (++hops > MAX_REDIRECTS) {
                    throw IOException("重定向次数过多")
                }
                val next = current.url.resolve(location) ?: throw IOException("重定向地址无效")
                if (!next.isHttps || !isAllowedSubscriptionHost(next.host)) {
                    throw IOException("重定向目标未通过校验：" + next.host)
                }
                val builder = current.newBuilder().url(next)
                if (response.code == 303 || (response.code in 301..302 && current.method == "POST")) {
                    builder.get()
                }
                current = builder.build()
            }
        }
    }

    internal companion object {
        /** 门户线路池：同一套后端，四条独立通道互为备份 */
        val LINES = listOf(
            PortalLine("https://user.riolu-node.link", "CloudFront 通道"),
            PortalLine("https://user.riolu.work", "Cloudflare 通道"),
            PortalLine("https://app.rioluiii.link", "Cloudflare 备用通道"),
            PortalLine("https://portal.riolu00.link", "直连通道"),
        )
        /** 订阅地址白名单：取自门户线路 base 的域名，其余一律拒绝 */
        val ALLOWED_SUBSCRIPTION_HOSTS: Set<String> =
            LINES.mapNotNull { it.base.toHttpUrlOrNull()?.host }.toSet()

        /** 门户下发的订阅服务域名：与门户线路不同主机，允许其下任意子域 */
        val ALLOWED_SUBSCRIPTION_SUFFIXES: Set<String> = setOf("0443.org.uk")

        /** 订阅主机校验：精确匹配门户线路域名，或匹配受信任的订阅服务域名后缀 */
        internal fun isAllowedSubscriptionHost(host: String): Boolean {
            val normalized = host.lowercase()
            if (normalized in ALLOWED_SUBSCRIPTION_HOSTS) return true
            return ALLOWED_SUBSCRIPTION_SUFFIXES.any { suffix ->
                normalized == suffix || normalized.endsWith(".$suffix")
            }
        }

        /** 订阅地址校验：必须 https 且 host 在门户线路域名白名单内 */
        internal fun isAllowedSubscriptionUrl(raw: String): Boolean {
            val parsed = raw.toHttpUrlOrNull() ?: return false
            return parsed.isHttps && isAllowedSubscriptionHost(parsed.host)
        }
        /** 手动跟随重定向的状态码与次数上限 */
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private const val MAX_REDIRECTS = 5
        const val KEY_LINE = "portal_line"
        const val CLASH_USER_AGENT = "clash-verge/v2.5.1"
        const val KEY_EMAIL = "portal_email"
        const val KEY_PASSWORD = "portal_password"
        /** 放行通常需要约五秒，半秒一探既不上头也不会多等 */
        const val CHALLENGE_STEP_MILLIS = 400L
        const val CHALLENGE_MAX_MILLIS = 12_000L
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}

/** 门户线路：后端同一套，网络通道不同 */
data class PortalLine(val base: String, val name: String)

/** 线路的探测快照：延迟为 null 表示探测不通 */
data class LineProbe(
    val name: String,
    val base: String,
    val latencyMs: Long?,
    val active: Boolean,
) {
    val reachable: Boolean get() = latencyMs != null
}
