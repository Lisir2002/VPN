package com.riolu.vpn.ui

import android.annotation.SuppressLint
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.riolu.vpn.R
import com.riolu.vpn.core.model.AuthState
import com.riolu.vpn.data.Repository
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.system.AppPermissions
import com.riolu.vpn.system.PermissionKind
import com.riolu.vpn.ui.components.BarChrome
import com.riolu.vpn.ui.components.GlassBarCanvas
import com.riolu.vpn.ui.components.GlassBarScrim
import com.riolu.vpn.ui.components.GlassBarItem
import com.riolu.vpn.ui.components.GlassBottomBar
import com.riolu.vpn.ui.components.glassActionBarReserve
import com.riolu.vpn.ui.components.LocalBarChrome
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.PermissionDialog
import com.riolu.vpn.ui.components.RioluNotice
import com.riolu.vpn.ui.components.rememberGlassBarTokens
import com.riolu.vpn.ui.fonts.FontCatalog
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.screens.AppRoutingScreen
import com.riolu.vpn.ui.screens.ComingSoonScreen
import com.riolu.vpn.ui.screens.HomeScreen
import com.riolu.vpn.ui.screens.LoginScreen
import com.riolu.vpn.ui.screens.NodeDetailScreen
import com.riolu.vpn.ui.screens.NodesScreen
import com.riolu.vpn.ui.screens.ProfileScreen
import com.riolu.vpn.ui.screens.SubscriptionScreen
import com.riolu.vpn.ui.theme.Appearance
import com.riolu.vpn.ui.theme.LocalAppFont
import com.riolu.vpn.ui.theme.LocalFontScale
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.rememberAppearance
import com.riolu.vpn.ui.theme.resolveTokens
import androidx.compose.runtime.CompositionLocalProvider
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.delay

/** 底部导航四栏 */
enum class MainTab(val label: String, val icon: ImageVector) {
    Home("首页", RioluIcons.home),
    Nodes("节点", RioluIcons.nodes),
    ComingSoon("待开发", RioluIcons.clock),
    Profile("我的", RioluIcons.profile),
}

@Composable
fun AppRoot(repo: Repository) {
    val auth by repo.auth.collectAsState()
    val (appearance, setAppearance) = rememberAppearance()
    val tokens = appearance.resolveTokens()
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !tokens.isDark
    }

    // 字体目录在启动时读一次：缓存先顶上，随后拉最新清单，主题页才有完整的字体列表
    val appContext = LocalContext.current
    LaunchedEffect(Unit) {
        FontCatalog.loadCache(appContext)
        FontCatalog.refresh(appContext)
    }

    val barTokens = rememberGlassBarTokens()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // 滚动容器末尾留白：胶囊高度 + 与导航栏的间距 + 导航栏高度 + 一点呼吸
    val barReserve = glassActionBarReserve(barTokens, navBottom)
    // 屏蔽系统字体大小对 sp 的二次放大：界面尺寸按 dp 固定，
    // 字号只由应用内的字号设置决定，两处叠加会把固定高度的组件挤爆
    val baseDensity = LocalDensity.current
    // 游客模式下点登录入口时临时盖一层登录页，返回即回到主界面
    var loginOverlay by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(auth) {
        if (auth is AuthState.LoggedIn) loginOverlay = false
    }
    CompositionLocalProvider(
        LocalDensity provides Density(density = baseDensity.density, fontScale = 1f),
        LocalTokens provides tokens,
        LocalAppFont provides appearance.fontId,
        LocalFontScale provides appearance.scale,
        LocalBarReserve provides barReserve,
    ) {
        when (auth) {
            AuthState.Checking -> {
                val hint by repo.startupHint.collectAsState()
                LoadingScreen(hint = hint)
            }
            AuthState.LoggedOut -> LoginScreen(
                repo = repo,
                onGuest = { repo.enterGuest() },
            )
            AuthState.Guest -> {
                if (loginOverlay) {
                    LoginScreen(repo = repo, onBack = { loginOverlay = false })
                } else {
                    MainScaffold(
                        repo = repo,
                        appearance = appearance,
                        onAppearance = setAppearance,
                        isGuest = true,
                        onLogin = { loginOverlay = true },
                    )
                }
            }
            AuthState.LoggedIn -> MainScaffold(
                repo = repo,
                appearance = appearance,
                onAppearance = setAppearance,
            )
        }
    }
}

@Composable
private fun LoadingScreen(hint: String) {
    val tokens = LocalTokens.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.bgBase),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_loading),
            contentDescription = null,
            colorFilter = ColorFilter.tint(tokens.textSecondary, BlendMode.SrcIn),
            modifier = Modifier.size(120.dp),
        )
        Spacer(modifier = Modifier.height(RioluSpace.sm))
        Text(
            text = hint,
            style = RioluType.headline,
            color = tokens.textPrimary,
            textAlign = TextAlign.Center,
        )
    }
}

