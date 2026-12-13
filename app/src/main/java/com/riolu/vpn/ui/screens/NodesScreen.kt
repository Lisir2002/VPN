package com.riolu.vpn.ui.screens

import com.riolu.vpn.ui.components.HideBottomBar
import com.riolu.vpn.ui.components.LocalBarReserve
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.riolu.vpn.data.NodeInfo
import com.riolu.vpn.data.Repository
import com.riolu.vpn.data.VpnStatus
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.switchVpnNode
import com.riolu.vpn.ui.theme.ColorTokens
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.vpn.RioluVpnService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 列表范围：全部、只看在线、只看收藏 */
private enum class NodeScope(val label: String) {
    All("全部"),
    Available("可用"),
    Favorite("收藏"),
}

/** 抽屉里的筛选条件，全部为多选 */
private data class NodeFilter(
    val continents: Set<String> = emptySet(),
    val countries: Set<String> = emptySet(),
    val protocols: Set<String> = emptySet(),
    val delays: Set<String> = emptySet(),
    val lines: Set<String> = emptySet(),
) {
    val isEmpty: Boolean
        get() = continents.isEmpty() && countries.isEmpty() &&
            protocols.isEmpty() && delays.isEmpty() && lines.isEmpty()
}

private val DelayBuckets = listOf("<50ms", "<100ms", "<200ms", "<300ms", ">300ms")

/** 大洲展示顺序 */
private val ContinentOrder = listOf("亚洲", "欧洲", "北美洲", "南美洲", "非洲", "大洋洲", "其他")

private fun groupTitleStyle(t: ColorTokens) = TextStyle(
    fontSize = 16.sp,
    fontWeight = FontWeight.Medium,
    color = t.textPrimary,
)

private fun hintStyle(t: ColorTokens) = TextStyle(
    fontSize = 13.sp,
    color = t.textSecondary,
)

