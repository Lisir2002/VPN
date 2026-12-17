package com.riolu.vpn.ui.screens.profile

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.riolu.vpn.data.Repository
import com.riolu.vpn.linux.LinuxEvent
import com.riolu.vpn.linux.LinuxSession
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.ColorTokens
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.progressColor
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.ui.theme.warningColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

/** 终端页面与脚本都来自安装包内 assets，只允许访问这个前缀 */
private const val TERMINAL_ASSET_PREFIX = "file:///android_asset/xterm/"

private const val MIN_FONT_SIZE = 12
private const val MAX_FONT_SIZE = 20
private const val DEFAULT_FONT_SIZE = 14

/** 首次打开终端时写入画布的品牌欢迎横幅，仅首个标签展示 */
private val TERMINAL_BANNER = buildString {
    append("\r\n")
    append("\u001b[38;5;79m  ╭──────────────────────────────╮\u001b[0m\r\n")
    append("\u001b[38;5;79m  │\u001b[0m  \u001b[1mRIOLU\u001b[0m \u001b[38;5;250mTERMINAL\u001b[0m \u001b[2m· Alpine 3.25.1\u001b[0m  \u001b[38;5;79m│\u001b[0m\r\n")
    append("\u001b[38;5;79m  │\u001b[0m  \u001b[2m本地会话 · 内置 PostgreSQL 19\u001b[0m        \u001b[38;5;79m│\u001b[0m\r\n")
    append("\u001b[38;5;79m  ╰──────────────────────────────╯\u001b[0m\r\n")
    append("\u001b[2m  输入命令开始，下方快捷键常驻底部。\u001b[0m\r\n\r\n")
}

/** 一个终端标签的完整状态；各自的会话、任务与输出面板互不影响 */
private data class TerminalTab(
    val id: String,
    val title: String,
    val phase: TerminalPhase,
    val modeLabel: String = "",
    val session: LinuxSession? = null,
    val job: Job? = null,
)

