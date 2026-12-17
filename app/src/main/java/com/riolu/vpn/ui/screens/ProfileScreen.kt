package com.riolu.vpn.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.Alignment
import com.riolu.vpn.ui.vm.ProfileViewModel
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.riolu.vpn.BuildConfig
import com.riolu.vpn.data.Repository
import com.riolu.vpn.linux.LinuxEnvState
import com.riolu.vpn.vpn.AppRouting
import com.riolu.vpn.core.model.trafficText
import com.riolu.vpn.system.AppPermissions
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.HideBottomBar
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.ScreenPadding
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluIconButton
import com.riolu.vpn.ui.components.RioluNavRow
import com.riolu.vpn.ui.components.RioluSwitchRow
import com.riolu.vpn.ui.components.RioluTag
import com.riolu.vpn.ui.components.RioluTopBar
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.screens.profile.LinuxEnvScreen
import com.riolu.vpn.ui.screens.profile.AboutScreen
import com.riolu.vpn.ui.screens.profile.AccountScreen
import com.riolu.vpn.ui.screens.profile.AiProvidersScreen
import com.riolu.vpn.ui.screens.profile.AppearanceScreen
import com.riolu.vpn.ui.screens.profile.KernelScreen
import com.riolu.vpn.ui.screens.profile.LineSheet
import com.riolu.vpn.ui.screens.profile.LogsScreen
import com.riolu.vpn.ui.screens.profile.PermissionsScreen
import com.riolu.vpn.ui.screens.profile.SearchSettingsScreen
import com.riolu.vpn.ui.screens.profile.AgentPromptScreen
import com.riolu.vpn.ui.screens.profile.TerminalScreen
import com.riolu.vpn.ui.screens.profile.UpdateScreen
import com.riolu.vpn.ui.screens.profile.ProfilePage
import com.riolu.vpn.ui.screens.profile.expiryText
import com.riolu.vpn.ui.screens.profile.kernelStatusText
import com.riolu.vpn.ui.screens.profile.trafficFraction
import com.riolu.vpn.ui.theme.AppFont
import com.riolu.vpn.ui.theme.Appearance
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.summary
import com.riolu.vpn.ui.theme.ThemeMode
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.ui.theme.warningColor

/**
 * 我的：首页只留账号摘要与一张入口清单，运行状态、内核、权限、日志各自成独立页面。
 */
