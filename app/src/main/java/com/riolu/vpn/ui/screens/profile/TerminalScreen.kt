package com.riolu.vpn.ui.screens.profile

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.riolu.vpn.data.Repository
import com.riolu.vpn.linux.LinuxEvent
import com.riolu.vpn.linux.LinuxSession
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluTopBar
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** 终端页的背景色：与页面里的 xterm 主题一致，加载瞬间不会闪白 */
private val TerminalBackground = Color(0xFF0A0B0D)

/** 终端页面与脚本都来自安装包内 assets，只允许访问这个前缀 */
private const val TERMINAL_ASSET_PREFIX = "file:///android_asset/xterm/"

/**
 * 终端页：本地 Linux 环境里的一个交互 shell。
 *
 * 顶栏固定在页面上方，终端区域单独占满剩余空间；
 * 终端渲染交给 xterm.js，输入输出都经隔离服务里的会话，
 * 与模型跑命令用的是同一套。
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface", "ClickableViewAccessibility")
@Composable
internal fun TerminalScreen(
    repo: Repository,
    onBack: () -> Unit,
    onOpenLinuxEnv: () -> Unit,
) {
    val t = LocalTokens.current
    val bridge = remember { TerminalBridge() }
    var status by remember { mutableStateOf("正在启动本地终端…") }
    var mode by remember { mutableStateOf("") }
    var showInstall by remember { mutableStateOf(false) }
    var canRetry by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    SideEffect {
        bridge.onError = { message ->
            status = "终端页面加载失败：" + message
            canRetry = true
        }
    }

    LaunchedEffect(attempt) {
        status = "正在启动本地终端…"
        showInstall = false
        canRetry = false
        mode = ""
        val env = repo.linuxEnv
        if (!env.isReady()) {
            showInstall = true
            status = "还没有安装本地 Linux 环境，装好后才能打开终端。"
            return@LaunchedEffect
        }
        val opened = env.openInteractive(bridge.cols, bridge.rows)
        if (opened == null) {
            status = "本地终端启动失败，请重试。"
            canRetry = true
            return@LaunchedEffect
        }
        bridge.session = opened
        mode = if (opened.mode == LinuxSession.MODE_ISOLATED) "隔离进程" else "宿主进程（隔离降级）"
        status = ""
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val chars = CharBuffer.allocate(16 * 1024)
        try {
            opened.events.collect { event ->
                when (event) {
                    is LinuxEvent.Output -> {
                        val bytes = ByteBuffer.wrap(event.bytes)
                        while (true) {
                            chars.clear()
                            val result = decoder.decode(bytes, chars, false)
                            chars.flip()
                            if (chars.hasRemaining()) bridge.write(chars.toString())
                            if (!result.isOverflow) break
                        }
                    }

                    is LinuxEvent.Exit -> {
                        bridge.write("\r\n[进程已退出，退出码 " + event.code + "]\r\n")
                        status = "终端会话已结束"
                        canRetry = true
                    }

                    is LinuxEvent.Failure -> {
                        bridge.write("\r\n[出错了：" + event.message + "]\r\n")
                        status = "终端启动失败：" + event.message
                        canRetry = true
                    }
                }
            }
        } finally {
            bridge.session = null
            opened.close()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            bridge.release()
            webView?.destroy()
            webView = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TerminalBackground)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        RioluTopBar(title = "终端", subtitle = mode.ifBlank { null }, onBack = onBack)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        webView = this
                        bridge.web = this
                        isFocusable = true
                        isFocusableInTouchMode = true
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = false
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = false
                        settings.setSupportZoom(false)
                        settings.builtInZoomControls = false
                        settings.displayZoomControls = false
                        settings.textZoom = 100
                        // 页面只加载安装包内的终端资源，禁止任何网络加载与跨源文件访问
                        settings.allowContentAccess = false
                        settings.allowFileAccessFromFileURLs = false
                        settings.allowUniversalAccessFromFileURLs = false
                        settings.blockNetworkLoads = true
                        setBackgroundColor(0xFF0A0B0D.toInt())
                        addJavascriptInterface(bridge, "AndroidBridge")
                        webViewClient = object : WebViewClient() {
                            /** 终端页面不需要跳转，任何导航一律拦下 */
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean = true

                            @Suppress("DEPRECATION")
                            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = true

                            /** 只放行本地 assets 资源，其它请求直接拒绝 */
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): WebResourceResponse? {
                                val url = request?.url?.toString().orEmpty()
                                if (url.startsWith(TERMINAL_ASSET_PREFIX)) return null
                                return WebResourceResponse(
                                    "text/plain",
                                    "utf-8",
                                    403,
                                    "Forbidden",
                                    emptyMap(),
                                    ByteArrayInputStream(ByteArray(0)),
                                )
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (url?.startsWith(TERMINAL_ASSET_PREFIX) != true) {
                                    view?.stopLoading()
                                    return
                                }
                                view?.requestFocus()
                            }
                        }
                        setOnTouchListener { view, _ ->
                            if (!view.hasFocus()) view.requestFocus()
                            false
                        }
                        loadUrl("file:///android_asset/xterm/terminal.html")
                    }
                },
            )
            if (status.isNotEmpty()) {
                RioluCard(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 24.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(RioluSpace.md),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = status,
                            style = RioluType.body,
                            color = t.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                        if (showInstall) {
                            Spacer(modifier = Modifier.height(RioluSpace.sm))
                            RioluButton(
                                text = "去安装 Linux 环境",
                                onClick = onOpenLinuxEnv,
                                style = RioluButtonStyle.Primary,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else if (canRetry) {
                            Spacer(modifier = Modifier.height(RioluSpace.sm))
                            RioluButton(
                                text = "重试",
                                onClick = { attempt += 1 },
                                style = RioluButtonStyle.Primary,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 终端页与 WebView 之间的桥。
 *
 * 页面的按键用 [onInput] 回到会话；会话的输出用 [write] 注入页面。
 * 页面初始化完成前到达的输出先攒在本地，等 [onReady] 再一起写进去，
 * 避免 shell 的启动提示在页面加载期间被丢掉。
 */
internal class TerminalBridge {

    @Volatile
    var web: WebView? = null

    @Volatile
    var session: LinuxSession? = null

    @Volatile
    var cols: Int = 80

    @Volatile
    var rows: Int = 24

    /** 页面脚本报错时回调到界面 */
    var onError: ((String) -> Unit)? = null

    private val lock = Any()
    private var ready = false
    private val pending = StringBuilder()

    /** 把一段输出写进终端 */
    fun write(text: String) {
        if (text.isEmpty()) {
            return
        }
        val view = web
        if (view == null) {
            synchronized(lock) { appendPending(text) }
            return
        }
        view.post {
            val payload = synchronized(lock) {
                if (ready) {
                    text
                } else {
                    appendPending(text)
                    null
                }
            }
            if (payload != null) {
                evaluate(view, payload)
            }
        }
    }

    /** 队列上限：页面一直没就绪时只保留最近的输出，避免无限占用内存 */
    private fun appendPending(text: String) {
        pending.append(text)
        if (pending.length > MAX_PENDING) {
            pending.delete(0, pending.length - MAX_PENDING)
        }
    }

    private fun evaluate(view: WebView, text: String) {
        runCatching {
            view.evaluateJavascript(
                "window.RioluTerminal && window.RioluTerminal.write(" + JSONObject.quote(text) + ");",
                null,
            )
        }
    }

    @JavascriptInterface
    fun onInput(text: String) {
        if (text.isNullOrEmpty()) {
            return
        }
        session?.write(text.toByteArray(StandardCharsets.UTF_8))
    }

    @JavascriptInterface
    fun onInputLine(text: String) {
        onInput(text)
    }

    @JavascriptInterface
    fun onResize(cols: Int, rows: Int) {
        if (cols < 2 || rows < 1) {
            return
        }
        this.cols = cols
        this.rows = rows
        session?.resize(cols, rows)
    }

    @JavascriptInterface
    fun onError(message: String) {
        if (message.isEmpty()) {
            return
        }
        val text = message.take(200)
        web?.post {
            onError?.invoke(text)
        }
    }

    @JavascriptInterface
    fun onReady() {
        val view = web ?: return
        view.post {
            val queued = synchronized(lock) {
                ready = true
                val text = pending.toString()
                pending.setLength(0)
                text
            }
            if (queued.isNotEmpty()) {
                evaluate(view, queued)
            }
        }
    }

    /** 页面销毁时断开引用，避免再把脚本送到已经销毁的 WebView */
    fun release() {
        web = null
        onError = null
    }

    private companion object {
        const val MAX_PENDING = 256 * 1024
    }
}
