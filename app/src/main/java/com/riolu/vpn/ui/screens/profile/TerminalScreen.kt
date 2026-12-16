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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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

/** 终端页的状态机 */
private sealed interface TerminalPhase {
    data object Starting : TerminalPhase
    data object Running : TerminalPhase
    data class Ended(val code: Int) : TerminalPhase
    data class Failed(val message: String) : TerminalPhase
    data object NeedInstall : TerminalPhase
}

/**
 * 终端页：本地 Linux 环境里的一个交互 shell。
 *
 * 顶栏、终端区、输入条与快捷按键条都跟随应用当前主题令牌；
 * 启动中显示轻量提示，会话结束后保留终端内容并在底部给出重连入口，
 * 不再用弹窗盖住真正的错误输出。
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
    val bridge = remember { TerminalBridge() }
    var phase by remember { mutableStateOf<TerminalPhase>(TerminalPhase.Starting) }
    var modeLabel by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var fontSize by remember { mutableIntStateOf(DEFAULT_FONT_SIZE) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var input by rememberSaveable { mutableStateOf("") }
    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    SideEffect {
        bridge.onError = { message ->
            phase = TerminalPhase.Failed("终端界面加载失败：" + message)
            RioluLogger.e("Terminal", "终端界面错误：" + message)
        }
        bridge.onTerminalTap = {
            if (phase == TerminalPhase.Running) {
                runCatching { inputFocus.requestFocus() }
                keyboard?.show()
            }
        }
    }

    LaunchedEffect(fontSize) {
        bridge.applyFontSize(fontSize)
    }

    LaunchedEffect(tokens, webView) {
        webView?.setBackgroundColor(tokens.bgBase.toArgbInt())
        bridge.applyTheme(tokens)
    }

    LaunchedEffect(attempt) {
        phase = TerminalPhase.Starting
        modeLabel = ""
        input = ""
        bridge.clearScreen()
        val env = repo.linuxEnv
        if (!env.isReady()) {
            phase = TerminalPhase.NeedInstall
            return@LaunchedEffect
        }
        val opened = env.openInteractive(bridge.cols, bridge.rows)
        if (opened == null) {
            phase = TerminalPhase.Failed("无法创建终端会话，请稍后重试")
            RioluLogger.w("Terminal", "openInteractive 返回空")
            return@LaunchedEffect
        }
        bridge.session = opened
        modeLabel = if (opened.mode == LinuxSession.MODE_ISOLATED) "内置 Alpine · 独立进程" else "内置 Alpine · 兼容模式"
        phase = TerminalPhase.Running
        RioluLogger.i("Terminal", "终端会话已启动 mode=" + opened.mode)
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
                                    RioluLogger.i("Terminal", "收到首批输出：" + text.take(200))
                                }
                                if (tail.length < 4096) tail.append(text.take(4096 - tail.length))
                                bridge.write(text)
                            }
                            if (!result.isOverflow) break
                        }
                    }

                    is LinuxEvent.Exit -> {
                        val notice = "\r\n\u001b[2m[会话已结束，退出码 " + event.code + "]\u001b[0m\r\n"
                        bridge.write(notice)
                        phase = TerminalPhase.Ended(event.code)
                        RioluLogger.w(
                            "Terminal",
                            "终端会话结束 mode=" + opened.mode + " exit=" + event.code +
                                " output=" + tail.toString().trim().takeLast(1500),
                        )
                    }

                    is LinuxEvent.Failure -> {
                        bridge.write("\r\n\u001b[31m[启动失败：" + event.message + "]\u001b[0m\r\n")
                        phase = TerminalPhase.Failed(event.message)
                        RioluLogger.e("Terminal", "终端启动失败：" + event.message)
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

    val statusColor = when (phase) {
        TerminalPhase.Starting, TerminalPhase.NeedInstall -> tokens.warningColor
        TerminalPhase.Running -> tokens.successColor
        is TerminalPhase.Ended, is TerminalPhase.Failed -> tokens.dangerColor
    }
    val subtitle = when (val current = phase) {
        TerminalPhase.Starting -> "正在连接…"
        TerminalPhase.Running -> modeLabel + " · 运行中"
        is TerminalPhase.Ended -> modeLabel + " · 已结束"
        is TerminalPhase.Failed -> "启动失败"
        TerminalPhase.NeedInstall -> "未安装运行环境"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.bgBase)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // 顶栏：返回、标题、运行状态、字号调节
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
                    text = "终端",
                    style = TextStyle(
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.3.sp,
                    ),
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
            TerminalBarButton(
                label = "A-",
                enabled = fontSize > MIN_FONT_SIZE,
                onClick = { if (fontSize > MIN_FONT_SIZE) fontSize -= 1 },
            )
            Spacer(modifier = Modifier.width(6.dp))
            TerminalBarButton(
                label = "A+",
                enabled = fontSize < MAX_FONT_SIZE,
                onClick = { if (fontSize < MAX_FONT_SIZE) fontSize += 1 },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(tokens.border.copy(alpha = 0.6f)),
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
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
                        setBackgroundColor(tokens.bgBase.toArgbInt())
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
                        val initialTheme = "bg=" + Uri.encode(tokens.bgBase.toCssHex()) +
                            "&fg=" + Uri.encode(tokens.textPrimary.toCssHex()) +
                            "&dark=" + if (tokens.isDark) "1" else "0"
                        loadUrl("file:///android_asset/xterm/terminal.html?" + initialTheme)
                    }
                },
            )

            // 启动中：轻量居中提示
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
                        color = tokens.textSecondary,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "正在启动本地终端…",
                        style = TextStyle(fontSize = 13.sp),
                        color = tokens.textSecondary,
                    )
                }
            }

            // 启动失败或尚未安装：卡片提示
            when (val current = phase) {
                TerminalPhase.NeedInstall -> TerminalOverlayCard(
                    icon = RioluIcons.download,
                    title = "还没有本地 Linux 环境",
                    message = "先下载安装 Alpine 运行环境，装好后就能打开终端，也能让模型在里面执行命令。",
                    primaryText = "去安装 Linux 环境",
                    onPrimary = onOpenLinuxEnv,
                    modifier = Modifier.align(Alignment.Center),
                )

                is TerminalPhase.Failed -> TerminalOverlayCard(
                    icon = RioluIcons.warning,
                    title = "终端启动失败",
                    message = current.message,
                    primaryText = "重新连接",
                    onPrimary = { attempt += 1 },
                    secondaryText = "查看运行环境",
                    onSecondary = onOpenLinuxEnv,
                    modifier = Modifier.align(Alignment.Center),
                )

                else -> Unit
            }

            // 会话结束：底部悬浮条提示，终端错误输出仍然可见
            if (phase is TerminalPhase.Ended) {
                val code = (phase as? TerminalPhase.Ended)?.code ?: -1
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(tokens.bgSurface)
                        .border(1.dp, tokens.border, RoundedCornerShape(16.dp))
                        .padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(tokens.dangerColor.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = RioluIcons.warning,
                            contentDescription = null,
                            tint = tokens.dangerColor,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "终端会话已结束",
                            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                            color = tokens.textPrimary,
                        )
                        Spacer(modifier = Modifier.height(1.dp))
                        Text(
                            text = "退出码 " + code + "，上方保留了输出",
                            style = TextStyle(fontSize = 11.sp),
                            color = tokens.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    TerminalPillButton(
                        text = "重新连接",
                        filled = true,
                        enabled = true,
                        onClick = { attempt += 1 },
                    )
                }
            }
        }

        // 原生命令输入条：软键盘输入先进入这里，发送时整行送到 PTY；
        // xterm 的隐藏输入框在移动端 WebView 上不可靠，终端区只负责渲染与滚动。
        if (phase == TerminalPhase.Running) {
            TerminalInputBar(
                value = input,
                onValueChange = { input = it },
                focusRequester = inputFocus,
                onSend = {
                    val line = input
                    input = ""
                    bridge.onInput(line + "\r")
                    runCatching { inputFocus.requestFocus() }
                    keyboard?.show()
                },
            )
            TerminalQuickKeys(
                onKey = { sequence ->
                    bridge.onInput(sequence)
                },
                onPaste = {
                    val pasted = readClipboardText(context)
                    if (pasted.isNullOrEmpty()) {
                        Toast.makeText(context, "剪贴板没有可粘贴的文字", Toast.LENGTH_SHORT).show()
                    } else {
                        input += pasted.replace("\r\n", "\n").replace("\n", " ")
                    }
                },
                onClear = {
                    bridge.clearScreen()
                },
            )
        }
    }
}

/** 顶栏右侧的小号字号按钮 */
@Composable
private fun TerminalBarButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tokens = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, label = "termBarScale")
    Box(
        modifier = Modifier
            .height(32.dp)
            .width(40.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(10.dp))
            .background(if (pressed) tokens.bgFill else tokens.bgSurface)
            .border(1.dp, tokens.border, RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
            color = if (enabled) tokens.textSecondary else tokens.textTertiary.copy(alpha = 0.45f),
            maxLines = 1,
        )
    }
}