/** 节点：全量节点的深色单列列表，带范围切换、地区胶囊、搜索与筛选抽屉 */
@Composable
fun NodesScreen(
    repo: Repository,
    onOpenNode: (String) -> Unit,
) {
    val t = LocalTokens.current
    val nodes by repo.nodes.collectAsState()
    val delays by repo.delays.collectAsState()
    val timeouts by repo.timeouts.collectAsState()
    val measuring by repo.measuringNames.collectAsState()
    val favorites by repo.favorites.collectAsState()
    val selected by repo.selected.collectAsState()
    val testing by repo.testing.collectAsState()
    val lastError by repo.lastError.collectAsState()
    val status by RioluVpnService.statusFlow.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    // 切换请求发出去后先亮一下，状态流回来时自动收起
    var switchingNode by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(status) {
        val node = (status as? VpnStatus.Connected)?.node
        if (node != null && switchingNode != null && node == switchingNode) {
            switchingNode = null
        }
    }

    var nodeScope by rememberSaveable { mutableStateOf(NodeScope.All) }
    var query by rememberSaveable { mutableStateOf("") }
    var quickContinent by rememberSaveable { mutableStateOf<String?>(null) }
    var applied by remember { mutableStateOf(NodeFilter()) }
    var draft by remember { mutableStateOf(NodeFilter()) }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var subscriptionOpen by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current

    val scoped = remember(nodes, favorites, nodeScope, query, quickContinent) {
        val keyword = query.trim()
        nodes.filter { node ->
            val scopeOk = when (nodeScope) {
                NodeScope.All -> true
                NodeScope.Available -> node.online
                NodeScope.Favorite -> node.name in favorites
            }
            val queryOk = keyword.isEmpty() ||
                node.name.contains(keyword, ignoreCase = true) ||
                node.country.contains(keyword, ignoreCase = true) ||
                node.protocolLabel.contains(keyword, ignoreCase = true)
            val continentOk = quickContinent == null || node.continent == quickContinent
            scopeOk && queryOk && continentOk
        }
    }
    val visible = remember(scoped, applied, delays) {
        scoped.filter { matchesFilter(it, applied, delays) }
    }

    BackHandler(enabled = searchOpen) {
        searchOpen = false
        query = ""
        keyboard?.hide()
    }

    // 筛选与订阅弹层盖住整页时，底栏让位
    HideBottomBar(sheetOpen || subscriptionOpen)

    val continentCounts = remember(nodes) { nodes.groupingBy { it.continent }.eachCount() }
    val capsules = remember(continentCounts) {
        ContinentOrder.filter { continentCounts[it] != null }
    }
    val countryContinent = remember(nodes) { nodes.associate { it.country to it.continent } }
    val countries = remember(countryContinent) {
        ContinentOrder.flatMap { continent ->
            countryContinent.filterValues { it == continent }.keys
        }
    }
    val protocols = remember(nodes) { nodes.map { it.protocolLabel }.distinct().sorted() }
    val lines = remember(nodes) { nodes.mapNotNull { it.lineLabel }.distinct() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bgBase),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            NodesHeader(
                total = nodes.size,
                testing = testing,
                filterActive = !applied.isEmpty,
                searchActive = searchOpen || query.isNotBlank(),
                onTest = { scope.launch { repo.measureAll() } },
                onSearch = { searchOpen = !searchOpen },
                onOpenFilter = {
                    draft = applied
                    sheetOpen = true
                },
            )

            // 搜索条只在点开时占位，收起后列表直接贴回顶栏
            AnimatedVisibility(
                visible = searchOpen,
                enter = expandVertically(expandFrom = Alignment.Top, animationSpec = tween(220)) +
                    fadeIn(animationSpec = tween(180)),
                exit = shrinkVertically(shrinkTowards = Alignment.Top, animationSpec = tween(200)) +
                    fadeOut(animationSpec = tween(140)),
            ) {
                NodesSearchField(
                    value = query,
                    onValueChange = { query = it },
                    autoFocus = searchOpen,
                    onClose = {
                        searchOpen = false
                        query = ""
                        keyboard?.hide()
                    },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }


            SubscriptionStrip(
                repo = repo,
                onOpen = { subscriptionOpen = true },
            )

            Spacer(modifier = Modifier.height(10.dp))

            ScopeTabs(
                current = nodeScope,
                onSelect = { nodeScope = it },
                modifier = Modifier.padding(horizontal = 20.dp),
            )

            Spacer(modifier = Modifier.height(12.dp))

            ContinentCapsules(
                capsules = capsules,
                counts = continentCounts,
                total = nodes.size,
                current = quickContinent,
                onSelect = { quickContinent = it },
            )

            Spacer(modifier = Modifier.height(8.dp))

            if (visible.isEmpty()) {
                NodesEmptyState(
                    title = if (nodes.isEmpty()) "还没有节点" else "没有匹配的节点",
                    description = lastError
                        ?: if (nodes.isEmpty()) "先刷新首页读取订阅" else "换个筛选条件或关键词试试",
                    modifier = Modifier.weight(1f),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        bottom = 16.dp + LocalBarReserve.current,
                    ),
                ) {
                    items(visible, key = { it.id }) { node ->
                        NodeCard(
                            node = node,
                            delay = delays[node.name],
                            active = node.name == selected,
                            favorite = node.name in favorites,
                            timedOut = timeouts[node.name] == true,
                            measuring = node.name in measuring,
                            switching = switchingNode == node.name,
                            onOpen = {
                                val live = (status as? VpnStatus.Connected)?.node
                                if (live != null && live != node.name) {
                                    repo.markSelected(node.name)
                                    switchingNode = node.name
                                    context.switchVpnNode(node.name)
                                    repo.postNotice("正在切换到 ${node.displayName}")
                                } else {
                                    onOpenNode(node.name)
                                }
                            },
                            onLongPress = { onOpenNode(node.name) },
                            onFavorite = { repo.toggleFavorite(node.name) },
                            onMeasure = { scope.launch { repo.measure(node.name) } },
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = sheetOpen,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(t.overlay)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { sheetOpen = false },
                    ),
            )
        }

        AnimatedVisibility(
            visible = sheetOpen,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            NodeFilterSheet(
                draft = draft,
                onDraftChange = { draft = it },
                continents = capsules,
                countries = countries,
                countryContinent = countryContinent,
                protocols = protocols,
                lines = lines,
                resultCount = scoped.count { matchesFilter(it, draft, delays) },
                onReset = { draft = NodeFilter() },
                onApply = {
                    applied = draft
                    sheetOpen = false
                },
                onDismiss = { sheetOpen = false },
            )
        }

        if (subscriptionOpen) {
            NodeSubscriptionSheet(repo = repo, onDismiss = { subscriptionOpen = false })
        }
    }
}

