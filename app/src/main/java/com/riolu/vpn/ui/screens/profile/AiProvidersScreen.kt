package com.riolu.vpn.ui.screens.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.riolu.vpn.core.model.AiEndpoints
import com.riolu.vpn.core.model.AiModel
import com.riolu.vpn.core.model.AiProtocol
import com.riolu.vpn.core.model.AiProvider
import com.riolu.vpn.core.model.HeaderEntry
import com.riolu.vpn.data.AiModelCatalog
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.components.GlassBarCanvas
import com.riolu.vpn.ui.components.GlassBarItem
import com.riolu.vpn.ui.components.GlassBarScrim
import com.riolu.vpn.ui.components.GlassBottomBar
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluErrorBanner
import com.riolu.vpn.ui.components.RioluIconButton
import com.riolu.vpn.ui.components.RioluNavRow
import com.riolu.vpn.ui.components.RioluSegmented
import com.riolu.vpn.ui.components.RioluSwitch
import com.riolu.vpn.ui.components.RioluTag
import com.riolu.vpn.ui.components.RioluTextField
import com.riolu.vpn.ui.components.RioluTopBar
import com.riolu.vpn.ui.components.ScreenPadding
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.components.glassActionBarReserve
import com.riolu.vpn.ui.components.rememberGlassBarTokens
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.ui.vm.ProfileViewModel
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.launch

/**
 * AI 供应商接入设置：列表 + 添加 / 编辑。
 *
 * 列表页只展示名称、上游格式与启用状态，点一条进入编辑；
 * 编辑页按「基本信息」「选项」两块排，上游格式用分段选择而不是下拉，
 * 选中的协议决定实际请求地址与专属开关，保存前会校验名称、地址与并发数。
 */