/** 提示卡片 */
@Composable
private fun TerminalOverlayCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    message: String,
    primaryText: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryText: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    val tokens = LocalTokens.current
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
        Text(
            text = message,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = tokens.textSecondary,
            textAlign = TextAlign.Center,
        )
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
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "termPillScale")
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(22.dp))
            .background(
                when {
                    !enabled -> tokens.bgFill
                    filled -> if (pressed) tokens.textPrimary.copy(alpha = 0.84f) else tokens.textPrimary
                    else -> if (pressed) tokens.bgFill else Color.Transparent
                },
            )
            .then(
                if (filled) Modifier else Modifier.border(1.dp, tokens.border, RoundedCornerShape(22.dp)),
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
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

/** 原生命令输入条：接收系统输入法文字，发送时追加回车送到 PTY */
@Composable
private fun TerminalInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    focusRequester: FocusRequester,
    onSend: () -> Unit,
) {
    val tokens = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.bgBase)
            .padding(start = 10.dp, end = 10.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 42.dp)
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
                    .focusRequester(focusRequester),
                singleLine = true,
                textStyle = TextStyle(
                    fontSize = 13.sp,
                    color = tokens.textPrimary,
                    fontFamily = FontFamily.Monospace,
                ),
                cursorBrush = SolidColor(tokens.textPrimary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(
                            text = "输入命令，回车发送到内置 Linux",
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

/** 快捷按键条 */
@Composable
private fun TerminalQuickKeys(
    onKey: (String) -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
) {
    val tokens = LocalTokens.current
    val keys = remember {
        listOf(
            "ESC" to "\u001b",
            "TAB" to "\t",
            "CTRL-C" to "\u0003",
            "CTRL-D" to "\u0004",
            "↑" to "\u001b[A",
            "↓" to "\u001b[B",
            "←" to "\u001b[D",
            "→" to "\u001b[C",
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.bgBase)
            .border(width = 1.dp, color = tokens.border.copy(alpha = 0.55f), shape = RoundedCornerShape(0.dp))
            .padding(vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            keys.forEach { (label, sequence) ->
                TerminalKeyChip(label = label, onClick = { onKey(sequence) })
            }
            TerminalKeyChip(label = "粘贴", onClick = onPaste)
            TerminalKeyChip(label = "清屏", onClick = onClear)
        }
    }
}

@Composable
private fun TerminalKeyChip(label: String, onClick: () -> Unit) {
    val tokens = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.93f else 1f, label = "termKeyScale")
    Box(
        modifier = Modifier
            .height(34.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(10.dp))
            .background(if (pressed) tokens.bgFill else tokens.bgSurface)
            .border(1.dp, if (pressed) tokens.textTertiary else tokens.border, RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
            ),
            color = if (pressed) tokens.textPrimary else tokens.textSecondary,
            maxLines = 1,
            softWrap = false,
        )
    }
}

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
 * 把应用主题令牌映射为 xterm 主题。
 * 背景、正文、光标直接用当前令牌；ANSI 状态色按明暗取可读的色值，
 * 保证亮色主题下终端文字不会因为白底亮黄而看不清。
 */