/**
 * 终端页：本地 Linux 环境里的多个交互 shell 标签。
 *
 * 顶栏、标签栏、设置面板与快捷栏跟随应用当前主题令牌，终端画布固定使用
 * 深色配色保证阅读对比；每个标签保留独立的 xterm 面板与滚动缓冲，
 * 会话结束或失败时在画布上给出明确状态与重连入口。
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface", "ClickableViewAccessibility")
@Composable
internal fun TerminalScreen(
    repo: Repository,
    onBack: () -> Unit,
    onOpenLinuxEnv: () -> Unit,
) {
    val context = LocalContext.current
    val tokens = LocalTokens.current
    val scope = rememberCoroutineScope()
    val bridge = remember { TerminalBridge() }
    val tabs = remember {
        mutableStateListOf(TerminalTab(id = "term-1", title = "term-1", phase = TerminalPhase.Starting))
    }
    var activeId by remember { mutableStateOf("term-1") }
    var nextTabNumber by remember { mutableIntStateOf(2) }
    var fontSize by remember { mutableIntStateOf(DEFAULT_FONT_SIZE) }
    var showSettings by remember { mutableStateOf(false) }
    var modifierState by remember { mutableStateOf(TerminalModifier.NONE) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    val drafts = remember { mutableStateMapOf<String, String>() }
    val histories = remember { mutableMapOf<String, TerminalCommandHistory>() }
    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var bannerWritten by remember { mutableStateOf(false) }

    fun updateTab(id: String, transform: (TerminalTab) -> TerminalTab) {
        val index = tabs.indexOfFirst { it.id == id }
        if (index in tabs.indices) {
            tabs[index] = transform(tabs[index])
        }
    }

    fun historyFor(id: String): TerminalCommandHistory = histories.getOrPut(id) { TerminalCommandHistory() }

    fun startSession(tabId: String, showBanner: Boolean) {
        val env = repo.linuxEnv
        if (!env.isReady()) {
            updateTab(tabId) {
                it.copy(phase = TerminalPhase.NeedInstall, session = null, job = null, modeLabel = "")
            }
            return
        }
        updateTab(tabId) {
            it.copy(phase = TerminalPhase.Starting, session = null, job = null, modeLabel = "")
        }
        bridge.createSession(tabId)
        if (showBanner && !bannerWritten) {
            bannerWritten = true
            bridge.write(tabId, TERMINAL_BANNER)
        }
        val job = scope.launch {
            val opened = env.openInteractive(bridge.cols, bridge.rows)
            if (opened == null) {
                updateTab(tabId) {
                    it.copy(phase = TerminalPhase.Failed("无法创建终端会话，请检查 Linux 环境后重试"), session = null, job = null)
                }
                RioluLogger.w("Terminal", "openInteractive 返回空")
                return@launch
            }
            if (!isActive) {
                opened.close()
                return@launch
            }
            updateTab(tabId) {
                it.copy(
                    session = opened,
                    phase = TerminalPhase.Running,
                    modeLabel = if (opened.mode == LinuxSession.MODE_ISOLATED) "独立进程" else "兼容模式",
                )
            }
            RioluLogger.i("Terminal", "终端会话已启动 tab=$tabId mode=${opened.mode}")
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE)
            val chars = CharBuffer.allocate(16 * 1024)
            val tail = StringBuilder()
            var firstOutputLogged = false
            try {
                opened.events.collect { event ->
                    when (event) {
                        is LinuxEvent.Output -> {
                            val bytes = ByteBuffer.wrap(event.bytes)
                            while (true) {
                                chars.clear()
                                val result = decoder.decode(bytes, chars, false)
                                chars.flip()
                                if (chars.hasRemaining()) {
                                    val text = chars.toString()
                                    if (!firstOutputLogged) {
                                        firstOutputLogged = true
                                        RioluLogger.i("Terminal", "收到首批输出 tab=$tabId：" + text.take(200))
                                    }
                                    if (tail.length < 4096) tail.append(text.take(4096 - tail.length))
                                    bridge.write(tabId, text)
                                }
                                if (!result.isOverflow) break
                            }
                        }

                        is LinuxEvent.Exit -> {
                            val notice = "\r\n\u001b[2m[会话已结束，退出码 " + event.code + "]\u001b[0m\r\n"
                            bridge.write(tabId, notice)
                            updateTab(tabId) {
                                it.copy(phase = TerminalPhase.Ended(event.code), session = null, job = null)
                            }
                            RioluLogger.w(
                                "Terminal",
                                "终端会话结束 tab=$tabId mode=${opened.mode} exit=${event.code} output=" +
                                    tail.toString().trim().takeLast(1500),
                            )
                        }

                        is LinuxEvent.Failure -> {
                            bridge.write(tabId, "\r\n\u001b[31m[启动失败：" + event.message + "]\u001b[0m\r\n")
                            updateTab(tabId) {
                                it.copy(phase = TerminalPhase.Failed(event.message), session = null, job = null)
                            }
                            RioluLogger.e("Terminal", "终端启动失败 tab=$tabId：" + event.message)
                        }
                    }
                }
            } catch (_: CancellationException) {
                // 标签关闭或页面退出时取消收集，由关闭方负责结束会话
            } finally {
                opened.close()
                val current = tabs.firstOrNull { it.id == tabId }
                if (current?.session === opened) {
                    updateTab(tabId) { it.copy(session = null) }
                }
            }
        }
        updateTab(tabId) { it.copy(job = job) }
    }

    fun sendInput(text: String) {
        if (text.isEmpty()) return
        val tab = tabs.firstOrNull { it.id == activeId } ?: return
        if (tab.phase != TerminalPhase.Running) return
        tab.session?.write(text.toByteArray(StandardCharsets.UTF_8))
    }

    fun sendCurrentInput() {
        val tab = tabs.firstOrNull { it.id == activeId } ?: return
        if (tab.phase != TerminalPhase.Running) return
        val line = drafts[activeId].orEmpty()
        val modifier = modifierState
        if (line.isNotEmpty()) historyFor(activeId).add(line)
        val payload = TerminalKeyLogic.sendPayload(line, modifier)
        drafts[activeId] = ""
        modifierState = TerminalModifier.NONE
        tab.session?.write(payload.toByteArray(StandardCharsets.UTF_8))
        runCatching { inputFocus.requestFocus() }
        keyboard?.show()
    }

    fun pasteIntoInput() {
        val tab = tabs.firstOrNull { it.id == activeId }
        if (tab?.phase != TerminalPhase.Running) return
        val pasted = readClipboardText(context)
        if (pasted.isNullOrEmpty()) {
            Toast.makeText(context, "剪贴板没有可粘贴的文字", Toast.LENGTH_SHORT).show()
            return
        }
        val sanitized = pasted.replace("\r\n", "\n").replace('\r', '\n').trimEnd('\n')
        if (sanitized.isEmpty()) return
        drafts[activeId] = drafts[activeId].orEmpty() + sanitized
        historyFor(activeId).reset()
        runCatching { inputFocus.requestFocus() }
        keyboard?.show()
    }

    fun historyPrevious() {
        val tab = tabs.firstOrNull { it.id == activeId } ?: return
        if (tab.phase != TerminalPhase.Running) return
        val previous = historyFor(activeId).previous(drafts[activeId].orEmpty())
        if (previous != null) drafts[activeId] = previous
    }

    fun historyNext() {
        val tab = tabs.firstOrNull { it.id == activeId } ?: return
        if (tab.phase != TerminalPhase.Running) return
        val next = historyFor(activeId).next()
        if (next != null) drafts[activeId] = next
    }

    fun reconnect(tabId: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        tab.job?.cancel()
        tab.session?.close()
        bridge.write(tabId, "\r\n\u001b[2m[重新连接当前会话…]\u001b[0m\r\n")
        startSession(tabId, showBanner = false)
    }

    fun closeTab(tabId: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        tab.job?.cancel()
        tab.session?.close()
        bridge.disposeSession(tabId)
        val ids = tabs.map { it.id }
        val next = TerminalTabLogic.activeAfterClose(ids, tabId, activeId)
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index >= 0) tabs.removeAt(index)
        drafts.remove(tabId)
        histories.remove(tabId)
        if (next == null) {
            onBack()
        } else {
            activeId = next
        }
    }

    fun addTab() {
        val number = nextTabNumber
        nextTabNumber = number + 1
        val id = TerminalTabLogic.title(number)
        tabs.add(TerminalTab(id = id, title = id, phase = TerminalPhase.Starting))
        activeId = id
        startSession(id, showBanner = false)
    }

    SideEffect {
        bridge.onError = { message ->
            updateTab(activeId) { it.copy(phase = TerminalPhase.Failed("终端界面加载失败：" + message)) }
            RioluLogger.e("Terminal", "终端界面错误：" + message)
        }
        bridge.onInputListener = { text -> sendInput(text) }
        bridge.onResizeListener = { cols, rows ->
            tabs.firstOrNull { it.id == activeId }?.session?.resize(cols, rows)
        }
        bridge.onTerminalTap = {
            val tab = tabs.firstOrNull { it.id == activeId }
            if (tab?.phase == TerminalPhase.Running) {
                runCatching { inputFocus.requestFocus() }
                keyboard?.show()
            }
        }
    }

    LaunchedEffect(Unit) {
        startSession("term-1", showBanner = true)
    }

    LaunchedEffect(activeId) {
        modifierState = TerminalModifier.NONE
        bridge.setActive(activeId)
    }

    LaunchedEffect(fontSize) {
        bridge.applyFontSize(fontSize)
    }

    LaunchedEffect(tokens, webView) {
        webView?.setBackgroundColor(terminalSurface(tokens).toArgbInt())
        bridge.applyTheme(tokens)
    }

    DisposableEffect(Unit) {
        onDispose {
            tabs.forEach { tab ->
                tab.job?.cancel()
                tab.session?.close()
            }
            bridge.release()
            webView?.destroy()
            webView = null
        }
    }

    val activeTab = tabs.firstOrNull { it.id == activeId } ?: tabs.firstOrNull()
    val phase = activeTab?.phase ?: TerminalPhase.NeedInstall
    val statusColor = phaseColor(tokens, phase)
    val subtitle = when (val current = phase) {
        TerminalPhase.Starting -> "正在连接…"
        TerminalPhase.Running -> (activeTab?.modeLabel?.takeIf { it.isNotBlank() } ?: "本地会话") + " · 运行中"
        is TerminalPhase.Ended -> "运行结束 · 退出码 " + current.code
        is TerminalPhase.Failed -> "启动失败"
        TerminalPhase.NeedInstall -> "等待准备运行环境"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.bgBase)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        TerminalTopBar(
            title = "终端",
            subtitle = subtitle,
            statusColor = statusColor,
            settingsOpen = showSettings,
            onBack = onBack,
            onToggleSettings = { showSettings = !showSettings },
        )

        TerminalTabBar(
            tabs = tabs,
            activeId = activeId,
            onSelect = { activeId = it },
            onClose = { closeTab(it) },
            onAdd = { addTab() },
        )

        if (showSettings) {
            TerminalSettingsPanel(
                fontSize = fontSize,
                canReconnect = phase is TerminalPhase.Running || phase is TerminalPhase.Ended,
                onFontDown = { if (fontSize > MIN_FONT_SIZE) fontSize -= 1 },
                onFontUp = { if (fontSize < MAX_FONT_SIZE) fontSize += 1 },
                onHideKeyboard = { keyboard?.hide() },
                onClear = { bridge.clearScreen(activeId) },
                onPaste = { pasteIntoInput() },
                onReconnect = { activeTab?.let { reconnect(it.id) } },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(terminalSurface(tokens)),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { webContext ->
                    WebView(webContext).apply {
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
                        setBackgroundColor(terminalSurface(tokens).toArgbInt())
                        addJavascriptInterface(bridge, "AndroidBridge")
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean = true

                            @Suppress("DEPRECATION")
                            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = true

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
                                // 页面脚本可能已经通过 onReady 通知过，这里兜底再触发一次，两者幂等
                                bridge.markPageReady()
                            }
                        }
                        val touchSlop = ViewConfiguration.get(webContext).scaledTouchSlop
                        var downX = 0f
                        var downY = 0f
                        setOnTouchListener { _, event ->
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = event.x
                                    downY = event.y
                                }
                                MotionEvent.ACTION_UP -> {
                                    val dx = event.x - downX
                                    val dy = event.y - downY
                                    if (dx * dx + dy * dy <= touchSlop * touchSlop) {
                                        bridge.onTerminalTap?.invoke()
                                    }
                                }
                            }
                            false
                        }
                        val initialTheme = "bg=" + Uri.encode(terminalSurface(tokens).toCssHex()) +
                            "&fg=" + Uri.encode(terminalForeground(tokens).toCssHex()) +
                            "&dark=1"
                        loadUrl("file:///android_asset/xterm/terminal.html?" + initialTheme)
                    }
                },
            )

            if (phase == TerminalPhase.Starting) {
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(20.dp))
                        .background(tokens.bgSurface)
                        .border(1.dp, tokens.border, RoundedCornerShape(20.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 1.6.dp,
                        color = tokens.warningColor,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = (activeTab?.title ?: "终端") + " 正在启动本地终端…",
                        style = TextStyle(fontSize = 13.sp),
                        color = tokens.textSecondary,
                    )
                }
            }

            when (val current = phase) {
                TerminalPhase.NeedInstall -> {
                    val upgradePending = repo.linuxEnv.upgradePending()
                    TerminalOverlayCard(
                        icon = RioluIcons.download,
                        title = if (upgradePending) "需要先升级 Linux 环境" else "还没有本地 Linux 环境",
                        message = if (upgradePending) {
                            "当前环境包版本较旧，升级时会自动备份并校验记忆数据，完成后即可打开多标签终端。"
                        } else {
                            "先下载安装内置 PostgreSQL 的 Alpine 运行环境，装好后就能打开多标签终端，也能让模型在里面执行命令。"
                        },
                        primaryText = if (upgradePending) "去升级 Linux 环境" else "去安装 Linux 环境",
                        onPrimary = onOpenLinuxEnv,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                is TerminalPhase.Failed -> TerminalOverlayCard(
                    icon = RioluIcons.warning,
                    title = "终端启动失败",
                    message = current.message,
                    scrollableMessage = true,
                    primaryText = "重新连接",
                    onPrimary = { activeTab?.let { reconnect(it.id) } },
                    secondaryText = "查看运行环境",
                    onSecondary = onOpenLinuxEnv,
                    modifier = Modifier.align(Alignment.Center),
                )

                else -> Unit
            }

            if (phase is TerminalPhase.Ended) {
                val ended = phase as TerminalPhase.Ended
                val normal = ended.code == 0
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(tokens.bgSurface)
                        .border(1.dp, if (normal) tokens.border else tokens.dangerColor.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                        .padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(if (normal) tokens.bgFill else tokens.status.dangerFill),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = RioluIcons.warning,
                            contentDescription = null,
                            tint = if (normal) tokens.textSecondary else tokens.dangerColor,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(9.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "会话已结束",
                            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.height(1.dp))
                        Text(
                            text = "退出码 " + ended.code + "，上方保留了最后输出",
                            style = TextStyle(fontSize = 11.sp),
                            color = tokens.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    TerminalPillButton(
                        text = "重连",
                        filled = true,
                        enabled = true,
                        onClick = { activeTab?.let { reconnect(it.id) } },
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    TerminalPillButton(
                        text = "关闭",
                        filled = false,
                        enabled = true,
                        onClick = { activeTab?.let { closeTab(it.id) } },
                    )
                }
            }
        }

        if (phase == TerminalPhase.Running) {
            TerminalInputBar(
                value = drafts[activeId].orEmpty(),
                onValueChange = {
                    drafts[activeId] = it
                    historyFor(activeId).reset()
                },
                focusRequester = inputFocus,
                onSend = { sendCurrentInput() },
                onHistoryPrevious = { historyPrevious() },
                onHistoryNext = { historyNext() },
            )
        }

        TerminalQuickKeys(
            enabled = phase == TerminalPhase.Running,
            modifier = modifierState,
            onModifierClick = { target ->
                modifierState = if (modifierState == target) TerminalModifier.NONE else target
            },
            onKey = { sequence ->
                val current = modifierState
                val output = if (current == TerminalModifier.NONE) {
                    sequence
                } else {
                    TerminalKeyLogic.transform(sequence, current) ?: sequence
                }
                sendInput(output)
                modifierState = TerminalModifier.NONE
            },
            onHistoryPrevious = { historyPrevious() },
            onHistoryNext = { historyNext() },
            onPaste = { pasteIntoInput() },
            onClear = { bridge.clearScreen(activeId) },
        )
    }
}

/** 顶栏：返回、标题、当前标签状态、设置入口 */
@Composable
private fun TerminalTopBar(
    title: String,
    subtitle: String,
    statusColor: Color,
    settingsOpen: Boolean,
    onBack: () -> Unit,
    onToggleSettings: () -> Unit,
) {
    val tokens = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(54.dp)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onBack,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = RioluIcons.back,
                contentDescription = "返回",
                tint = tokens.textPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp),
                color = tokens.textPrimary,
                maxLines = 1,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = subtitle,
                    style = TextStyle(fontSize = 11.sp),
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        TerminalIconButton(
            icon = RioluIcons.settings,
            description = "终端设置",
            highlighted = settingsOpen,
            onClick = onToggleSettings,
        )
        Spacer(modifier = Modifier.width(6.dp))
    }
}

