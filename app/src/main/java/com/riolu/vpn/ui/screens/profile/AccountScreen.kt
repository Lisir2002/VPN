package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.mutableStateOf
import com.riolu.vpn.ui.vm.ProfileViewModel
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.riolu.vpn.R
import com.riolu.vpn.data.Repository
import com.riolu.vpn.core.model.formatGb
import com.riolu.vpn.core.model.toTrafficGb
import com.riolu.vpn.core.model.trafficText
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluInfoRow
import com.riolu.vpn.ui.components.RioluTag
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 账号与套餐：只放账号本身的数据与签到，运行状态不在这一页。
 */
@Composable
internal fun AccountScreen(
    repo: Repository,
    onBack: () -> Unit,
    isGuest: Boolean = false,
    onLogin: () -> Unit = {},
) {
    // T-Profile：3 处 collectAsState 聚合为单一 ProfileUiState，交互与视觉零变化
    val vm: ProfileViewModel = viewModel(factory = ProfileViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    val user = state.user
    val nodes = state.nodes
    val t = LocalTokens.current
    var checkinResult by remember { mutableStateOf<String?>(null) }
    val fraction = trafficFraction(user)
    val used = user?.usedGb.toTrafficGb()
    val total = user?.totalGb.toTrafficGb()

    ProfileSubPage(title = ProfilePage.Account.title, onBack = onBack, help = AccountHelp) {
        if (isGuest) {
            RioluCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(RioluSpace.md)) {
                    Text(text = "未登录", style = RioluType.headline, color = t.textPrimary)
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    Text(
                        text = "登录后查看套餐余量与流量明细",
                        style = RioluType.captionLarge,
                        color = t.textSecondary,
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.md))
                    RioluButton(
                        text = "登录账号",
                        onClick = onLogin,
                        modifier = Modifier.fillMaxWidth(),
                        style = RioluButtonStyle.Primary,
                    )
                }
            }
            return@ProfileSubPage
        }
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(RioluSpace.md)) {
                Text(
                    text = user?.email ?: "未登录",
                    style = RioluType.headline,
                    color = t.textPrimary,
                )
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Row(horizontalArrangement = Arrangement.spacedBy(RioluSpace.xs)) {
                    RioluTag(text = user?.plan?.takeIf { it.isNotBlank() } ?: "未订阅")
                    RioluTag(text = trafficTag(user))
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
                        text = "已用 ${user.trafficText()}",
                        style = RioluType.captionLarge,
                        color = t.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (used != null && total != null) {
                            "剩余 ${formatGb((total - used).coerceAtLeast(0.0))} GB"
                        } else {
                            "—"
                        },
                        style = RioluType.captionLarge,
                        color = t.textSecondary,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.sm))
        SectionTitle(text = "套餐信息")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluInfoRow(label = "到期时间", value = expiryText(user))
        RioluDivider()
        RioluInfoRow(label = "账户余额", value = "¥${user?.balance ?: "0"}")
        RioluDivider()
        RioluInfoRow(label = "可用节点", value = "${nodes.size} 个")
        RioluDivider()
        RioluInfoRow(label = "签到", value = "每日一次，流量按门户规则发放")

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        RioluButton(
            text = "每日签到",
            onClick = { vm.checkin { checkinResult = it } },
            modifier = Modifier.fillMaxWidth(),
            style = RioluButtonStyle.Primary,
        )
    }

    checkinResult?.let { message ->
        AccountResultDialog(message = message, onDismiss = { checkinResult = null })
    }
}

/** 签到结果：成功插画 + 门户返回的那句话 */
@Composable
private fun AccountResultDialog(message: String, onDismiss: () -> Unit) {
    val t = LocalTokens.current
    Dialog(onDismissRequest = onDismiss) {
        RioluCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
            Column(
                modifier = Modifier.padding(RioluSpace.md),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_success),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(t.successColor, BlendMode.SrcIn),
                    modifier = Modifier.size(96.dp),
                )
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                Text(text = "签到结果", style = RioluType.headline, color = t.textPrimary)
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Text(
                    text = message,
                    style = RioluType.body,
                    color = t.textPrimary,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(RioluSpace.md))
                RioluButton(
                    text = "知道了",
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private val AccountHelp = HelpContent(
    title = "账号与套餐",
    sections = listOf(
        HelpSection(
            heading = "套餐与流量",
            body = "套餐名称、到期时间、余额与已用流量由门户下发，刷新即重新拉取。",
        ),
        HelpSection(
            heading = "每日签到",
            body = "每日可签到一次，流量按门户规则发放。",
        ),
        HelpSection(
            heading = "游客模式",
            body = "未登录时只显示本地信息，登录后才能查看套餐、签到与流量明细。",
        ),
    ),
)