private fun terminalXtermTheme(tokens: ColorTokens): JSONObject {
    val danger = tokens.dangerColor.toCssHex()
    val success = tokens.successColor.toCssHex()
    val warning = tokens.warningColor.toCssHex()
    val progress = tokens.progressColor.toCssHex()
    val magenta = if (tokens.isDark) "#B88CF0" else "#7A3FB8"
    val cyan = if (tokens.isDark) "#54C7C3" else "#0E7C7B"
    val black = if (tokens.isDark) tokens.bgRaised.toCssHex() else tokens.textPrimary.toCssHex()
    val white = if (tokens.isDark) "#D5DAE1" else tokens.textTertiary.toCssHex()
    val brightBlack = tokens.textTertiary.toCssHex()
    val brightRed = if (tokens.isDark) "#F58C8C" else danger
    val brightGreen = if (tokens.isDark) "#86E6A7" else success
    val brightYellow = if (tokens.isDark) "#F2CB79" else warning
    val brightBlue = if (tokens.isDark) "#8DBBF5" else progress
    val brightMagenta = if (tokens.isDark) "#CDA8F5" else "#8E5DBF"
    val brightCyan = if (tokens.isDark) "#7DDAD6" else "#137F7D"
    val brightWhite = tokens.textPrimary.toCssHex()
    return JSONObject().apply {
        put("background", tokens.bgBase.toCssHex())
        put("foreground", tokens.textPrimary.toCssHex())
        put("cursor", tokens.textPrimary.toCssHex())
        put("cursorAccent", tokens.bgBase.toCssHex())
        put("selectionBackground", tokens.border.copy(alpha = if (tokens.isDark) 0.78f else 0.55f).toCssRgba())
        put("black", black)
        put("red", danger)
        put("green", success)
        put("yellow", warning)
        put("blue", progress)
        put("magenta", magenta)
        put("cyan", cyan)
        put("white", white)
        put("brightBlack", brightBlack)
        put("brightRed", brightRed)
        put("brightGreen", brightGreen)
        put("brightYellow", brightYellow)
        put("brightBlue", brightBlue)
        put("brightMagenta", brightMagenta)
        put("brightCyan", brightCyan)
        put("brightWhite", brightWhite)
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

    /** 点击终端区域时回调，通知界面把焦点交给原生命令输入框 */
    var onTerminalTap: (() -> Unit)? = null

    private val lock = Any()
    private var ready = false
    private val pending = StringBuilder()
    @Volatile
    private var fontSize = DEFAULT_FONT_SIZE
    @Volatile
    private var themeJson: String? = null
    @Volatile
    private var themeDark: Boolean = true

    /** 把一段输出写进终端 */
    fun write(text: String) {
        if (text.isEmpty()) return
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
            if (payload != null) evaluate(view, "window.RioluTerminal && window.RioluTerminal.write(" + JSONObject.quote(payload) + ");")
        }
    }

    /** 队列上限：页面一直没就绪时只保留最近的输出，避免无限占用内存 */
    private fun appendPending(text: String) {
        pending.append(text)
        if (pending.length > MAX_PENDING) pending.delete(0, pending.length - MAX_PENDING)
    }

    private fun evaluate(view: WebView, script: String) {
        runCatching { view.evaluateJavascript(script, null) }
    }

    @JavascriptInterface
    fun onInput(text: String) {
        if (text.isNullOrEmpty()) return
        session?.write(text.toByteArray(StandardCharsets.UTF_8))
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
        session?.resize(cols, rows)
    }

    @JavascriptInterface
    fun onError(message: String) {
        if (message.isEmpty()) return
        val text = message.take(200)
        web?.post { onError?.invoke(text) }
    }

    /** 页面脚本初始化完成或页面加载完成时调用：只生效一次，把启动期间的输出补写进终端 */
    private fun deliverReady(view: WebView) {
        val queued = synchronized(lock) {
            if (ready) return
            ready = true
            val text = pending.toString()
            pending.setLength(0)
            text
        }
        applyThemeScript(view)
        if (queued.isNotEmpty()) {
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.write(" + JSONObject.quote(queued) + ");")
        }
        evaluate(view, "window.RioluTerminal && window.RioluTerminal.setFontSize(" + fontSize + ");")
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

    /** 调整字号，页面未就绪时先记住，就绪后统一应用 */
    fun applyFontSize(size: Int) {
        fontSize = size.coerceIn(10, 28)
        val view = web ?: return
        view.post {
            synchronized(lock) { if (!ready) return@post }
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.setFontSize(" + fontSize + ");")
        }
    }

    /** 清空屏幕上的渲染内容，不打断 shell 会话 */
    fun clearScreen() {
        val view = web ?: return
        view.post {
            synchronized(lock) { if (!ready) return@post }
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.clear();")
        }
    }

    /** 应用当前主题令牌；页面未就绪时先记住，就绪后再注入 */
    fun applyTheme(tokens: ColorTokens) {
        val json = terminalXtermTheme(tokens).toString()
        synchronized(lock) {
            themeJson = json
            themeDark = tokens.isDark
        }
        val view = web ?: return
        view.post {
            synchronized(lock) { if (!ready) return@post }
            applyThemeScript(view)
        }
    }

    private fun applyThemeScript(view: WebView) {
        val json: String
        val dark: Boolean
        synchronized(lock) {
            json = themeJson ?: return
            dark = themeDark
        }
        evaluate(
            view,
            "window.RioluTerminal && window.RioluTerminal.setTheme(" + json + ", " + dark + ");",
        )
    }

    /** 页面销毁时断开引用，避免再把脚本送到已经销毁的 WebView */
    fun release() {
        web = null
        onError = null
        onTerminalTap = null
    }

    private companion object {
        const val MAX_PENDING = 256 * 1024
    }
}