@Composable
private fun TerminalIconButton(
    icon: ImageVector,
    description: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val tokens = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, label = "termIconScale")
    Box(
        modifier = Modifier
            .size(38.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(if (highlighted || pressed) tokens.bgFill else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (highlighted) tokens.textPrimary else tokens.textSecondary,
            modifier = Modifier.size(19.dp),
        )
    }
}

/** 会话标签栏：状态点、标签名、关闭按钮，右侧固定新建按钮，标签多时横向滚动 */
@Composable
private fun TerminalTabBar(
    tabs: List<TerminalTab>,
    activeId: String,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onAdd: () -> Unit,
) {
    val tokens = LocalTokens.current
    val scroll = rememberScrollState()
    LaunchedEffect(tabs.size) {
        if (tabs.size > 1) {
            scroll.animateScrollTo(scroll.maxValue)
        }
    }
    Column(modifier = Modifier.fillMaxWidth().background(tokens.bgBase)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(44.dp).padding(start = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(scroll),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEach { tab ->
                    val active = tab.id == activeId
                    val dot = phaseColor(tokens, tab.phase)
                    Row(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (active) tokens.status.warningFill else tokens.bgFill)
                            .border(
                                width = if (active) 1.5.dp else 1.dp,
                                color = if (active) tokens.warningColor else tokens.border.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(11.dp),
                            )
                            .clickable { onSelect(tab.id) }
                            .padding(start = 9.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dot),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = tab.title,
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = if (active) tokens.textPrimary else tokens.textSecondary,
                            maxLines = 1,
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .clickable { onClose(tab.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = RioluIcons.close,
                                contentDescription = "关闭 " + tab.title,
                                tint = if (active) tokens.textSecondary else tokens.textTertiary,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(tokens.bgSurface)
                    .border(1.dp, tokens.border, RoundedCornerShape(10.dp))
                    .clickable(onClick = onAdd),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = RioluIcons.plus,
                    contentDescription = "新建终端标签",
                    tint = tokens.textPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(tokens.border.copy(alpha = 0.55f)),
        )
    }
}

/** 字号与常用操作面板 */
@Composable
private fun TerminalSettingsPanel(
    fontSize: Int,
    canReconnect: Boolean,
    onFontDown: () -> Unit,
    onFontUp: () -> Unit,
    onHideKeyboard: () -> Unit,
    onClear: () -> Unit,
    onPaste: () -> Unit,
    onReconnect: () -> Unit,
) {
    val tokens = LocalTokens.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.bgSurface)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "字号",
                style = TextStyle(fontSize = 12.sp),
                color = tokens.textSecondary,
            )
            Spacer(modifier = Modifier.width(8.dp))
            TerminalKeyChip("A-", enabled = fontSize > MIN_FONT_SIZE, onClick = onFontDown)
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = fontSize.toString() + " sp",
                style = TextStyle(fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                color = tokens.textPrimary,
            )
            Spacer(modifier = Modifier.width(6.dp))
            TerminalKeyChip("A+", enabled = fontSize < MAX_FONT_SIZE, onClick = onFontUp)
            Spacer(modifier = Modifier.weight(1f))
            TerminalActionChip("收起键盘", enabled = true, onClick = onHideKeyboard)
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TerminalActionChip("清屏", enabled = true, onClick = onClear)
            TerminalActionChip("粘贴", enabled = true, onClick = onPaste)
            TerminalActionChip("重连当前会话", enabled = canReconnect, onClick = onReconnect)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(tokens.border.copy(alpha = 0.55f)),
    )
}

