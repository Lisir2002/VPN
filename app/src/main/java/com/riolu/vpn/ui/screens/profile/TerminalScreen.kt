package com.riolu.vpn.ui.screens.profile

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import com.riolu.vpn.data.Repository
import com.riolu.vpn.linux.LinuxEvent
import com.riolu.vpn.linux.LinuxSession
import com.riolu.vpn.ui.components.RioluTopBar
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluType
import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * 终端页：本地 Linux 环境里的一个交互 shell。
 *
 * 终端渲染交给 xterm.js，页面就一个 WebView；
 * 输入输出都经隔离服务里的会话，与模型跑命令用的是同一套。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun TerminalScreen(
    repo: Repository,
    onBack: () -> Unit,
) {
    val t = LocalTokens.current
    val bridge = remember { TerminalBridge() }
    var status by remember { mutableStateOf("正在连接本地环境…") }
    var mode by remember { mutableStateOf("") }
    var session by remember { mutableStateOf<LinuxSession?>(null) }

    LaunchedEffect(Unit) {
        val env = repo.linuxEnv
        if (!env.isReady()) {
            status = "本地 Linux 环境还没装好，请先到「我的 → Linux 环境」安装。"
            return@LaunchedEffect
        }
        val opened = env.openInteractive(bridge.cols, bridge.rows)
        if (opened == null) {
            status = "隔离服务没有连上，请稍后再试。"
            return@LaunchedEffect
        }
        session = opened
        bridge.session = opened
        mode = if (opened.mode == LinuxSession.MODE_ISOLATED) "隔离进程" else "宿主进程（隔离降级）"
        status = ""
        opened.events.collect { event ->
            when (event) {
                is LinuxEvent.Output -> bridge.write(String(event.bytes, StandardCharsets.UTF_8))
                is LinuxEvent.Exit -> bridge.write("\r\n[进程已退出，退出码 " + event.code + "]\r\n")
                is LinuxEvent.Failure -> bridge.write("\r\n[出错了：" + event.message + "]\r\n")
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0B0D)),
    ) {
        RioluTopBar(title = "终端", subtitle = mode.ifBlank { null }, onBack = onBack)
        if (status.isNotEmpty()) {
            Text(
                text = status,
                style = RioluType.caption,
                color = t.textSecondary,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
            )
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    bridge.web = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = false
                    setBackgroundColor(0xFF0A0B0D.toInt())
                    addJavascriptInterface(bridge, "AndroidBridge")
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            view?.evaluateJavascript(
                                "RioluTerminal.resize(" + bridge.cols + "," + bridge.rows + ")",
                                null,
                            )
                        }
                    }
                    loadUrl("file:///android_asset/xterm/terminal.html")
                }
            },
        )
    }
}

/**
 * 终端页与 WebView 之间的桥。
 *
 * 页面的输入通过 [onInput] 与 [onInputLine] 回到会话，
 * 会话的输出再通过 [write] 注入页面。
 */
@SuppressLint("SetJavaScriptEnabled")
private class TerminalBridge {

    var web: WebView? = null
    var session: LinuxSession? = null
    var cols: Int = 80
    var rows: Int = 24

    /** 把一段输出写进终端 */
    fun write(text: String) {
        val view = web ?: return
        view.post {
            runCatching {
                view.evaluateJavascript("RioluTerminal.write(" + JSONObject.quote(text) + ")", null)
            }
        }
    }

    @JavascriptInterface
    fun onInput(text: String) {
        session?.write(text.toByteArray(StandardCharsets.UTF_8))
    }

    @JavascriptInterface
    fun onInputLine(text: String) {
        session?.write(text.toByteArray(StandardCharsets.UTF_8))
    }

    @JavascriptInterface
    fun onResize(cols: Int, rows: Int) {
        this.cols = cols
        this.rows = rows
        session?.resize(cols, rows)
    }

    @JavascriptInterface
    fun onReady() {
        web?.post {
            runCatching {
                web?.evaluateJavascript("RioluTerminal.resize(" + this.cols + "," + this.rows + ")", null)
            }
        }
    }
}
