package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riolu.vpn.core.agent.SearchProviderConfig
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.successColor
import kotlinx.coroutines.delay

/**
 * 搜索服务设置：只保留免密钥的搜索方式。
 *
 * 自动选择会把通用问题交给必应，GitHub 与抖音相关问题走站内搜索；
 * 也可以固定使用必应网页搜索。
 */
@Composable
internal fun SearchSettingsScreen(repo: Repository, onBack: () -> Unit) {
    val t = LocalTokens.current
    val config by repo.searchProviders.config.collectAsState()
    var primary by rememberSaveable { mutableStateOf(config.primary) }
    var saved by remember { mutableStateOf(false) }

    LaunchedEffect(saved) {
        if (saved) {
            delay(2000L)
            saved = false
        }
    }

    fun save() {
        repo.searchProviders.save(SearchProviderConfig(primary = primary))
        saved = true
    }

    ProfileSubPage(title = "搜索服务", onBack = onBack, help = SearchSettingsHelp) {
        SectionTitle(text = "主搜索源")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column {
                SearchPrimaryOption(
                    label = "自动选择",
                    subtitle = "通用问题用必应，GitHub 与抖音相关问题走站内搜索",
                    selected = primary == SearchProviderConfig.PRIMARY_AUTO,
                    onClick = { primary = SearchProviderConfig.PRIMARY_AUTO; saved = false },
                )
                RioluDivider()
                SearchPrimaryOption(
                    label = "必应",
                    subtitle = "免密钥，国内可直接访问",
                    selected = primary == SearchProviderConfig.PRIMARY_BING,
                    onClick = { primary = SearchProviderConfig.PRIMARY_BING; saved = false },
                )
            }
        }
        Spacer(modifier = Modifier.height(RioluSpace.md))
        Text(
            text = "当前搜索服务只使用免密钥来源：必应网页搜索，以及自动分流的 GitHub 与抖音站内搜索。" +
                "外部 API 搜索暂不接入，也不需要填写任何密钥。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        RioluButton(
            text = "保存设置",
            onClick = { save() },
            modifier = Modifier.fillMaxWidth(),
        )
        if (saved) {
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            Text(
                text = "已保存",
                style = RioluType.caption,
                color = t.successColor,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
private fun SearchPrimaryOption(
    label: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val t = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = RioluSpace.md, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = RioluType.bodyStrong, color = t.textPrimary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = subtitle, style = RioluType.caption, color = t.textTertiary)
        }
        if (selected) {
            Spacer(modifier = Modifier.size(RioluSpace.xs))
            Icon(
                imageVector = RioluIcons.check,
                contentDescription = "已选择",
                tint = t.textPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private val SearchSettingsHelp = HelpContent(
    title = "搜索服务",
    sections = listOf(
        HelpSection(
            heading = "主搜索源",
            body = "自动选择会把通用问题交给必应网页搜索，GitHub 与抖音相关问题走站内搜索；" +
                "固定选择必应时始终使用必应网页搜索。",
        ),
        HelpSection(
            heading = "免密钥搜索",
            body = "当前只保留免密钥搜索方式，不再提供需要 API Key 或实例地址的外部搜索服务，也不需要填写任何密钥。",
        ),
        HelpSection(
            heading = "历史配置",
            body = "旧版本保存过的外部搜索地址与密钥会在启动读取设置时自动清理。",
        ),
    ),
)
