package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.Alignment
import com.riolu.vpn.ui.vm.ProfileViewModel
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.riolu.vpn.BuildConfig
import com.riolu.vpn.R
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluInfoRow
import com.riolu.vpn.ui.components.RioluNavRow
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 关于页：应用身份、运行信息、组成组件与合规说明。
 *
 * 只展示能核对到的事实：版本号取自构建产物，内核与线路状态取自运行时，
 * 组件与字体来源写在这里，用户不必去翻仓库也能知道这东西由什么拼起来。
 */
@Composable
internal fun AboutScreen(
    repo: Repository,
    onBack: () -> Unit,
    onOpenUpdate: () -> Unit,
) {
    val t = LocalTokens.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    // T-Profile：4 处 collectAsState 聚合为单一 ProfileUiState，交互与视觉零变化
    val vm: ProfileViewModel = viewModel(factory = ProfileViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    val kernelStatus = state.kernelStatus
    val lineName = state.lineName
    val nodes = state.nodes

    ProfileSubPage(title = ProfilePage.About.title, onBack = onBack) {
        // 身份区：图标、名称、版本与一句定位
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = RioluSpace.md, bottom = RioluSpace.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painter = painterResource(R.mipmap.ic_launcher_foreground),
                contentDescription = null,
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(18.dp)),
            )
            Spacer(modifier = Modifier.height(RioluSpace.sm))
            Text(
                text = stringResource(R.string.app_name),
                style = RioluType.headline,
                color = t.textPrimary,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "运行在 mihomo 内核上的安卓隧道客户端",
                style = RioluType.captionLarge,
                color = t.textSecondary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "版本 ${BuildConfig.VERSION_NAME}",
                style = RioluType.footnote,
                color = t.textTertiary,
            )
        }

        SectionTitle(text = "运行信息")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = RioluSpace.md)) {
                RioluInfoRow(label = "版本号", value = BuildConfig.VERSION_NAME)
                RioluDivider()
                RioluInfoRow(label = "构建版本", value = BuildConfig.VERSION_CODE.toString())
                RioluDivider()
                RioluInfoRow(label = "构建时间", value = BuildConfig.BUILD_STAMP)
                RioluDivider()
                RioluInfoRow(label = "内核组件", value = kernelStatusText(kernelStatus))
                RioluDivider()
                RioluInfoRow(label = "门户线路", value = lineName)
                RioluDivider()
                RioluInfoRow(label = "节点数量", value = "${nodes.size} 个")
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        SectionTitle(text = "组成")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(RioluSpace.md)) {
                CreditLine(
                    title = "mihomo",
                    note = "代理内核，负责协议解析与隧道转发",
                )
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                CreditLine(
                    title = "haze",
                    note = "底部胶囊的玻璃材质与折射",
                )
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                CreditLine(
                    title = "Jetpack Compose · OkHttp",
                    note = "界面与网络请求",
                )
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                CreditLine(
                    title = "开源字体",
                    note = "思源宋体、霞鹜文楷、得意黑、霞鹜漫黑，均按 SIL OFL 分发，按需下载",
                )
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        SectionTitle(text = "隐私与合规")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(RioluSpace.md)) {
                Text(
                    text = "应用本身不收集使用数据，不含广告与第三方统计。订阅、节点与套餐由你登录的服务方提供，" +
                        "应用只按其接口读写。应用启动及更新时会访问 GitHub 发布页检查版本，内核与字体资源同样从该发布页下载。" +
                        "运行日志与崩溃记录仅保存在应用私有目录，可用于自行导出排查。",
                    style = RioluType.body,
                    color = t.textSecondary,
                )
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                Text(
                    text = "请遵守所在地法律法规与所接入服务的条款使用本应用。",
                    style = RioluType.body,
                    color = t.textSecondary,
                )
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        SectionTitle(text = "开源与反馈")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column {
                RioluNavRow(
                    title = "更新日志",
                    subtitle = "查看每个版本的改动",
                    onClick = onOpenUpdate,
                )
                RioluDivider()
                RioluNavRow(
                    title = "项目地址",
                    subtitle = "github.com/Lisir2002/VPN",
                    onClick = {
                        runCatching { uriHandler.openUri("https://github.com/Lisir2002/VPN") }
                    },
                )
                RioluDivider()
                RioluNavRow(
                    title = "开源许可",
                    subtitle = "第三方组件与字体授权说明",
                    onClick = {
                        runCatching {
                            uriHandler.openUri("https://github.com/Lisir2002/VPN/blob/main/THIRD_PARTY_NOTICES.md")
                        }
                    },
                )
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.md))
        Text(
            text = "构建 ${BuildConfig.BUILD_STAMP} · 签名 CN=Riolu VPN",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
    }
}

/** 组成清单一行：名称加一句它在应用里做什么 */
@Composable
private fun CreditLine(title: String, note: String) {
    val t = LocalTokens.current
    Row(verticalAlignment = Alignment.Top) {
        Column(modifier = Modifier.width(120.dp)) {
            Text(text = title, style = RioluType.body, color = t.textPrimary)
        }
        Spacer(modifier = Modifier.width(RioluSpace.sm))
        Text(text = note, style = RioluType.captionLarge, color = t.textSecondary)
    }
}