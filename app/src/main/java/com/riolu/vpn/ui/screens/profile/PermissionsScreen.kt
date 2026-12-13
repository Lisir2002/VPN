package com.riolu.vpn.ui.screens.profile

import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.system.AppPermissions
import com.riolu.vpn.system.PermissionKind
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluInfoRow
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor

/**
 * 权限管理：三项系统权限各成一段，缺失时只在这一项下面给按钮，不整页堆按钮。
 */
@Composable
internal fun PermissionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val t = LocalTokens.current
    var needsStorage by remember { mutableStateOf(AppPermissions.needsAllFilesAccess()) }
    var needsNotification by remember { mutableStateOf(AppPermissions.needsNotification(context)) }
    var vpnGranted by remember { mutableStateOf(VpnService.prepare(context) == null) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        // 从系统设置回来后重新解析权限与日志目录，新授权立即生效
        needsStorage = AppPermissions.needsAllFilesAccess()
        needsNotification = AppPermissions.needsNotification(context)
        vpnGranted = VpnService.prepare(context) == null
        RioluLogger.currentStore()?.refreshDir()
    }
    val openSettings: (PermissionKind) -> Unit = { kind ->
        runCatching {
            launcher.launch(AppPermissions.settingsIntent(context, kind))
        }.onFailure { RioluLogger.e("Permission", "无法打开系统设置页", it) }
    }

    ProfileSubPage(title = ProfilePage.Permissions.title, onBack = onBack) {
        PermissionBlock(
            title = "手机存储写入",
            description = "用于把运行日志写到公共目录，方便用文件管理器取走。",
            granted = !needsStorage,
            actionText = "去开启",
            onAction = { openSettings(PermissionKind.AllFiles) },
        )
        Spacer(modifier = Modifier.height(RioluSpace.lg))

        PermissionBlock(
            title = "通知",
            description = "连接状态与内核更新提示走系统通知。",
            granted = !needsNotification,
            actionText = "去开启",
            onAction = { openSettings(PermissionKind.Notification) },
        )
        Spacer(modifier = Modifier.height(RioluSpace.lg))

        SectionTitle(text = "VPN 隧道")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = RioluSpace.md, vertical = RioluSpace.xs)) {
                RioluInfoRow(
                    label = "授权状态",
                    value = if (vpnGranted) "已授权" else "首次连接时申请",
                )
                RioluDivider()
                RioluInfoRow(label = "说明", value = "由系统弹窗确认，无需手动设置")
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        Text(
            text = "授权后返回本页即刷新状态，无需重启应用。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
    }
}

@Composable
private fun PermissionBlock(
    title: String,
    description: String,
    granted: Boolean,
    actionText: String,
    onAction: () -> Unit,
) {
    val t = LocalTokens.current
    SectionTitle(text = title)
    Spacer(modifier = Modifier.height(RioluSpace.xs))
    RioluCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = RioluSpace.md, vertical = RioluSpace.sm)) {
            RioluInfoRow(
                label = "当前状态",
                value = if (granted) "已开启" else "未开启",
                valueColor = if (granted) t.textPrimary else t.dangerColor,
            )
            Text(text = description, style = RioluType.caption, color = t.textTertiary)
            if (!granted) {
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                RioluButton(
                    text = actionText,
                    onClick = onAction,
                    modifier = Modifier.fillMaxWidth(),
                    style = RioluButtonStyle.Secondary,
                )
            }
        }
    }
}