/** 底部常驻快捷按键栏：键盘收起时仍停留在页面底部，窄屏可横向滚动 */
@Composable
private fun TerminalQuickKeys(
    enabled: Boolean,
    modifier: TerminalModifier,
    onModifierClick: (TerminalModifier) -> Unit,
    onKey: (String) -> Unit,
    onHistoryPrevious: () -> Unit,
    onHistoryNext: () -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
) {
    val tokens = LocalTokens.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.bgBase),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(tokens.border.copy(alpha = 0.65f)),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val keys = buildList {
                TerminalKeyLogic.baseKeys.forEach { key ->
                    add(key)
                    if (key.action == TerminalKeyAction.MODIFIER && key.modifier == modifier && modifier != TerminalModifier.NONE) {
                        addAll(TerminalKeyLogic.modifierKeys(modifier))
                    }
                }
            }
            keys.forEach { key ->
                when (key.action) {
                    TerminalKeyAction.MODIFIER -> TerminalKeyChip(
                        label = key.label,
                        selected = modifier == key.modifier,
                        enabled = enabled,
                        onClick = { key.modifier?.let(onModifierClick) },
                    )

                    TerminalKeyAction.SEND -> TerminalKeyChip(
                        label = key.label,
                        enabled = enabled,
                        onClick = { onKey(key.sequence) },
                    )

                    TerminalKeyAction.HISTORY_PREV -> TerminalKeyChip(
                        label = key.label,
                        enabled = enabled,
                        onClick = onHistoryPrevious,
                    )

                    TerminalKeyAction.HISTORY_NEXT -> TerminalKeyChip(
                        label = key.label,
                        enabled = enabled,
                        onClick = onHistoryNext,
                    )

                    TerminalKeyAction.PASTE -> TerminalKeyChip(
                        label = key.label,
                        enabled = enabled,
                        onClick = onPaste,
                    )

                    TerminalKeyAction.CLEAR -> TerminalKeyChip(
                        label = key.label,
                        enabled = enabled,
                        onClick = onClear,
                    )
                }
            }
        }
    }
}