@Composable
internal fun AiProvidersScreen(repo: Repository, onBack: () -> Unit) {
    val vm: ProfileViewModel = viewModel(factory = ProfileViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    val providers = state.aiProviders
    val t = LocalTokens.current
    var creating by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = creating || editingId != null) {
        creating = false
        editingId = null
    }

    val editing = editingId?.let { id -> providers.firstOrNull { it.id == id } }
    if (creating || editing != null) {
        AiProviderEditScreen(
            initial = editing ?: AiProvider(id = "", name = ""),
            isNew = editing == null,
            onBack = {
                creating = false
                editingId = null
            },
            onSave = { provider ->
                vm.saveAiProvider(provider)
                creating = false
                editingId = null
            },
            onPersist = { provider -> vm.saveAiProvider(provider) },
            onPersistModels = { id, models, defaultModel ->
                vm.setAiProviderModels(id, models, defaultModel)
            },
            onDelete = { id ->
                vm.deleteAiProvider(id)
                creating = false
                editingId = null
            },
        )
        return
    }

    ProfileSubPage(
        title = "AI 供应商",
        onBack = onBack,
        help = AiProvidersHelp,
        actions = {
            RioluIconButton(
                icon = RioluIcons.plus,
                contentDescription = "添加供应商",
                onClick = { creating = true },
            )
        },
    ) {
        if (providers.isEmpty()) {
            RioluCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(RioluSpace.md),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(text = "还没有 AI 供应商", style = RioluType.title, color = t.textPrimary)
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    Text(
                        text = "添加一家供应商并填好接入信息，聊天与工具调用会按它的上游格式发请求。",
                        style = RioluType.body,
                        color = t.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.sm))
                    RioluButton(
                        text = "添加供应商",
                        onClick = { creating = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            SectionTitle(text = "已配置")
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            RioluCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    providers.forEachIndexed { index, provider ->
                        if (index > 0) RioluDivider()
                        ProviderRow(provider = provider, onClick = { editingId = provider.id })
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.md))
        Text(
            text = "API Key 与自定义请求头使用本机密钥加密保存，不随账号同步；配置只存在这台设备上。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
    }
}

/** 列表中的一条供应商：名称、上游格式、启用状态与生效地址 */
@Composable
private fun ProviderRow(provider: AiProvider, onClick: () -> Unit) {
    val t = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = RioluSpace.md, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = provider.name.ifBlank { "未命名供应商" },
                    style = RioluType.bodyStrong,
                    color = t.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.width(RioluSpace.xs))
                RioluTag(text = provider.protocol.label)
                Spacer(modifier = Modifier.width(RioluSpace.xs))
                Text(
                    text = if (provider.enabled) "已启用" else "已停用",
                    style = RioluType.caption,
                    color = if (provider.enabled) t.successColor else t.textTertiary,
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = buildString {
                    append(provider.effectiveBaseUrl)
                    if (provider.fullUrl) append(" · 完整 URL")
                    if (provider.maxConcurrency > 0) append(" · 并发 ${provider.maxConcurrency}")
                    if (provider.defaultModel.isNotBlank()) {
                        append(" · 默认 ${provider.defaultModel}")
                    }
                },
                style = RioluType.caption,
                color = t.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Icon(
            imageVector = RioluIcons.chevronRight,
            contentDescription = null,
            tint = t.textTertiary,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** 编辑页底部胶囊的分段：在配置与模型两页之间切换 */
private enum class EditTab(val title: String, val icon: ImageVector) {
    Config("配置", RioluIcons.settings),
    Models("模型", RioluIcons.cube),
}

/**
 * 添加 / 编辑供应商。
 *
 * 底栏在「配置」与「模型」两页之间切换：配置页填名称、密钥、地址与各项开关；
 * 模型页用当前表单里的配置一键拉取模型列表，并点选默认模型。
 * 拉取前先保存配置，拉回的列表与默认模型也立即落盘，避免拉完忘存白拉一趟。
 */
@Composable
private fun AiProviderEditScreen(
    initial: AiProvider,
    isNew: Boolean,
    onBack: () -> Unit,
    onSave: (AiProvider) -> Unit,
    onPersist: (AiProvider) -> AiProvider,
    onPersistModels: (String, List<AiModel>, String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val t = LocalTokens.current
    var currentId by rememberSaveable { mutableStateOf(initial.id) }
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var apiKey by remember(initial.id) { mutableStateOf(initial.apiKey) }
    var keyVisible by remember { mutableStateOf(false) }
    var baseUrl by remember(initial.id) { mutableStateOf(initial.baseUrl) }
    var protocol by remember(initial.id) { mutableStateOf(initial.protocol) }
    var headers by remember(initial.id) { mutableStateOf(initial.headers) }
    var headersOpen by remember { mutableStateOf(false) }
    var enabled by remember(initial.id) { mutableStateOf(initial.enabled) }
    var concurrency by remember(initial.id) { mutableStateOf(initial.maxConcurrency.toString()) }
    var fullUrl by remember(initial.id) { mutableStateOf(initial.fullUrl) }
    var responseApi by remember(initial.id) { mutableStateOf(initial.responseApi) }
    var cacheBreakpoints by remember(initial.id) { mutableStateOf(initial.cacheBreakpoints) }
    var interactionsApi by remember(initial.id) { mutableStateOf(initial.interactionsApi) }
    var models by remember(initial.id) { mutableStateOf(initial.models) }
    var defaultModel by remember(initial.id) { mutableStateOf(initial.defaultModel) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(EditTab.Config) }
    var fetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    var modelQuery by remember { mutableStateOf("") }

    val scope = rememberCoroutineScope()
    val hazeState = rememberHazeState()
    val barTokens = rememberGlassBarTokens()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val reserve = glassActionBarReserve(barTokens, navBottom)
    val editTabs = remember { EditTab.entries.map { GlassBarItem(it.title, it.icon) } }
    val configScroll = rememberScrollState()
    val modelScroll = rememberScrollState()

    // 预览用的临时副本，地址与请求头随输入实时变化，不落盘
    val preview = AiProvider(
        id = currentId,
        name = name,
        apiKey = apiKey,
        baseUrl = baseUrl,
        headers = headers,
        protocol = protocol,
        enabled = enabled,
        maxConcurrency = concurrency.toIntOrNull() ?: 0,
        fullUrl = fullUrl,
        responseApi = responseApi,
        cacheBreakpoints = cacheBreakpoints,
        interactionsApi = interactionsApi,
        models = models,
        defaultModel = defaultModel,
    )
    // Gemini 生成地址里能换成已选默认模型，比留占位符更直观
    val previewModel = defaultModel.takeIf { it.isNotBlank() }
    val endpoint = AiEndpoints.endpoint(preview, model = previewModel)

    /** 校验必填项并组装当前表单；第二项是出错提示，校验通过时为空 */
    fun buildProvider(): Pair<AiProvider, String?> {
        val trimmedName = name.trim()
        val url = baseUrl.trim()
        val badUrl = url.isNotEmpty() &&
            !url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        val parsed = concurrency.trim().ifBlank { "0" }.toIntOrNull()
        val message = when {
            trimmedName.isEmpty() -> "请填写供应商名称"
            badUrl -> "Base URL 需要以 http:// 或 https:// 开头"
            parsed == null -> "最大并发请求数只能填 0 或正整数"
            else -> null
        }
        val provider = preview.copy(
            id = currentId,
            name = trimmedName,
            baseUrl = url.ifBlank { protocol.defaultBaseUrl },
            maxConcurrency = parsed ?: 0,
        )
        return provider to message
    }

    /** 一键拉取：先保存当前配置拿到 id，再按当前表单里的地址、密钥与请求头发请求 */
    fun fetchModels() {
        if (fetching) return
        val (provider, message) = buildProvider()
        if (message != null) {
            // 校验失败回配置页提示：模型页没有这些输入框
            error = message
            tab = EditTab.Config
            return
        }
        error = null
        fetchError = null
        val saved = onPersist(provider)
        currentId = saved.id
        fetching = true
        scope.launch {
            val result = AiModelCatalog.fetch(saved)
            fetching = false
            result.fold(
                onSuccess = { list ->
                    val keep = defaultModel.takeIf { id -> list.any { it.id == id } }.orEmpty()
                    models = list
                    defaultModel = keep
                    onPersistModels(saved.id, list, keep)
                },
                onFailure = { failure ->
                    fetchError = failure.message ?: "拉取失败，请稍后重试"
                },
            )
        }
    }

    // 在模型页按返回先回配置页，再按一次才退出编辑
    BackHandler(enabled = tab == EditTab.Models) { tab = EditTab.Config }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bgBase),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            RioluTopBar(
                title = if (isNew) "添加供应商" else "编辑供应商",
                onBack = onBack,
                help = AiProvidersHelp,
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .hazeSource(hazeState),
            ) {
                when (tab) {
                    EditTab.Config -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(configScroll)
                            .padding(horizontal = ScreenPadding),
                    ) {
                        Spacer(modifier = Modifier.height(4.dp))
                        SectionTitle(text = "基本信息")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            // 卡片内部是 Box，所有内容必须收在同一个 Column 里，否则各块会叠在一起
            Column {
                Column(modifier = Modifier.padding(RioluSpace.sm)) {
                    RioluTextField(
                        value = name,
                        onValueChange = { name = it; error = null },
                        placeholder = "名称",
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    RioluTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        placeholder = "API Key",
                        visualTransformation = if (keyVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailing = {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RioluShape.pill)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) { keyVisible = !keyVisible },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (keyVisible) RioluIcons.eyeOff else RioluIcons.eye,
                                    contentDescription = if (keyVisible) "隐藏 API Key" else "显示 API Key",
                                    tint = t.textSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        },
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    RioluTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it; error = null },
                        placeholder = protocol.defaultBaseUrl,
                        keyboardType = KeyboardType.Uri,
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    Text(
                        text = "实际请求地址：$endpoint",
                        style = RioluType.caption,
                        color = t.textTertiary,
                    )
                    if (protocol == AiProtocol.Gemini && !interactionsApi && !fullUrl && previewModel == null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${AiEndpoints.MODEL_PLACEHOLDER} 会替换成所选模型名",
                            style = RioluType.footnote,
                            color = t.textTertiary,
                        )
                    }
                }
                RioluDivider()
                RioluNavRow(
                    title = "自定义请求头",
                    subtitle = "完全覆盖该供应商请求的同名默认头",
                    value = if (headers.isEmpty()) "添加请求头" else "已添加 ${headers.size} 项",
                    onClick = { headersOpen = true },
                )
                RioluDivider()
                Column(modifier = Modifier.padding(RioluSpace.sm)) {
                    Text(text = "上游格式", style = RioluType.body, color = t.textPrimary)
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    RioluSegmented(
                        options = AiProtocol.entries.map { it.label },
                        selectedIndex = protocol.ordinal,
                        onSelect = { index ->
                            val next = AiProtocol.entries[index]
                            if (next != protocol) {
                                // 没改过 Base URL 时跟着协议切换默认地址，填过自定义地址则保留
                                if (baseUrl.isBlank() || baseUrl.trim() == protocol.defaultBaseUrl) {
                                    baseUrl = next.defaultBaseUrl
                                }
                                protocol = next
                                // 换协议后旧协议的模型名不再适用，清掉避免误选
                                models = emptyList()
                                defaultModel = ""
                                fetchError = null
                                error = null
                            }
                        },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        SectionTitle(text = "选项")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column {
                OptionSwitchRow(
                    title = "已启用",
                    subtitle = null,
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                )
                RioluDivider()
                Column(modifier = Modifier.padding(horizontal = RioluSpace.sm, vertical = 12.dp)) {
                    Text(text = "最大并发请求数", style = RioluType.body, color = t.textPrimary)
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    RioluTextField(
                        value = concurrency,
                        onValueChange = { input ->
                            concurrency = input.filter { it.isDigit() }.take(4)
                            error = null
                        },
                        placeholder = "0",
                        keyboardType = KeyboardType.Number,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "填写 0 表示不限制；其他正整数表示同时处理的 AI 请求上限，超出后排队等待",
                        style = RioluType.caption,
                        color = t.textTertiary,
                    )
                }
                RioluDivider()
                OptionSwitchRow(
                    title = "完整 URL",
                    subtitle = "Base URL 即完整请求地址，不自动拼接默认路径",
                    checked = fullUrl,
                    onCheckedChange = { fullUrl = it },
                )
                RioluDivider()
                when (protocol) {
                    AiProtocol.OpenAi -> OptionSwitchRow(
                        title = "Response API（新版）",
                        subtitle = "改用 /responses 接口，适合工具调用、推理与多模态；线路不支持时保持关闭",
                        checked = responseApi,
                        onCheckedChange = { responseApi = it },
                    )

                    AiProtocol.Anthropic -> OptionSwitchRow(
                        title = "Anthropic 缓存断点",
                        subtitle = "为 system、工具与消息前缀打显式缓存断点，降低重复输入成本",
                        checked = cacheBreakpoints,
                        onCheckedChange = { cacheBreakpoints = it },
                    )

                    AiProtocol.Gemini -> OptionSwitchRow(
                        title = "Interactions API（新版）",
                        subtitle = "改用 /v1beta/interactions 接口，适合多轮与工具调用；线路不支持时保持关闭",
                        checked = interactionsApi,
                        onCheckedChange = { interactionsApi = it },
                    )
                }
            }
        }

        error?.let { message ->
            Spacer(modifier = Modifier.height(RioluSpace.sm))
            RioluErrorBanner(text = message)
        }

        Spacer(modifier = Modifier.height(RioluSpace.md))
        RioluButton(
            text = "保存",
            onClick = {
                val (provider, message) = buildProvider()
                error = message
                if (message == null) onSave(provider)
            },
            modifier = Modifier.fillMaxWidth(),
            style = RioluButtonStyle.Primary,
        )
        if (!isNew) {
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            RioluButton(
                                text = "删除供应商",
                                onClick = { confirmDelete = true },
                                modifier = Modifier.fillMaxWidth(),
                                style = RioluButtonStyle.Outline,
                            )
                        }
                        Spacer(modifier = Modifier.height(reserve + 8.dp))
                    }

                    EditTab.Models -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(modelScroll)
                            .padding(horizontal = ScreenPadding),
                    ) {
                        Spacer(modifier = Modifier.height(4.dp))
                        ModelsTabContent(
                            provider = preview,
                            models = models,
                            defaultModel = defaultModel,
                            query = modelQuery,
                            onQueryChange = { modelQuery = it },
                            fetching = fetching,
                            error = fetchError,
                            onFetch = { fetchModels() },
                            onSelect = { model ->
                                defaultModel = model.id
                                if (currentId.isNotBlank()) {
                                    onPersistModels(currentId, models, model.id)
                                }
                            },
                        )
                        Spacer(modifier = Modifier.height(reserve + 8.dp))
                    }
                }
                GlassBarScrim(tokens = barTokens)
            }
        }
        GlassBarCanvas(tokens = barTokens)
        GlassBottomBar(
            items = editTabs,
            selectedIndex = tab.ordinal,
            onSelect = { tab = EditTab.entries[it] },
            hazeState = hazeState,
            modifier = Modifier.align(Alignment.BottomCenter),
            tokens = barTokens,
        )
    }

    if (headersOpen) {
        HeadersDialog(
            headers = headers,
            onChange = { headers = it },
            onDismiss = { headersOpen = false },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = t.bgSurface,
            titleContentColor = t.textPrimary,
            textContentColor = t.textSecondary,
            title = { Text(text = "删除供应商", style = RioluType.headline, color = t.textPrimary) },
            text = {
                Text(
                    text = "确定删除「${name.trim().ifBlank { "未命名供应商" }}」吗？删除后无法恢复。",
                    style = RioluType.body,
                    color = t.textSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete(currentId)
                    },
                ) {
                    Text(text = "删除", color = t.dangerColor)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(text = "取消", color = t.textSecondary)
                }
            },
        )
    }
}

