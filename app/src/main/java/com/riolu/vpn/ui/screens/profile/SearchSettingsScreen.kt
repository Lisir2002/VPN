package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.riolu.vpn.core.agent.SearchProviderConfig
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluErrorBanner
import com.riolu.vpn.ui.components.RioluTextField
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.successColor
import kotlinx.coroutines.delay

/**
 * 搜索服务设置：选择主搜索源，填写可选的 SearXNG / Tavily / 博查配置。
 *
 * 必应始终可用不需要配置；外部服务只在填写后生效，密钥加密保存在本机。
 */
@Composable
internal fun SearchSettingsScreen(repo: Repository, onBack: () -> Unit) {
    val t = LocalTokens.current
    val config by repo.searchProviders.config.collectAsState()
    var primary by rememberSaveable { mutableStateOf(config.primary) }
    var searxngUrl by rememberSaveable { mutableStateOf(config.searxngUrl) }
    var searxngKey by remember { mutableStateOf(config.searxngKey) }
    var tavilyKey by remember { mutableStateOf(config.tavilyKey) }
    var bochaKey by remember { mutableStateOf(config.bochaKey) }
    var searxngKeyVisible by remember { mutableStateOf(false) }
    var tavilyKeyVisible by remember { mutableStateOf(false) }
    var bochaKeyVisible by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }

    LaunchedEffect(saved) {
        if (saved) {
            delay(2000L)
            saved = false
        }
    }

    fun save() {
        val url = searxngUrl.trim()
        val message = when {
            primary == SearchProviderConfig.PRIMARY_SEARXNG && url.isBlank() ->
                "使用 SearXNG 前请先填写实例地址"
            url.isNotBlank() && !url.startsWith("http://") && !url.startsWith("https://") ->
                "SearXNG 地址需要以 http:// 或 https:// 开头"
            primary == SearchProviderConfig.PRIMARY_TAVILY && tavilyKey.isBlank() ->
                "使用 Tavily 前请先填写 API Key"
            primary == SearchProviderConfig.PRIMARY_BOCHA && bochaKey.isBlank() ->
                "使用博查前请先填写 API Key"
            else -> null
        }
        if (message != null) {
            error = message
            saved = false
            return
        }
        repo.searchProviders.save(
            SearchProviderConfig(
                primary = primary,
                searxngUrl = url,
                searxngKey = searxngKey,
                tavilyKey = tavilyKey,
                bochaKey = bochaKey,
            ),
        )
        error = null
        saved = true
    }

    ProfileSubPage(title = "搜索服务", onBack = onBack, help = SearchSettingsHelp) {
        SectionTitle(text = "主搜索源")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column {
                SearchPrimaryOption(
                    label = "自动选择",
                    subtitle = "优先使用已配置的 SearXNG、Tavily、博查，否则使用必应",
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
                RioluDivider()
                SearchPrimaryOption(
                    label = "SearXNG",
                    subtitle = "自建或第三方实例，需要实例地址，令牌可选",
                    selected = primary == SearchProviderConfig.PRIMARY_SEARXNG,
                    onClick = { primary = SearchProviderConfig.PRIMARY_SEARXNG; saved = false },
                )
                RioluDivider()
                SearchPrimaryOption(
                    label = "Tavily",
                    subtitle = "面向 AI 的搜索 API，按额度计费，需要 API Key",
                    selected = primary == SearchProviderConfig.PRIMARY_TAVILY,
                    onClick = { primary = SearchProviderConfig.PRIMARY_TAVILY; saved = false },
                )
                RioluDivider()
                SearchPrimaryOption(
                    label = "博查",
                    subtitle = "中文网页搜索 API，带站点与摘要信息，需要 API Key",
                    selected = primary == SearchProviderConfig.PRIMARY_BOCHA,
                    onClick = { primary = SearchProviderConfig.PRIMARY_BOCHA; saved = false },
                )
            }
        }
        Spacer(modifier = Modifier.height(RioluSpace.md))
        Text(
            text = "无论主源选哪个，GitHub 与抖音相关问题在自动模式下仍会走站内搜索；" +
                "外部服务失败时自动回退必应并在结果里说明。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        SectionTitle(text = "SearXNG")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(RioluSpace.sm)) {
                RioluTextField(
                    value = searxngUrl,
                    onValueChange = { searxngUrl = it; error = null; saved = false },
                    placeholder = "实例地址，例如 https://search.example.com",
                    keyboardType = KeyboardType.Uri,
                )
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                SecretInput(
                    value = searxngKey,
                    onValueChange = { searxngKey = it; error = null; saved = false },
                    placeholder = "访问令牌（可选）",
                    visible = searxngKeyVisible,
                    onToggleVisible = { searxngKeyVisible = !searxngKeyVisible },
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "实例需在 settings.yml 的 search.formats 中包含 json，否则搜索会返回 403。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        SectionTitle(text = "Tavily")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(RioluSpace.sm)) {
                SecretInput(
                    value = tavilyKey,
                    onValueChange = { tavilyKey = it; error = null; saved = false },
                    placeholder = "Tavily API Key",
                    visible = tavilyKeyVisible,
                    onToggleVisible = { tavilyKeyVisible = !tavilyKeyVisible },
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "在 tavily.com 获取 API Key；默认使用基础搜索并关闭回答与原始正文，尽量节省额度。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        SectionTitle(text = "博查")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(RioluSpace.sm)) {
                SecretInput(
                    value = bochaKey,
                    onValueChange = { bochaKey = it; error = null; saved = false },
                    placeholder = "博查 API Key",
                    visible = bochaKeyVisible,
                    onToggleVisible = { bochaKeyVisible = !bochaKeyVisible },
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "在博查开放平台获取 API Key；搜索时请求摘要字段，减少额外抓取。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )

        if (error != null) {
            Spacer(modifier = Modifier.height(RioluSpace.md))
            RioluErrorBanner(text = error!!)
        }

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
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Text(
            text = "密钥使用本机加密保存，不随账号同步；所有搜索请求都在容器内发出。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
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

@Composable
private fun SecretInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    visible: Boolean,
    onToggleVisible: () -> Unit,
) {
    val t = LocalTokens.current
    RioluTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailing = {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onToggleVisible,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (visible) RioluIcons.eyeOff else RioluIcons.eye,
                    contentDescription = if (visible) "隐藏密钥" else "显示密钥",
                    tint = t.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
    )
}

private val SearchSettingsHelp = HelpContent(
    title = "搜索服务",
    sections = listOf(
        HelpSection(
            heading = "主搜索源",
            body = "自动选择会按 SearXNG、Tavily、博查的顺序使用已配置的外部服务，都没有时使用必应。" +
                "GitHub 与抖音相关问题自动走站内搜索，不交给通用网页搜索。",
        ),
        HelpSection(
            heading = "SearXNG",
            body = "填写实例根地址即可，例如 https://search.example.com；需要鉴权时再填访问令牌。" +
                "实例必须在 settings.yml 的 search.formats 中启用 json，否则接口会返回 403。",
        ),
        HelpSection(
            heading = "Tavily 与博查",
            body = "两者都是按额度计费的搜索 API，需要填写对应平台的 API Key。" +
                "调用失败时会自动回退必应并在搜索结果中提示原因。",
        ),
        HelpSection(
            heading = "密钥保存",
            body = "SearXNG 令牌、Tavily Key、博查 Key 使用本机密钥加密保存，只存在这台设备上，不随账号同步。",
        ),
    ),
)