@Composable
private fun TerminalKeyChip(
    label: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tokens = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.93f else 1f, label = "termKeyScale")
    val background = when {
        selected -> tokens.status.warningFill
        pressed && enabled -> tokens.bgFill
        else -> tokens.bgSurface
    }
    val borderColor = when {
        selected -> tokens.warningColor
        pressed && enabled -> tokens.textTertiary
        else -> tokens.border
    }
    val textColor = when {
        !enabled -> tokens.textDisabled
        selected -> tokens.warningColor
        pressed -> tokens.textPrimary
        else -> tokens.textSecondary
    }
    Box(
        modifier = Modifier
            .height(36.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
            ),
            color = textColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun TerminalActionChip(label: String, enabled: Boolean, onClick: () -> Unit) {
    val tokens = LocalTokens.current
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(tokens.bgFill)
            .border(1.dp, tokens.border.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
            color = if (enabled) tokens.textSecondary else tokens.textDisabled,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 原生命令输入条：支持多行自适应、发送后保持焦点、历史上下键与 Shift+回车换行 */
@Composable
private fun TerminalInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    focusRequester: FocusRequester,
    onSend: () -> Unit,
    onHistoryPrevious: () -> Unit,
    onHistoryNext: () -> Unit,
) {
    val tokens = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.bgBase)
            .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 42.dp, max = 112.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(tokens.bgSurface)
                .border(1.dp, tokens.border, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) {
                            return@onPreviewKeyEvent false
                        }
                        when (event.key) {
                            Key.DirectionUp -> {
                                onHistoryPrevious()
                                true
                            }

                            Key.DirectionDown -> {
                                onHistoryNext()
                                true
                            }

                            Key.Enter -> {
                                if (event.isShiftPressed) {
                                    onValueChange(value + "\n")
                                } else {
                                    onSend()
                                }
                                true
                            }

                            else -> false
                        }
                    },
                maxLines = 4,
                textStyle = TextStyle(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = tokens.textPrimary,
                    fontFamily = FontFamily.Monospace,
                ),
                cursorBrush = SolidColor(tokens.textPrimary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = { onSend() },
                    onDone = { onSend() },
                    onGo = { onSend() },
                ),
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(
                            text = "输入命令，回车发送 · Shift+回车换行",
                            style = TextStyle(
                                fontSize = 13.sp,
                                color = tokens.textTertiary,
                                fontFamily = FontFamily.Monospace,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                },
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        TerminalPillButton(
            text = "发送",
            filled = true,
            enabled = true,
            onClick = onSend,
        )
    }
}