/** 模型页：一键拉取按钮、拉取结果与默认模型选择 */
@Composable
private fun ModelsTabContent(
    provider: AiProvider,
    models: List<AiModel>,
    defaultModel: String,
    query: String,
    onQueryChange: (String) -> Unit,
    fetching: Boolean,
    error: String?,
    onFetch: () -> Unit,
    onSelect: (AiModel) -> Unit,
) {
    val t = LocalTokens.current
    val endpoint = AiEndpoints.modelsEndpoint(provider)
    val keyword = query.trim()
    val filtered = remember(models, keyword) {
        if (keyword.isEmpty()) {
            models
        } else {
            models.filter {
                it.id.contains(keyword, ignoreCase = true) ||
                    it.displayName.contains(keyword, ignoreCase = true)
            }
        }
    }

    RioluCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(RioluSpace.sm)) {
            Text(text = "一键拉取模型列表", style = RioluType.bodyStrong, color = t.textPrimary)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "用当前配置的地址与密钥请求：$endpoint",
                style = RioluType.caption,
                color = t.textTertiary,
            )
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            RioluButton(
                text = when {
                    fetching -> "正在拉取…"
                    models.isEmpty() -> "拉取模型列表"
                    else -> "重新拉取模型列表"
                },
                onClick = onFetch,
                enabled = !fetching,
                modifier = Modifier.fillMaxWidth(),
            )
            if (fetching) {
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RioluSpace.xs),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 1.5.dp,
                        color = t.textTertiary,
                    )
                    Text(
                        text = "正在向接口请求模型，模型较多时需要多等一会儿",
                        style = RioluType.caption,
                        color = t.textTertiary,
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "拉取前会先保存当前配置，拉回的列表与默认模型也会自动保存",
                style = RioluType.footnote,
                color = t.textTertiary,
            )
        }
    }

    error?.let { message ->
        Spacer(modifier = Modifier.height(RioluSpace.sm))
        RioluErrorBanner(text = message)
    }

    if (models.isEmpty()) {
        Spacer(modifier = Modifier.height(RioluSpace.sm))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(RioluSpace.md)) {
                Text(text = "还没有模型列表", style = RioluType.bodyStrong, color = t.textPrimary)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "点上面的按钮一键拉取这家供应商可用的模型；拉回后点一个模型设为默认，没选默认模型时也可以先只拉列表。",
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }
        }
        return
    }

    Spacer(modifier = Modifier.height(RioluSpace.md))
    SectionTitle(text = "模型列表")
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = if (defaultModel.isBlank()) {
            "共 ${models.size} 个模型 · 还没选默认模型，点下面任一模型设为默认"
        } else {
            "共 ${models.size} 个模型 · 默认模型：$defaultModel"
        },
        style = RioluType.caption,
        color = t.textTertiary,
    )
    if (models.size > 8) {
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = "搜索模型名称",
        )
    }
    Spacer(modifier = Modifier.height(RioluSpace.xs))
    RioluCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            if (filtered.isEmpty()) {
                Text(
                    text = "没有匹配的模型",
                    style = RioluType.caption,
                    color = t.textTertiary,
                    modifier = Modifier.padding(RioluSpace.md),
                )
            } else {
                filtered.forEachIndexed { index, model ->
                    if (index > 0) RioluDivider()
                    ModelRow(
                        model = model,
                        selected = model.id == defaultModel,
                        onClick = { onSelect(model) },
                    )
                }
            }
        }
    }
}