@Composable
fun ProfileScreen(
    repo: Repository,
    appearance: Appearance,
    onAppearance: (Appearance) -> Unit,
    isGuest: Boolean = false,
    onLogin: (() -> Unit)? = null,
) {
    // 多个 StateFlow 聚合为单一 ProfileUiState，交互与视觉保持不变
    val vm: ProfileViewModel = viewModel(factory = ProfileViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    val user = state.user
    val kernelStatus = state.kernelStatus
    val lineName = state.lineName
    val appUpdate = state.appUpdate
    val appReleases = state.appReleases
    val routingMode = state.routingMode
    val routingAllowed = state.routingAllowed
    val routingDenied = state.routingDenied
    val routingSummary = AppRouting.summary(routingMode, routingAllowed, routingDenied)
    val aiProviders = state.aiProviders
    val searchConfig by repo.searchProviders.config.collectAsState()
    val customInstructions by repo.agentCustomInstructions.collectAsState()
    val context = LocalContext.current
    val t = LocalTokens.current
    // 主题摘要里的字体名要跟着资源包目录走，目录里加了字体这里也能显示对
    val fontPacks = state.fontPacks
    val fontLabel = AppFont.entries.firstOrNull { it.id == appearance.fontId }?.label
        ?: fontPacks.firstOrNull { it.fontId == appearance.fontId }?.label
        ?: "黑体"
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    var lineSheetOpen by remember { mutableStateOf(false) }
    var needsPermission by remember { mutableStateOf(AppPermissions.missing(context) != null) }
    val current = page?.let { name -> ProfilePage.entries.firstOrNull { it.name == name } }
    val linuxEnvState by repo.linuxEnv.state.collectAsState()
    val fraction = trafficFraction(user)

    // 子页面与弹层占满整屏，底栏不再出现
    HideBottomBar(current != null || lineSheetOpen)

    BackHandler(enabled = current != null) {
        page = null
    }

    if (current != null) {
        when (current) {
            ProfilePage.Account -> AccountScreen(
                repo = repo,
                onBack = { page = null },
                isGuest = isGuest,
                onLogin = onLogin ?: {},
            )
            ProfilePage.Kernel -> KernelScreen(repo = repo, onBack = { page = null })
            ProfilePage.Permissions -> PermissionsScreen(onBack = { page = null })
            ProfilePage.Appearance -> AppearanceScreen(
                repo = repo,
                appearance = appearance,
                onAppearance = onAppearance,
                onBack = { page = null },
            )
            ProfilePage.Update -> UpdateScreen(repo = repo, onBack = { page = null })
            ProfilePage.Routing -> AppRoutingScreen(repo = repo, onBack = { page = null })
            ProfilePage.Logs -> LogsScreen(onBack = { page = null })
            ProfilePage.About -> AboutScreen(
                repo = repo,
                onBack = { page = null },
                onOpenUpdate = { page = ProfilePage.Update.name },
            )
            ProfilePage.AiProviders -> AiProvidersScreen(
                repo = repo,
                onBack = { page = null },
            )
            ProfilePage.Search -> SearchSettingsScreen(
                repo = repo,
                onBack = { page = null },
            )
            ProfilePage.AgentPrompt -> AgentPromptScreen(
                repo = repo,
                onBack = { page = null },
            )
            ProfilePage.LinuxEnv -> LinuxEnvScreen(
                repo = repo,
                onBack = { page = null },
                onOpenTerminal = { page = ProfilePage.Terminal.name },
            )
            ProfilePage.Terminal -> TerminalScreen(
                repo = repo,
                onBack = { page = null },
                onOpenLinuxEnv = { page = ProfilePage.LinuxEnv.name },
            )
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶栏固定，滚动只发生在下面的内容区
        RioluTopBar(
            title = "我的",
            help = ProfileHelp,
            actions = {
                RioluIconButton(
                    icon = RioluIcons.refresh,
                    contentDescription = "刷新",
                    onClick = {
                        vm.refreshUser()
                        needsPermission = AppPermissions.missing(context) != null
                    },
                )
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = ScreenPadding),
        ) {
            // 账号摘要：整卡可点，进入账号与套餐页
            val accountInteraction = remember { MutableInteractionSource() }
            RioluCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(interactionSource = accountInteraction, indication = null) {
                        if (isGuest) {
                            onLogin?.invoke()
                        } else {
                            page = ProfilePage.Account.name
                        }
                    },
            ) {
                Column(modifier = Modifier.padding(RioluSpace.md)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (isGuest) "游客模式" else user?.email ?: "未登录",
                            style = RioluType.headline,
                            color = t.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (isGuest) "登录" else "查看",
                                style = RioluType.captionLarge,
                                color = t.textTertiary,
                            )
                            Icon(
                                imageVector = RioluIcons.chevronRight,
                                contentDescription = null,
                                tint = t.textTertiary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    Row {
                        RioluTag(
                            text = if (isGuest) "未登录" else user?.plan?.takeIf { it.isNotBlank() } ?: "未订阅",
                        )
                    }
                    Spacer(modifier = Modifier.height(RioluSpace.md))
                    if (isGuest) {
                        Text(
                            text = "登录后同步套餐与流量",
                            style = RioluType.captionLarge,
                            color = t.textSecondary,
                        )
                    } else {
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth(),
                                color = t.textPrimary,
                                trackColor = t.bgFill,
                            )
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = user.trafficText(),
                                style = RioluType.captionLarge,
                                color = t.textSecondary,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "到期 ${expiryText(user)}",
                                style = RioluType.captionLarge,
                                color = t.textSecondary,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(RioluSpace.lg))
            SectionTitle(text = "应用设置")
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            RioluCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    RioluNavRow(
                        title = "线路",
                        value = lineName,
                        onClick = { lineSheetOpen = true },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "内核组件",
                        value = kernelStatusText(kernelStatus),
                        onClick = { page = ProfilePage.Kernel.name },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "权限管理",
                        value = if (needsPermission) "有项待开启" else "全部已开启",
                        valueColor = if (needsPermission) t.dangerColor else null,
                        onClick = { page = ProfilePage.Permissions.name },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "分应用代理",
                        value = routingSummary,
                        onClick = { page = ProfilePage.Routing.name },
                    )
                    RioluDivider()
                    RioluSwitchRow(
                        title = "公共下载镜像",
                        subtitle = "关闭后只直连 GitHub 与 Alpine 官方源，不向第三方代理暴露访问记录",
                        checked = state.downloadMirrorsEnabled,
                        onCheckedChange = { vm.setDownloadMirrors(it) },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "主题",
                        value = appearance.summary(fontLabel),
                        onClick = { page = ProfilePage.Appearance.name },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "AI 供应商",
                        value = when {
                            aiProviders.isEmpty() -> "未配置"
                            else -> "已启用 ${aiProviders.count { it.enabled }} / ${aiProviders.size}"
                        },
                        onClick = { page = ProfilePage.AiProviders.name },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "搜索服务",
                        value = searchConfig.primaryLabel(),
                        onClick = { page = ProfilePage.Search.name },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "Agent 指令",
                        value = if (customInstructions.isBlank()) "默认" else "已自定义",
                        onClick = { page = ProfilePage.AgentPrompt.name },
                    )
                    RioluDivider()
                    val envUpgradePending = repo.linuxEnv.upgradePending()
                    RioluNavRow(
                        title = "Linux 环境",
                        value = when (val envState = linuxEnvState) {
                            is LinuxEnvState.Absent -> if (envUpgradePending) "可升级" else "未安装"
                            is LinuxEnvState.Paused -> if (envUpgradePending) "升级已暂停" else "已暂停"
                            is LinuxEnvState.Installing -> when (envState.phase) {
                                com.riolu.vpn.linux.LinuxEnvPhase.Provisioning -> "初始化记忆库"
                                else -> "安装中 " + envState.progress + "%"
                            }
                            is LinuxEnvState.Ready -> "已就绪"
                            is LinuxEnvState.Failed -> if (envUpgradePending) "升级失败" else "安装失败"
                        },
                        valueColor = when {
                            linuxEnvState is LinuxEnvState.Failed -> t.dangerColor
                            linuxEnvState is LinuxEnvState.Absent && envUpgradePending -> t.warningColor
                            else -> null
                        },
                        onClick = { page = ProfilePage.LinuxEnv.name },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "终端",
                        onClick = { page = ProfilePage.Terminal.name },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "运行日志",
                        onClick = { page = ProfilePage.Logs.name },
                    )
                }
            }

            Spacer(modifier = Modifier.height(RioluSpace.lg))
            SectionTitle(text = "关于")
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            RioluCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    RioluNavRow(
                        title = "软件更新",
                        value = when {
                            appUpdate != null -> "有新版 ${appUpdate!!.version}"
                            appReleases.isEmpty() -> "点开检查"
                            else -> "已是最新"
                        },
                        valueColor = when {
                            appUpdate != null -> t.warningColor
                            appReleases.isEmpty() -> t.textTertiary
                            else -> t.successColor
                        },
                        onClick = { page = ProfilePage.Update.name },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "关于精灵VPN",
                        value = BuildConfig.VERSION_NAME,
                        onClick = { page = ProfilePage.About.name },
                    )
                }
            }

            Spacer(modifier = Modifier.height(RioluSpace.lg))
            if (isGuest) {
                RioluButton(
                    text = "登录账号",
                    onClick = { onLogin?.invoke() },
                    modifier = Modifier.fillMaxWidth(),
                    style = RioluButtonStyle.Primary,
                )
            } else {
                RioluButton(
                    text = "退出登录",
                    onClick = { vm.logout() },
                    modifier = Modifier.fillMaxWidth(),
                    style = RioluButtonStyle.Outline,
                )
            }

            Spacer(modifier = Modifier.height(RioluSpace.xl + LocalBarReserve.current))
        }
    }

    if (lineSheetOpen) {
        LineSheet(repo = repo, onDismiss = { lineSheetOpen = false })
    }
}

private val ProfileHelp = HelpContent(
    title = "我的",
    sections = listOf(
        HelpSection(
            heading = "账号与套餐",
            body = "登录后在这里查看套餐余量、到期时间、签到与流量明细；点账号卡片进入详情。",
        ),
        HelpSection(
            heading = "游客模式",
            body = "未登录时显示为游客模式，本地设置照常可用；点账号卡片或底部登录按钮即可登录同步账号与订阅。",
        ),
        HelpSection(
            heading = "应用设置",
            body = "线路、内核组件、权限、分应用代理、主题、AI 供应商与运行日志都在这里集中管理；AI 供应商的 API Key 加密存在本机。",
        ),
    ),
)
