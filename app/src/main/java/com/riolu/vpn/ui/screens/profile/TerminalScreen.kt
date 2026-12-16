package com.riolu.vpn.ui.screens.profile

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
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
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** 终端固定使用深色配色，与页面里的 xterm 主题一致，加载瞬间不会闪白 */
private val TermBackground = Color(0xFF0A0B0D)
private val TermSurface = Color(0xFF14171C)
private val TermSurfaceHigh = Color(0xFF1D2128)
private val TermBorder = Color(0xFF292E37)
private val TermText = Color(0xFFF1F3F5)
private val TermTextSecondary = Color(0xFF9AA2AE)
private val TermTextTertiary = Color(0xFF69717E)
private val TermRunning = Color(0xFF63D68B)
private val TermWaiting = Color(0xFFE5B454)
private val TermDanger = Color(0xFFE86A6A)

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
 * 顶栏、终端区、快捷按键条固定在深色主题内；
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
    val bridge = remember { TerminalBridge() }
    var phase by remember { mutableStateOf<TerminalPhase>(TerminalPhase.Starting) }
    var modeLabel by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var fontSize by remember { mutableIntStateOf(DEFAULT_FONT_SIZE) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    SideEffect {
        bridge.onError = { message ->
            phase = TerminalPhase.Failed("终端界面加载失败：" + message)
            RioluLogger.e("Terminal", "终端界面错误：" + message)
        }
    }

    LaunchedEffect(fontSize) {
        bridge.applyFontSize(fontSize)
    }

    LaunchedEffect(attempt) {
        phase = TerminalPhase.Starting
        modeLabel = ""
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
        modeLabel = if (opened.mode == LinuxSession.MODE_ISOLATED) "独立进程" else "兼容模式"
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
                        val notice = "\r\n\u001b[38;5;110m[会话已结束，退出码 " + event.code + "]\u001b[0m\r\n"
                        bridge.write(notice)
                        phase = TerminalPhase.Ended(event.code)
                        RioluLogger.w(
                            "Terminal",
                            "终端会话结束 mode=" + opened.mode + " exit=" + event.code +
                                " output=" + tail.toString().trim().takeLast(1500),
                        )
                    }

                    is LinuxEvent.Failure -> {
                        bridge.write("\r\n\u001b[38;5;203m[启动失败：" + event.message + "]\u001b[0m\r\n")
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
        TerminalPhase.Starting, TerminalPhase.NeedInstall -> TermWaiting
        TerminalPhase.Running -> TermRunning
        is TerminalPhase.Ended, is TerminalPhase.Failed -> TermDanger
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
            .background(TermBackground)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // 深色专用顶栏：返回、标题、运行状态、字号调节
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
                    tint = TermText,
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
                    color = TermText,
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
                        color = TermTextSecondary,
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
                .background(TermBorder.copy(alpha = 0.6f)),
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
                        setBackgroundColor(TermBackground.toArgbInt())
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
                                view?.requestFocus()
                                // 页面脚本可能已经通过 onReady 通知过，这里兜底再触发一次，两者幂等
                                bridge.markPageReady()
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

            // 启动中：轻量居中提示
            if (phase == TerminalPhase.Starting) {
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(20.dp))
                        .background(TermSurface)
                        .border(1.dp, TermBorder, RoundedCornerShape(20.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(15.dp),
                        strokeWidth = 1.6.dp,
                        color = TermTextSecondary,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "正在启动本地终端…",
                        style = TextStyle(fontSize = 13.sp),
                        color = TermTextSecondary,
                    )
                }
            }

            // 启动失败或尚未安装：深色卡片提示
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
                        .background(TermSurface)
                        .border(1.dp, TermBorder, RoundedCornerShape(16.dp))
                        .padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(TermDanger.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = RioluIcons.warning,
                            contentDescription = null,
                            tint = TermDanger,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "终端会话已结束",
                            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                            color = TermText,
                        )
                        Spacer(modifier = Modifier.height(1.dp))
                        Text(
                            text = "退出码 " + code + "，上方保留了输出",
                            style = TextStyle(fontSize = 11.sp),
                            color = TermTextSecondary,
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

        // 快捷按键条：只在会话运行时可点，输入直接送到 PTY
        if (phase == TerminalPhase.Running) {
            TerminalQuickKeys(
                onKey = { sequence ->
                    bridge.onInput(sequence)
                    bridge.focus()
                },
                onPaste = {
                    val pasted = readClipboardText(context)
                    if (pasted.isNullOrEmpty()) {
                        Toast.makeText(context, "剪贴板没有可粘贴的文字", Toast.LENGTH_SHORT).show()
                    } else {
                        bridge.onInput(pasted)
                        bridge.focus()
                    }
                },
                onClear = {
                    bridge.clearScreen()
                    bridge.focus()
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
            .background(if (pressed) TermSurfaceHigh else TermSurface)
            .border(1.dp, TermBorder, RoundedCornerShape(10.dp))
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
            color = if (enabled) TermTextSecondary else TermTextTertiary.copy(alpha = 0.45f),
            maxLines = 1,
        )
    }
}

/** 深色提示卡片 */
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
    Column(
        modifier = modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(TermSurface)
            .border(1.dp, TermBorder, RoundedCornerShape(22.dp))
            .padding(horizontal = 20.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(TermSurfaceHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = TermText,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = title,
            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            color = TermText,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = message,
            style = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
            color = TermTextSecondary,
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

/** 胶囊按钮：白底黑字为主操作，深色描边为次操作 */
@Composable
private fun TerminalPillButton(
    text: String,
    filled: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
                    !enabled -> TermSurfaceHigh
                    filled -> if (pressed) Color(0xFFD9DDE3) else TermText
                    else -> if (pressed) TermSurfaceHigh else Color.Transparent
                },
            )
            .then(
                if (filled) Modifier else Modifier.border(1.dp, TermBorder, RoundedCornerShape(22.dp)),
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
            color = if (filled) TermBackground else TermText,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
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
            .background(TermBackground)
            .border(width = 1.dp, color = TermBorder.copy(alpha = 0.55f), shape = RoundedCornerShape(0.dp))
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
            .background(if (pressed) TermSurfaceHigh else TermSurface)
            .border(1.dp, if (pressed) TermTextTertiary else TermBorder, RoundedCornerShape(10.dp))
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
            color = if (pressed) TermText else TermTextSecondary,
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

    private val lock = Any()
    private var ready = false
    private val pending = StringBuilder()
    @Volatile
    private var fontSize = DEFAULT_FONT_SIZE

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

    /** 请求页面聚焦隐藏输入框，便于从快捷按键返回键盘 */
    fun focus() {
        val view = web ?: return
        view.post {
            evaluate(view, "window.RioluTerminal && window.RioluTerminal.focus();")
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