/** 模型页列表的一行：名称、可选说明，选中时右侧标「默认」 */
@Composable
private fun ModelRow(model: AiModel, selected: Boolean, onClick: () -> Unit) {
    val t = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = RioluSpace.sm, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = model.displayName.ifBlank { model.id },
                style = RioluType.body,
                color = t.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (model.displayName.isNotBlank() && model.displayName != model.id) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = model.id,
                    style = RioluType.caption,
                    color = t.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected) {
            Spacer(modifier = Modifier.width(RioluSpace.xs))
            RioluTag(text = "默认")
        }
    }
}

/** 一行开关选项：左边标题与说明，右边开关 */
@Composable
private fun OptionSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = RioluSpace.sm, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 8.dp),
        ) {
            Text(text = title, style = RioluType.body, color = t.textPrimary)
            subtitle?.let {
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = it, style = RioluType.caption, color = t.textTertiary)
            }
        }
        Spacer(modifier = Modifier.width(RioluSpace.xs))
        RioluSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 自定义请求头编辑弹窗：一条一行，名称 + 值，可增可删；空白名称在保存时丢弃 */
@Composable
private fun HeadersDialog(
    headers: List<HeaderEntry>,
    onChange: (List<HeaderEntry>) -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalTokens.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = t.bgSurface,
        titleContentColor = t.textPrimary,
        textContentColor = t.textSecondary,
        title = {
            Text(text = "自定义请求头", style = RioluType.headline, color = t.textPrimary)
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "同名请求头会完全覆盖默认头（不区分大小写），例如换用自己的 Authorization。",
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                headers.forEachIndexed { index, entry ->
                    if (index > 0) Spacer(modifier = Modifier.height(RioluSpace.xs))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.weight(1f)) {
                            RioluTextField(
                                value = entry.name,
                                onValueChange = { value ->
                                    onChange(
                                        headers.toMutableList().also {
                                            it[index] = entry.copy(name = value)
                                        },
                                    )
                                },
                                placeholder = "名称",
                            )
                        }
                        RioluIconButton(
                            icon = RioluIcons.trash,
                            contentDescription = "删除请求头",
                            tint = t.textTertiary,
                            onClick = {
                                onChange(headers.filterIndexed { i, _ -> i != index })
                            },
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    RioluTextField(
                        value = entry.value,
                        onValueChange = { value ->
                            onChange(
                                headers.toMutableList().also {
                                    it[index] = entry.copy(value = value)
                                },
                            )
                        },
                        placeholder = "值",
                    )
                }
                if (headers.isEmpty()) {
                    Text(
                        text = "还没有自定义请求头",
                        style = RioluType.caption,
                        color = t.textTertiary,
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                }
                RioluButton(
                    text = "添加请求头",
                    onClick = { onChange(headers + HeaderEntry(name = "", value = "")) },
                    modifier = Modifier.fillMaxWidth(),
                    style = RioluButtonStyle.Secondary,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "完成", color = t.textPrimary)
            }
        },
    )
}