@Composable
private fun NodesHeader(
    total: Int,
    testing: Boolean,
    filterActive: Boolean,
    searchActive: Boolean,
    onTest: () -> Unit,
    onSearch: () -> Unit,
    onOpenFilter: () -> Unit,
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = RioluIcons.globe,
            contentDescription = null,
            tint = t.textSecondary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = "全球节点",
            style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = t.textPrimary),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = "$total", style = hintStyle(t))
        Spacer(modifier = Modifier.weight(1f))
        if (testing) {
            Text(text = "测速中", style = hintStyle(t))
            Spacer(modifier = Modifier.width(4.dp))
        }
        HeaderIconButton(
            icon = RioluIcons.search,
            description = "搜索节点",
            tint = if (searchActive) t.textPrimary else t.textSecondary,
            onClick = onSearch,
        )
        HeaderIconButton(
            icon = RioluIcons.speed,
            description = "测速全部",
            tint = t.textSecondary,
            onClick = onTest,
        )
        HeaderIconButton(
            icon = RioluIcons.filter,
            description = "筛选节点",
            tint = if (filterActive) t.textPrimary else t.textSecondary,
            onClick = onOpenFilter,
        )
    }
}

@Composable
private fun HeaderIconButton(
    icon: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun NodesSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    autoFocus: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            // 展开动画先跑一段，再抢焦点，键盘弹起不会打断过渡
            delay(160)
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(t.bgSurface)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = RioluIcons.search,
            contentDescription = null,
            tint = t.textSecondary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(text = "搜索国家、城市或节点关键词…", style = hintStyle(t))
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 15.sp, color = t.textPrimary),
                cursorBrush = SolidColor(t.textPrimary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                imageVector = RioluIcons.close,
                contentDescription = "清空搜索",
                tint = t.textSecondary,
                modifier = Modifier
                    .size(18.dp)
                    .clickable { onValueChange("") },
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = "取消",
            style = hintStyle(t),
            modifier = Modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClose,
                )
                .padding(start = 4.dp, end = 2.dp, top = 10.dp, bottom = 10.dp),
        )
    }
}

@Composable
private fun ScopeTabs(
    current: NodeScope,
    onSelect: (NodeScope) -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(t.bgSurface)
            .padding(3.dp),
    ) {
        NodeScope.entries.forEach { item ->
            val active = item == current
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (active) t.textPrimary else Color.Transparent)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onSelect(item) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = item.label,
                    style = TextStyle(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (active) t.textInverse else t.textSecondary,
                    ),
                )
            }
        }
    }
}

@Composable
private fun ContinentCapsules(
    capsules: List<String>,
    counts: Map<String, Int>,
    total: Int,
    current: String?,
    onSelect: (String?) -> Unit,
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DarkChip(
            text = "全部 ($total)",
            selected = current == null,
            onClick = { onSelect(null) },
        )
        capsules.forEach { continent ->
            DarkChip(
                text = "$continent (${counts[continent] ?: 0})",
                selected = current == continent,
                onClick = { onSelect(if (current == continent) null else continent) },
            )
        }
    }
}

/** 胶囊：选中冷白填充深字，半选只描一圈冷白 */
@Composable
private fun DarkChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    partial: Boolean = false,
) {
    val t = LocalTokens.current
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .height(36.dp)
            .clip(shape)
            .background(if (selected) t.textPrimary else t.bgFill)
            .then(if (partial) Modifier.border(1.dp, t.textPrimary, shape) else Modifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = if (selected) t.textInverse else t.textPrimary,
            ),
        )
    }
}

@Composable
private fun NodesEmptyState(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
) {
    val t = LocalTokens.current
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, color = t.textPrimary),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = description, style = hintStyle(t))
    }
}

