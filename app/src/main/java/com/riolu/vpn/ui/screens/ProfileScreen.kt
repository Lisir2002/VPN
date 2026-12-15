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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.riolu.vpn.BuildConfig
import com.riolu.vpn.data.Repository
import com.riolu.vpn.vpn.AppRouting
import com.riolu.vpn.core.model.trafficText
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.system.AppPermissions
import com.riolu.vpn.ui.components.HideBottomBar
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.ScreenPadding
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluIconButton
import com.riolu.vpn.ui.components.RioluNavRow
import com.riolu.vpn.ui.components.RioluTag
import com.riolu.vpn.ui.components.RioluTopBar
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.screens.profile.AboutScreen
import com.riolu.vpn.ui.screens.profile.AccountScreen
import com.riolu.vpn.ui.screens.profile.AppearanceScreen
import com.riolu.vpn.ui.screens.profile.KernelScreen
import com.riolu.vpn.ui.screens.profile.LineSheet
import com.riolu.vpn.ui.screens.profile.LogsScreen
import com.riolu.vpn.ui.screens.profile.PermissionsScreen
import com.riolu.vpn.ui.screens.profile.UpdateScreen
import com.riolu.vpn.ui.screens.profile.ProfilePage
import com.riolu.vpn.ui.screens.profile.expiryText
import com.riolu.vpn.ui.screens.profile.kernelStatusText
import com.riolu.vpn.ui.screens.profile.trafficFraction
import com.riolu.vpn.ui.fonts.FontCatalog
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
import kotlinx.coroutines.launch

/**
 * 我的：首页只留账号摘要与一张入口清单，运行状态、内核、权限、日志各自成独立页面。
 */
@Composable
fun ProfileScreen(
    repo: Repository,
    appearance: Appearance,
    onAppearance: (Appearance) -> Unit,
) {
    val user by repo.user.collectAsState()
    val kernelStatus by repo.kernelStatus.collectAsState()
    val lineName by repo.lineName.collectAsState()
    val appUpdate by repo.appUpdate.collectAsState()
    val appReleases by repo.appReleases.collectAsState()
    val routingMode by repo.routingMode.collectAsState()
    val routingAllowed by repo.routingAllowed.collectAsState()
    val routingDenied by repo.routingDenied.collectAsState()
    val routingSummary = AppRouting.summary(routingMode, routingAllowed, routingDenied)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val t = LocalTokens.current
    // 主题摘要里的字体名要跟着资源包目录走，目录里加了字体这里也能显示对
    val fontPacks by FontCatalog.packs.collectAsState()
    val fontLabel = AppFont.entries.firstOrNull { it.id == appearance.fontId }?.label
        ?: fontPacks.firstOrNull { it.fontId == appearance.fontId }?.label
        ?: "黑体"
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    var lineSheetOpen by remember { mutableStateOf(false) }
    var needsPermission by remember { mutableStateOf(AppPermissions.missing(context) != null) }
    val current = page?.let { name -> ProfilePage.entries.firstOrNull { it.name == name } }
    val fraction = trafficFraction(user)

    // 子页面与弹层占满整屏，底栏不再出现
    HideBottomBar(current != null || lineSheetOpen)

    BackHandler(enabled = current != null) {
        page = null
    }

    if (current != null) {
        when (current) {
            ProfilePage.Account -> AccountScreen(repo = repo, onBack = { page = null })
            ProfilePage.Kernel -> KernelScreen(repo = repo, onBack = { page = null })
            ProfilePage.Permissions -> PermissionsScreen(onBack = { page = null })
            ProfilePage.Appearance -> AppearanceScreen(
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
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶栏固定，滚动只发生在下面的内容区
        RioluTopBar(
            title = "我的",
            actions = {
                RioluIconButton(
                    icon = RioluIcons.refresh,
                    contentDescription = "刷新",
                    onClick = {
                        scope.launch { repo.refreshUser() }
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
                        page = ProfilePage.Account.name
                    },
            ) {
                Column(modifier = Modifier.padding(RioluSpace.md)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = user?.email ?: "未登录",
                            style = RioluType.headline,
                            color = t.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "查看 ›",
                            style = RioluType.captionLarge,
                            color = t.textTertiary,
                        )
                    }
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    Row {
                        RioluTag(text = user?.plan?.takeIf { it.isNotBlank() } ?: "未订阅")
                    }
                    Spacer(modifier = Modifier.height(RioluSpace.md))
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
                    RioluNavRow(
                        title = "主题",
                        value = appearance.summary(fontLabel),
                        onClick = { page = ProfilePage.Appearance.name },
                    )
                    RioluDivider()
                    RioluNavRow(
                        title = "运行日志",
                        subtitle = RioluLogger.currentStore()?.currentDir()?.absolutePath ?: "应用专属目录",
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
            RioluButton(
                text = "退出登录",
                onClick = { repo.logout() },
                modifier = Modifier.fillMaxWidth(),
                style = RioluButtonStyle.Outline,
            )

            Spacer(modifier = Modifier.height(RioluSpace.sm))
            Text(
                text = "构建 ${BuildConfig.BUILD_STAMP}",
                style = RioluType.footnote,
                color = t.textTertiary,
            )

            Spacer(modifier = Modifier.height(RioluSpace.xl + LocalBarReserve.current))
        }
    }

    if (lineSheetOpen) {
        LineSheet(repo = repo, onDismiss = { lineSheetOpen = false })
    }
}