/** 提示卡片 */
@Composable
private fun TerminalOverlayCard(
    icon: ImageVector,
    title: String,
    message: String,
    primaryText: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    scrollableMessage: Boolean = false,
    secondaryText: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val tokens = LocalTokens.current
    val safeMessage = message.ifBlank { "未获取到具体原因，请查看运行日志后重试" }
    Column(
        modifier = modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(tokens.bgSurface)
            .border(1.dp, tokens.border, RoundedCornerShape(22.dp))
            .padding(horizontal = 20.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(tokens.bgFill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tokens.textPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = title,
            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            color = tokens.textPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        if (scrollableMessage) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 120.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                SelectionContainer {
                    Text(
                        text = safeMessage,
                        style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace),
                        color = tokens.textSecondary,
                        textAlign = TextAlign.Start,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            Text(
                text = safeMessage,
                style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
                color = tokens.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        TerminalPillButton(
            text = primaryText,
            filled = true,
            enabled = true,
            onClick = onPrimary,
            modifier = Modifier.fillMaxWidth(),
        )
        if (secondaryText != null && onSecondary != null) {
            Spacer(modifier = Modifier.height(8.dp))
            TerminalPillButton(
                text = secondaryText,
                filled = false,
                enabled = true,
                onClick = onSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 胶囊按钮：反色填充为主操作，描边为次操作 */
@Composable
private fun TerminalPillButton(
    text: String,
    filled: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.97f else 1f, label = "termPillScale")
    Box(
        modifier = modifier
            .heightIn(min = 42.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(21.dp))
            .background(
                when {
                    !enabled -> tokens.bgFill
                    filled -> if (pressed) tokens.textPrimary.copy(alpha = 0.84f) else tokens.textPrimary
                    else -> if (pressed) tokens.bgFill else Color.Transparent
                },
            )
            .then(
                if (filled) Modifier else Modifier.border(1.dp, tokens.border, RoundedCornerShape(21.dp)),
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
            color = when {
                !enabled -> tokens.textTertiary
                filled -> tokens.textInverse
                else -> tokens.textPrimary
            },
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun phaseColor(tokens: ColorTokens, phase: TerminalPhase): Color = when (phase) {
    TerminalPhase.Starting, TerminalPhase.NeedInstall -> tokens.warningColor
    TerminalPhase.Running -> tokens.successColor
    is TerminalPhase.Ended -> if (phase.code == 0) tokens.textTertiary else tokens.dangerColor
    is TerminalPhase.Failed -> tokens.dangerColor
}

/** 终端画布固定深色底；亮色主题下页面外框仍使用浅色令牌，画布保持高对比深青黑 */
private fun terminalSurface(tokens: ColorTokens): Color =
    if (tokens.isDark) tokens.bgBase else Color(0xFF0B1214)

private fun terminalForeground(tokens: ColorTokens): Color =
    if (tokens.isDark) tokens.textPrimary else Color(0xFFE4E9EA)

private fun Color.toArgbInt(): Int = android.graphics.Color.argb(
    (alpha * 255f + 0.5f).toInt(),
    (red * 255f + 0.5f).toInt(),
    (green * 255f + 0.5f).toInt(),
    (blue * 255f + 0.5f).toInt(),
)

private fun Color.toCssHex(): String = String.format(
    Locale.US,
    "#%02X%02X%02X",
    (red * 255f + 0.5f).toInt().coerceIn(0, 255),
    (green * 255f + 0.5f).toInt().coerceIn(0, 255),
    (blue * 255f + 0.5f).toInt().coerceIn(0, 255),
)

private fun Color.toCssRgba(): String = String.format(
    Locale.US,
    "rgba(%d, %d, %d, %.2f)",
    (red * 255f + 0.5f).toInt().coerceIn(0, 255),
    (green * 255f + 0.5f).toInt().coerceIn(0, 255),
    (blue * 255f + 0.5f).toInt().coerceIn(0, 255),
    alpha.coerceIn(0f, 1f),
)

/**
 * 终端画布始终使用深色配色，保证深色与亮色页面主题下等宽文字对比一致；
 * 背景在亮色主题下取深青黑，避免与浅色导航栏、快捷栏混成一片。
 */
private fun terminalXtermTheme(tokens: ColorTokens): JSONObject {
    val background = terminalSurface(tokens).toCssHex()
    val foreground = terminalForeground(tokens).toCssHex()
    val brightBlack = if (tokens.isDark) tokens.textTertiary.toCssHex() else "#6C7A80"
    return JSONObject().apply {
        put("background", background)
        put("foreground", foreground)
        put("cursor", "#7FD8E8")
        put("cursorAccent", background)
        put("selectionBackground", Color(0xFF2B4A53).copy(alpha = 0.82f).toCssRgba())
        put("black", "#1B2428")
        put("red", "#E86A6A")
        put("green", "#63D68B")
        put("yellow", "#E5B454")
        put("blue", "#6CA8F1")
        put("magenta", "#B88CF0")
        put("cyan", "#54C7C3")
        put("white", "#D5DAE1")
        put("brightBlack", brightBlack)
        put("brightRed", "#F58C8C")
        put("brightGreen", "#86E6A7")
        put("brightYellow", "#F2CB79")
        put("brightBlue", "#8DBBF5")
        put("brightMagenta", "#CDA8F5")
        put("brightCyan", "#7DDAD6")
        put("brightWhite", "#F5F7FA")
    }
}

private fun readClipboardText(context: Context): String? {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip: ClipData? = manager.primaryClip
    if (clip == null || clip.itemCount == 0) return null
    val text = clip.getItemAt(0).coerceToText(context)?.toString().orEmpty()
    return text.ifEmpty { null }
}

/**
 * 终端页与 WebView 之间的桥。
 *
 * 每个标签在页面里对应一个独立 xterm 面板，桥按标签 id 分发输出与显隐切换；
 * 活动面板的按键与行列变化通过 [onInputListener]、[onResizeListener] 回到原生会话。
 * 页面初始化完成前到达的输出按标签先攒在本地，等 [onReady] 后统一补写。
 */
internal class TerminalBridge {

    @Volatile
    var web: WebView? = null

    @Volatile
    var cols: Int = 80

    @Volatile
    var rows: Int = 24

    /** 页面脚本报错时回调到界面 */
    var onError: ((String) -> Unit)? = null

    /** 页面按键输入回到当前活动标签的会话 */
    var onInputListener: ((String) -> Unit)? = null

    /** 活动面板尺寸变化回到当前活动标签的会话 */
    var onResizeListener: ((Int, Int) -> Unit)? = null

    /** 点击终端区域时回调，通知界面把焦点交给原生命令输入框 */
    var onTerminalTap: (() -> Unit)? = null

    private val lock = Any()
    private var ready = false
    private var activeId = ""
    private val knownSessions = LinkedHashSet<String>()
    private val buffers = HashMap<String, StringBuilder>()
    @Volatile
    private var fontSize = DEFAULT_FONT_SIZE
    @Volatile
    private var themeJson: String? = null

    private fun evaluate(view: WebView, script: String) {
        runCatching { view.evaluateJavascript(script, null) }
    }

    private fun appendBuffer(id: String, text: String): String? {
        val builder = buffers.getOrPut(id) { StringBuilder() }
        builder.append(text)
        if (builder.length > MAX_PENDING) {
            builder.delete(0, builder.length - MAX_PENDING)
        }
        return null
    }

    /** 通知页面创建某个标签的终端面板 */
    fun createSession(id: String) {
        if (id.isBlank()) return
        synchronized(lock) { knownSessions.add(id) }
        val view = web ?: return
        view.post {
            synchronized(lock) { if (!ready) return@post }
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.createSession(" + JSONObject.quote(id) + ");")
        }
    }

    /** 切换当前可见的终端面板 */
    fun setActive(id: String) {
        if (id.isBlank()) return
        synchronized(lock) {
            activeId = id
            knownSessions.add(id)
        }
        val view = web ?: return
        view.post {
            synchronized(lock) { if (!ready) return@post }
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.setActive(" + JSONObject.quote(id) + ");")
        }
    }

    /** 把某个标签的输出写进对应的终端面板 */
    fun write(id: String, text: String) {
        if (text.isEmpty()) return
        val view = web
        if (view == null) {
            synchronized(lock) {
                knownSessions.add(id)
                appendBuffer(id, text)
            }
            return
        }
        view.post {
            val payload = synchronized(lock) {
                knownSessions.add(id)
                if (ready) text else appendBuffer(id, text)
            }
            if (payload != null) {
                evaluate(
                    view,
                    "window.RioluTerminal && window.RioluTerminal.write(" +
                        JSONObject.quote(id) + "," + JSONObject.quote(payload) + ");",
                )
            }
        }
    }

    @JavascriptInterface
    fun onInput(text: String) {
        if (text.isNullOrEmpty()) return
        web?.post { onInputListener?.invoke(text) }
    }

    @JavascriptInterface
    fun onInputLine(text: String) {
        onInput(text)
    }

    @JavascriptInterface
    fun onResize(cols: Int, rows: Int) {
        if (cols < 2 || rows < 1) return
        this.cols = cols
        this.rows = rows
        web?.post { onResizeListener?.invoke(cols, rows) }
    }

    @JavascriptInterface
    fun onError(message: String) {
        if (message.isEmpty()) return
        val text = message.take(200)
        web?.post { onError?.invoke(text) }
    }

    /** 页面脚本初始化完成或页面加载完成时调用：只生效一次，创建所有已知标签并补写排队输出 */
    private fun deliverReady(view: WebView) {
        val ids: List<String>
        val buffered: Map<String, String>
        val active: String
        synchronized(lock) {
            if (ready) return
            ready = true
            ids = knownSessions.toList()
            buffered = buffers.mapValues { it.value.toString() }
            buffers.clear()
            active = activeId.ifBlank { ids.firstOrNull().orEmpty() }
        }
        applyThemeScript(view)
        evaluate(view, "window.RioluTerminal && window.RioluTerminal.setFontSize(" + fontSize + ");")
        ids.forEach { id ->
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.createSession(" + JSONObject.quote(id) + ");")
            val queued = buffered[id]
            if (!queued.isNullOrEmpty()) {
                evaluate(
                    view,
                    "window.RioluTerminal && window.RioluTerminal.write(" +
                        JSONObject.quote(id) + "," + JSONObject.quote(queued) + ");",
                )
            }
        }
        if (active.isNotBlank()) {
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.setActive(" + JSONObject.quote(active) + ");")
        }
    }

    @JavascriptInterface
    fun onReady() {
        val view = web ?: return
        view.post { deliverReady(view) }
    }

    /** WebView 页面加载完成后由原生侧兜底通知，避免脚本桥接未触发时输出一直积压 */
    fun markPageReady() {
        val view = web ?: return
        view.post { deliverReady(view) }
    }

    /** 调整字号，所有标签统一生效；页面未就绪时先记住，就绪后统一应用 */
    fun applyFontSize(size: Int) {
        fontSize = size.coerceIn(10, 28)
        val view = web ?: return
        view.post {
            synchronized(lock) { if (!ready) return@post }
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.setFontSize(" + fontSize + ");")
        }
    }

    /** 清空某个标签屏幕上的渲染内容，不打断 shell 会话 */
    fun clearScreen(id: String) {
        if (id.isBlank()) return
        val view = web ?: return
        view.post {
            synchronized(lock) { if (!ready) return@post }
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.clearSession(" + JSONObject.quote(id) + ");")
        }
    }

    /** 关闭标签后释放页面里的 xterm 面板与回滚缓冲 */
    fun disposeSession(id: String) {
        if (id.isBlank()) return
        synchronized(lock) {
            knownSessions.remove(id)
            buffers.remove(id)
            if (activeId == id) activeId = ""
        }
        val view = web ?: return
        view.post {
            synchronized(lock) { if (!ready) return@post }
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.removeSession(" + JSONObject.quote(id) + ");")
        }
    }

    /** 应用当前主题令牌；终端画布固定走深色配色，页面未就绪时先记住 */
    fun applyTheme(tokens: ColorTokens) {
        val json = terminalXtermTheme(tokens).toString()
        synchronized(lock) { themeJson = json }
        val view = web ?: return
        view.post {
            synchronized(lock) { if (!ready) return@post }
            applyThemeScript(view)
        }
    }

    private fun applyThemeScript(view: WebView) {
        val json = synchronized(lock) { themeJson } ?: return
        evaluate(
            view,
            "window.RioluTerminal && window.RioluTerminal.setTheme(" + json + ", true);",
        )
    }

    /** 页面销毁时断开引用，避免再把脚本送到已经销毁的 WebView */
    fun release() {
        web = null
        onError = null
        onInputListener = null
        onResizeListener = null
        onTerminalTap = null
    }

    private companion object {
        const val MAX_PENDING = 256 * 1024
    }
}