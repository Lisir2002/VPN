package com.riolu.vpn.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 内核的控制接口。内核启动后在本机回环地址提供 RESTful 与 WebSocket 接口，
 * 节点选择、延迟测试和实时速率都从这里取。
 */
/** 内核实际生效的隧道配置 */
data class TunState(
    val enable: Boolean,
    val stack: String,
    val device: String,
    val fileDescriptor: Int?,
)

class CoreApi(private val secret: String) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /**
     * 内核若没有采纳传入的凭据，控制接口会拒绝带凭据的请求。
     * 遇到 401/403 时退回不带凭据的请求，之后不再重复尝试。
     */
    @Volatile
    private var authorized = true

    /** 读取单个节点的延迟，单位毫秒；失败返回 null */
    suspend fun delay(name: String, timeoutMillis: Int = 3000): Int? = withContext(Dispatchers.IO) {
        val url = BASE.toHttpUrl().newBuilder()
            .addPathSegment("proxies")
            .addPathSegment(name)
            .addPathSegment("delay")
            .addQueryParameter("url", DELAY_TEST_URL)
            .addQueryParameter("timeout", timeoutMillis.toString())
            .build()
        val request = Request.Builder().url(url).get().build()
        call(request) { response ->
            if (!response.isSuccessful) return@call null
            val json = JSONObject(response.body?.string().orEmpty())
            json.optInt("delay", -1).takeIf { it > 0 }
        }
    }

    /** 在指定分组里选中节点 */
    suspend fun select(group: String, name: String): Boolean = withContext(Dispatchers.IO) {
        val url = BASE.toHttpUrl().newBuilder()
            .addPathSegment("proxies")
            .addPathSegment(group)
            .build()
        val body = """{"name":${JSONObject.quote(name)}}""".toRequestBody(JSON_MEDIA)
        val request = Request.Builder().url(url).put(body).build()
        call(request) { response -> response.isSuccessful } ?: false
    }

    /** 订阅实时速率，回调参数为每秒上下行字节数 */
    fun traffic(onSpeed: (up: Long, down: Long) -> Unit): WebSocket {
        val request = Request.Builder()
            .url("ws://$CONTROLLER/traffic")
            .header("Authorization", "Bearer $secret")
            .build()
        return client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    runCatching {
                        val json = JSONObject(text)
                        onSpeed(json.optLong("up"), json.optLong("down"))
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    // 凭据未被内核采纳时握手会被拒绝，退回不带凭据重连一次
                    if (response?.code == 401 || response?.code == 403) {
                        authorized = false
                        val retry = Request.Builder()
                            .url("ws://$CONTROLLER/traffic")
                            .build()
                        client.newWebSocket(
                            retry,
                            object : WebSocketListener() {
                                override fun onMessage(socket: WebSocket, text: String) {
                                    runCatching {
                                        val json = JSONObject(text)
                                        onSpeed(json.optLong("up"), json.optLong("down"))
                                    }
                                }
                            },
                        )
                    }
                }
            },
        )
    }

    /**
     * 内核当前生效的隧道配置。
     * enable 表示内核有没有开隧道监听，fileDescriptor 是它实际持有的描述符，
     * 这两项决定了系统建的虚拟网卡到底有没有人在读。
     */
    suspend fun tunState(): TunState? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(BASE.toHttpUrl().newBuilder().addPathSegment("configs").build())
            .get()
            .build()
        call(request) { response ->
            if (!response.isSuccessful) return@call null
            val root = JSONObject(response.body?.string().orEmpty())
            val tun = root.optJSONObject("tun") ?: return@call null
            TunState(
                enable = tun.optBoolean("enable"),
                stack = tun.optString("stack"),
                device = tun.optString("device"),
                fileDescriptor = if (tun.has("file-descriptor")) tun.optInt("file-descriptor") else null,
            )
        }
    }

    /** 隧道是否有流量经过：返回当前连接数 */
    suspend fun connectionCount(): Int? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(BASE.toHttpUrl().newBuilder().addPathSegment("connections").build())
            .get()
            .build()
        call(request) { response ->
            if (!response.isSuccessful) return@call null
            JSONObject(response.body?.string().orEmpty())
                .optJSONArray("connections")?.length() ?: 0
        }
    }

    /** 读取内核当前的日志级别 */
    suspend fun logLevel(): String? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(BASE.toHttpUrl().newBuilder().addPathSegment("configs").build())
            .get()
            .build()
        call(request) { response ->
            if (!response.isSuccessful) return@call null
            JSONObject(response.body?.string().orEmpty())
                .optString("log-level")
                .takeIf { it.isNotEmpty() }
        }
    }

    /** 调整运行期的日志级别，不改写配置文件，重启内核后恢复订阅里的设置 */
    suspend fun setLogLevel(level: String): Boolean = withContext(Dispatchers.IO) {
        val body = """{"log-level":${JSONObject.quote(level)}}""".toRequestBody(JSON_MEDIA)
        val request = Request.Builder()
            .url(BASE.toHttpUrl().newBuilder().addPathSegment("configs").build())
            .patch(body)
            .build()
        call(request) { response -> response.isSuccessful } ?: false
    }

    /**
     * 订阅内核运行日志，回调参数为一行日志。
     * 内核的日志不经过应用自己的日志系统，只能从控制接口实时取，
     * 订阅之后产生的日志才会推送过来。
     */
    fun logs(level: String = "info", onLine: (String) -> Unit): WebSocket {
        val request = Request.Builder()
            .url("ws://$CONTROLLER/logs?level=$level")
            .header("Authorization", "Bearer $secret")
            .build()
        return client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    runCatching {
                        val json = JSONObject(text)
                        val payload = json.optString("payload")
                        if (payload.isNotEmpty()) {
                            onLine("[${json.optString("type")}] $payload")
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (response?.code == 401 || response?.code == 403) {
                        authorized = false
                        val retry = Request.Builder()
                            .url("ws://$CONTROLLER/logs?level=$level")
                            .build()
                        client.newWebSocket(
                            retry,
                            object : WebSocketListener() {
                                override fun onMessage(socket: WebSocket, text: String) {
                                    runCatching {
                                        val json = JSONObject(text)
                                        val payload = json.optString("payload")
                                        if (payload.isNotEmpty()) {
                                            onLine("[${json.optString("type")}] $payload")
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            },
        )
    }

    /** 发起请求，必要时按当前鉴权状态重试 */
    private fun <T> call(request: Request, parse: (Response) -> T?): T? {
        val first = runCatching { client.newCall(sign(request)).execute() }.getOrNull()
        if (first != null && first.code != 401 && first.code != 403) {
            return runCatching { first.use(parse) }.getOrNull()
        }
        first?.close()
        authorized = false
        val second = runCatching { client.newCall(sign(request)).execute() }.getOrNull() ?: return null
        return runCatching { second.use(parse) }.getOrNull()
    }

    private fun sign(request: Request): Request =
        if (authorized) request.newBuilder().header("Authorization", "Bearer $secret").build() else request

    private companion object {
        const val CONTROLLER = "127.0.0.1:9099"
        const val BASE = "http://$CONTROLLER"
        const val DELAY_TEST_URL = "http://www.gstatic.com/generate_204"
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