@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
private fun MainScaffold(
    repo: Repository,
    appearance: Appearance,
    onAppearance: (Appearance) -> Unit,
    isGuest: Boolean = false,
    onLogin: (() -> Unit)? = null,
) {
    var tab by rememberSaveable { mutableStateOf(MainTab.Home) }
    var detailNode by rememberSaveable { mutableStateOf<String?>(null) }
    var routingOpen by rememberSaveable { mutableStateOf(false) }
    var usageOpen by rememberSaveable { mutableStateOf(false) }
    val notice by repo.notice.collectAsState()
    val context = LocalContext.current
    val hazeState = rememberHazeState()
    val tabs = MainTab.entries
    val barItems = remember(tabs) { tabs.map { GlassBarItem(title = it.label, icon = it.icon) } }
    var pendingPermission by remember { mutableStateOf<PermissionKind?>(null) }
    val settingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        // 从系统设置回来后刷新日志目录缓存
        RioluLogger.currentStore()?.refreshDir()
    }

    LaunchedEffect(Unit) {
        pendingPermission = AppPermissions.missing(context)
    }

    LaunchedEffect(notice) {
        if (notice != null) {
            delay(2600)
            repo.clearNotice()
        }
    }

    BackHandler(enabled = detailNode != null || routingOpen || usageOpen) {
        when {
            usageOpen -> usageOpen = false
            routingOpen -> routingOpen = false
            else -> detailNode = null
        }
    }

    val tokens = LocalTokens.current
    val barTokens = rememberGlassBarTokens()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val barChrome = remember { BarChrome() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.bgBase),
    ) {
        val detail = detailNode
        if (usageOpen) {
            SubscriptionScreen(repo = repo, onBack = { usageOpen = false })
        } else if (routingOpen) {
            AppRoutingScreen(repo = repo, onBack = { routingOpen = false })
        } else if (detail != null) {
            NodeDetailScreen(
                node = detail,
                repo = repo,
                onBack = { detailNode = null },
            )
        } else {
            // 系统栏内边距不在这里处理：顶栏让状态栏、底栏让导航栏，各自负责一层
            Scaffold(
                containerColor = tokens.bgBase,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { _ ->
                // 内容铺到屏幕底部，底栏背后才有可折射的画面；
                // 末尾留白交给各页滚动容器按 LocalBarReserve 处理
                Box(modifier = Modifier.fillMaxSize()) {
                    // 采样层只包页面内容：画布和底栏在这一层外面，
                    // 否则玻璃会把画布的渐变压平，材质看上去只剩一块实色
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .hazeSource(state = hazeState),
                    ) {
                        CompositionLocalProvider(LocalBarChrome provides barChrome) {
                            when (tab) {
                                MainTab.Home -> HomeScreen(
                                    repo = repo,
                                    onOpenNode = { detailNode = it },
                                    onOpenRouting = { routingOpen = true },
                                    onOpenUsage = { usageOpen = true },
                                    isGuest = isGuest,
                                    onLogin = onLogin,
                                )
                                MainTab.Nodes -> NodesScreen(
                                    repo = repo,
                                    onOpenNode = { detailNode = it },
                                    isGuest = isGuest,
                                    onLogin = onLogin,
                                )
                                MainTab.ComingSoon -> ComingSoonScreen(
                                    title = "这一栏还在开发",
                                    description = "以后会放订阅与用量相关的设置，具体形态还在定。",
                                    hint = "现在用量与记录都在首页第三张卡片上，点一下就能看全部。",
                                    actionText = "回首页看用量",
                                    onAction = { tab = MainTab.Home },
                                )
                                MainTab.Profile -> ProfileScreen(
                                    repo = repo,
                                    appearance = appearance,
                                    onAppearance = onAppearance,
                                    isGuest = isGuest,
                                    onLogin = onLogin,
                                )
                            }
                        }

                        // 压暗和内容同属一层：玻璃只采样这一层，
                        // 放在外面它就看不到，胶囊会比两侧亮出一截
                        if (!barChrome.hidden) {
                            GlassBarScrim(tokens = barTokens)
                        }
                    }

                    // 画布只收拾胶囊下方那段，胶囊区域由上面的压暗负责
                    if (!barChrome.hidden) {
                        GlassBarCanvas(tokens = barTokens)
                    }
                }
            }

            if (!barChrome.hidden) {
                GlassBottomBar(
                    items = barItems,
                    selectedIndex = tabs.indexOf(tab),
                    onSelect = { tab = tabs[it] },
                    hazeState = hazeState,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        notice?.let { message ->
            RioluNotice(
                text = message,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 96.dp),
            )
        }

        pendingPermission?.let { kind ->
            PermissionDialog(
                kind = kind,
                onConfirm = {
                    pendingPermission = null
                    runCatching {
                        settingsLauncher.launch(AppPermissions.settingsIntent(context, kind))
                    }.onFailure { RioluLogger.e("Permission", "无法打开系统设置页", it) }
                },
                onDismiss = { pendingPermission = null },
            )
        }
    }
}