/** 筛选抽屉：地区、协议、延迟分档、线路类型，底部固定重置与查看结果 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NodeFilterSheet(
    draft: NodeFilter,
    onDraftChange: (NodeFilter) -> Unit,
    continents: List<String>,
    countries: List<String>,
    countryContinent: Map<String, String>,
    protocols: List<String>,
    lines: List<String>,
    resultCount: Int,
    onReset: () -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
) {
    val t = LocalTokens.current
    fun countriesOf(continent: String) = countries.filter { countryContinent[it] == continent }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight * 0.82f)
                .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .background(t.bgRaised),
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp)
                    .align(Alignment.CenterHorizontally)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(t.border),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "筛选节点",
                    style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = t.textPrimary),
                )
                Spacer(modifier = Modifier.weight(1f))
                HeaderIconButton(
                    icon = RioluIcons.close,
                    description = "关闭筛选",
                    tint = t.textSecondary,
                    onClick = onDismiss,
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                FilterGroupTitle(title = "地区", hint = "选择大洲 / 国家")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    continents.forEach { continent ->
                        val full = continent in draft.continents
                        val partial = !full && countriesOf(continent).any { it in draft.countries }
                        DarkChip(
                            text = continent,
                            selected = full,
                            partial = partial,
                            onClick = {
                                onDraftChange(
                                    if (full) {
                                        draft.copy(
                                            continents = draft.continents - continent,
                                            countries = draft.countries - countriesOf(continent).toSet(),
                                        )
                                    } else {
                                        draft.copy(continents = draft.continents + continent)
                                    },
                                )
                            },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    countries.forEach { country ->
                        val continent = countryContinent[country] ?: "其他"
                        val checked = continent in draft.continents || country in draft.countries
                        DarkChip(
                            text = country,
                            selected = checked,
                            onClick = {
                                onDraftChange(
                                    if (continent in draft.continents) {
                                        draft.copy(
                                            continents = draft.continents - continent,
                                            countries = draft.countries + (countriesOf(continent).toSet() - country),
                                        )
                                    } else {
                                        val next = if (country in draft.countries) {
                                            draft.countries - country
                                        } else {
                                            draft.countries + country
                                        }
                                        draft.copy(countries = next)
                                    },
                                )
                            },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))
                FilterGroupTitle(title = "协议", hint = "多选")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    protocols.forEach { protocol ->
                        DarkChip(
                            text = protocol,
                            selected = protocol in draft.protocols,
                            onClick = {
                                onDraftChange(
                                    draft.copy(
                                        protocols = if (protocol in draft.protocols) {
                                            draft.protocols - protocol
                                        } else {
                                            draft.protocols + protocol
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(22.dp))
                FilterGroupTitle(title = "延迟分档", hint = "多选")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DelayBuckets.forEach { bucket ->
                        DarkChip(
                            text = bucket,
                            selected = bucket in draft.delays,
                            onClick = {
                                onDraftChange(
                                    draft.copy(
                                        delays = if (bucket in draft.delays) {
                                            draft.delays - bucket
                                        } else {
                                            draft.delays + bucket
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }

                if (lines.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(22.dp))
                    FilterGroupTitle(title = "线路类型", hint = "多选")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        lines.forEach { line ->
                            DarkChip(
                                text = line,
                                selected = line in draft.lines,
                                onClick = {
                                    onDraftChange(
                                        draft.copy(
                                            lines = if (line in draft.lines) {
                                                draft.lines - line
                                            } else {
                                                draft.lines + line
                                            },
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "重置",
                    style = TextStyle(fontSize = 16.sp, color = t.textSecondary),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onReset() }
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                )
                Spacer(modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .height(52.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(t.textPrimary)
                        .clickable { onApply() }
                        .padding(horizontal = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "查看 $resultCount 个节点",
                        style = TextStyle(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = t.textInverse,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterGroupTitle(title: String, hint: String) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier.padding(bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = title, style = groupTitleStyle(t))
        Spacer(modifier = Modifier.width(10.dp))
        Text(text = hint, style = hintStyle(t))
    }
}

/** 节点是否落在筛选条件内 */
private fun matchesFilter(node: NodeInfo, filter: NodeFilter, delays: Map<String, Int>): Boolean {
    if (filter.continents.isNotEmpty() || filter.countries.isNotEmpty()) {
        val regionOk = node.continent in filter.continents || node.country in filter.countries
        if (!regionOk) return false
    }
    if (filter.protocols.isNotEmpty() && node.protocolLabel !in filter.protocols) return false
    if (filter.lines.isNotEmpty() && node.lineLabel !in filter.lines) return false
    if (filter.delays.isNotEmpty()) {
        val delay = delays[node.name] ?: return false
        if (filter.delays.none { bucketMatches(it, delay) }) return false
    }
    return true
}

private fun bucketMatches(bucket: String, delay: Int): Boolean = when (bucket) {
    "<50ms" -> delay < 50
    "<100ms" -> delay < 100
    "<200ms" -> delay < 200
    "<300ms" -> delay < 300
    else -> delay >= 300
}