private val AiProvidersHelp = HelpContent(
    title = "AI 供应商",
    sections = listOf(
        HelpSection(
            heading = "上游格式",
            body = "OpenAI 默认走 /chat/completions，开启 Response API 后改走 /responses；" +
                "Anthropic 固定走 /v1/messages；Gemini 默认走生成接口，开启 Interactions API 后改走 /v1beta/interactions。",
        ),
        HelpSection(
            heading = "Base URL 与完整 URL",
            body = "Base URL 填到协议约定的前缀即可，应用会按上游格式拼上默认路径：" +
                "OpenAI 到 /v1 为止、Anthropic 与 Gemini 到域名根；" +
                "中转站给的是完整地址时打开「完整 URL」，就不再拼接。",
        ),
        HelpSection(
            heading = "自定义请求头",
            body = "同名请求头（不区分大小写）会完全覆盖默认头，适合接需要额外鉴权头或改写鉴权方式的中转站。",
        ),
        HelpSection(
            heading = "模型列表",
            body = "编辑页底部切到「模型」，点一次按钮就会向接口拉取这家供应商可用的模型：" +
                "OpenAI 拉 /models、Anthropic 拉 /v1/models、Gemini 拉 /v1beta/models。" +
                "拉取用的是当前表单里的地址、密钥与请求头，所以没保存的改动也会先存下来再请求；" +
                "拉回的列表与点选的默认模型会立即保存。",
        ),
        HelpSection(
            heading = "密钥保存",
            body = "API Key 与自定义请求头用本机密钥加密保存，只存在这台设备上，不随账号同步。",
        ),
    ),
)
