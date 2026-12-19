package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.riolu.vpn.data.Repository
import com.riolu.vpn.linux.LinuxEnvPhase
import com.riolu.vpn.linux.LinuxEnvState
import com.riolu.vpn.linux.LinuxModuleSpec
import com.riolu.vpn.linux.LinuxModuleState
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.ui.theme.warningColor

/**
 * Linux 环境页。
 *
 * 环境包内置 PostgreSQL 与 pgvector，下载校验后在本机初始化记忆库；
 * 页面展示环境版本、安装阶段、记忆库状态与可滚动的错误详情，
 * 长日志不会撑破卡片，升级时会明确提示保留记忆数据。
 */
@Composable
internal fun LinuxEnvScreen(
    repo: Repository,
    onBack: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    val state by repo.linuxEnv.state.collectAsState()
    val t = LocalTokens.current
    val manifest = remember { repo.linuxEnv.manifest() }
    val version = manifest?.rootfsVersion ?: repo.linuxEnv.rootfsVersion()
    val alpine = manifest?.alpineVersion?.takeIf { it.isNotBlank() } ?: "3.25.1"
    val postgres = manifest?.postgresVersion?.takeIf { it.isNotBlank() } ?: "19.0"
    val pgvector = manifest?.pgvectorVersion?.takeIf { it.isNotBlank() } ?: "0.8.7"
    val size = remember { repo.linuxEnv.rootfsSizeBytes() }
    val upgradePending = repo.linuxEnv.upgradePending()
    val provisioned by repo.linuxEnv.provisioned.collectAsState()
    val moduleStates by repo.linuxEnv.moduleStates.collectAsState()
    val moduleSpecs = remember { repo.linuxEnv.moduleSpecs() }
    val installedModules = moduleSpecs.count { moduleStates[it.id] is LinuxModuleState.Installed }
    val envInstalled = repo.linuxEnv.isReady()

    LaunchedEffect(Unit) {
        repo.linuxEnv.refreshState()
        repo.linuxEnv.refreshModules()
        // 环境已解包但记忆库还没完成时自动补跑初始化，界面不会再停留在待初始化快照
        if (repo.linuxEnv.isReady() && !repo.linuxEnv.isProvisioned()) {
            repo.linuxEnv.ensureProvisionedAsync()
        }
    }

    // 环境从安装中变为就绪时重新核对可选组件，避免组件区停留在旧状态
    val envReady = state is LinuxEnvState.Ready
    LaunchedEffect(envReady) {
        if (envReady) repo.linuxEnv.refreshModules()
    }

    ProfileSubPage(
        title = "Linux 环境",
        onBack = onBack,
        help = LinuxEnvHelp,
    ) {
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = RioluSpace.md, vertical = RioluSpace.xs)) {
                EnvInfoRow(
                    label = "当前状态",
                    value = envStateLabel(state, upgradePending),
                    valueColor = when (state) {
                        is LinuxEnvState.Ready -> t.successColor
                        is LinuxEnvState.Failed -> t.dangerColor
                        is LinuxEnvState.Paused -> t.warningColor
                        else -> t.textPrimary
                    },
                )
                RioluDivider()
                EnvInfoRow(label = "系统版本", value = "Alpine $alpine")
                RioluDivider()
                EnvInfoRow(label = "环境包版本", value = version)
                RioluDivider()
                EnvInfoRow(label = "内置组件", value = "PostgreSQL $postgres · pgvector $pgvector")
                RioluDivider()
                EnvInfoRow(
                    label = "可选组件",
                    value = if (moduleSpecs.isEmpty()) "无" else "已安装 " + installedModules + " / " + moduleSpecs.size,
                )
                RioluDivider()
                EnvInfoRow(
                    label = "下载体积",
                    value = if (size > 0L) formatBytes(size) else "以实际为准",
                )
                when (val current = state) {
                    is LinuxEnvState.Installing -> {
                        RioluDivider()
                        InstallingDetail(current)
                    }

                    is LinuxEnvState.Paused -> {
                        RioluDivider()
                        PausedDetail(current)
                    }

                    is LinuxEnvState.Failed -> {
                        RioluDivider()
                        FailedDetail(current.message)
                    }

                    else -> Unit
                }
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.sm))

        when (state) {
            is LinuxEnvState.Installing -> {
                RioluButton(
                    text = "取消安装",
                    onClick = { repo.linuxEnv.cancelInstall() },
                    style = RioluButtonStyle.Outline,
                    modifier = Modifier.fillMaxWidth(),
                )
                ActionHint("已下载的部分会保留，下次点「继续安装」接着下。")
            }

            is LinuxEnvState.Paused -> {
                RioluButton(
                    text = if (upgradePending) "继续升级环境" else "继续安装",
                    onClick = { repo.linuxEnv.install() },
                    style = RioluButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                ActionHint(
                    if (upgradePending) {
                        "从断点接着下载新环境包，解包前会备份并校验原有记忆数据。"
                    } else {
                        "从断点接着下载，校验通过后自动解包并初始化内置记忆库。"
                    },
                )
            }

            is LinuxEnvState.Failed -> {
                RioluButton(
                    text = "重试",
                    onClick = { repo.linuxEnv.install() },
                    style = RioluButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                ActionHint(
                    if (upgradePending) {
                        "重试升级并保留记忆数据；如果数据已回滚，原环境仍保持可用。"
                    } else {
                        "会重新检查环境与内置数据库；已下载的部分会保留，失败时自动换下一个下载源。"
                    },
                )
            }

            is LinuxEnvState.Ready -> {
                RioluButton(
                    text = "打开终端",
                    onClick = onOpenTerminal,
                    style = RioluButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                ActionHint("环境已就绪：终端页可直接使用，模型也能在这里执行命令并读写三级记忆。")
            }

            is LinuxEnvState.Absent -> {
                RioluButton(
                    text = if (upgradePending) "升级 Linux 环境" else "下载并安装",
                    onClick = { repo.linuxEnv.install() },
                    style = RioluButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                ActionHint(
                    if (upgradePending) {
                        "检测到旧环境：将下载内置 PostgreSQL 的新环境包，升级前会备份并校验记忆数据，失败自动回滚。"
                    } else if (size > 0L) {
                        "首次安装需要下载约 " + formatBytes(size) + " 的环境包，已内置 PostgreSQL 与 pgvector，无需再联网装包；下载中断会保留进度。"
                    } else {
                        "首次安装需要下载环境包，已内置 PostgreSQL 与 pgvector，无需再联网装包；下载中断会保留进度。"
                    },
                )
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.sm))

        MemoryStatusCard(
            state = state,
            provisioned = provisioned,
            upgradePending = upgradePending,
        )

        if (moduleSpecs.isNotEmpty()) {
            Spacer(modifier = Modifier.height(RioluSpace.sm))
            OptionalModulesSection(
                specs = moduleSpecs,
                states = moduleStates,
                envInstalled = envInstalled,
                onInstall = { repo.linuxEnv.installModule(it) },
                onCancel = { repo.linuxEnv.cancelModule(it) },
                onRemove = { repo.linuxEnv.removeModule(it) },
            )
        }
    }
}

/** 可选组件区：按需安装与卸载，实时展示每个组件的下载进度、暂停与失败原因 */
@Composable
private fun OptionalModulesSection(
    specs: List<LinuxModuleSpec>,
    states: Map<String, LinuxModuleState>,
    envInstalled: Boolean,
    onInstall: (String) -> Unit,
    onCancel: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    val t = LocalTokens.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "可选组件",
            style = RioluType.captionLarge,
            color = t.textSecondary,
            modifier = Modifier.padding(start = 4.dp, bottom = RioluSpace.xs),
        )
        Text(
            text = "按需安装，独立于 Linux 环境与记忆库；组件可单独卸载，升级环境不会丢失已安装组件。",
            style = RioluType.caption,
            color = t.textTertiary,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = RioluSpace.xs),
        )
        specs.forEach { spec ->
            val moduleState = states[spec.id] ?: LinuxModuleState.NotInstalled
            RioluCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = RioluSpace.md, vertical = RioluSpace.sm)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = spec.displayName,
                            style = RioluType.bodyStrong,
                            color = t.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(RioluSpace.xs))
                        Text(
                            text = moduleStateLabel(moduleState),
                            style = RioluType.captionLarge,
                            color = moduleStateColor(moduleState),
                        )
                    }
                    if (spec.description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = spec.description,
                            style = RioluType.caption,
                            color = t.textSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "版本 " + spec.version + " · 体积 " +
                            (if (spec.sizeBytes > 0L) formatBytes(spec.sizeBytes) else "以实际发布为准"),
                        style = RioluType.caption,
                        color = t.textTertiary,
                    )
                    when (moduleState) {
                        is LinuxModuleState.Installing -> {
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            ModuleInstallingDetail(moduleState)
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            RioluButton(
                                text = "取消安装",
                                onClick = { onCancel(spec.id) },
                                style = RioluButtonStyle.Outline,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            ActionHint("已下载的部分会保留，下次点「继续安装」接着下。")
                        }

                        is LinuxModuleState.Paused -> {
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            ModulePausedDetail(moduleState)
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            RioluButton(
                                text = "继续安装",
                                onClick = { onInstall(spec.id) },
                                style = RioluButtonStyle.Secondary,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            ActionHint("从断点继续下载，校验通过后解包并启用组件。")
                        }

                        is LinuxModuleState.Failed -> {
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            FailedDetail(moduleState.message)
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            RioluButton(
                                text = "重试",
                                onClick = { onInstall(spec.id) },
                                style = RioluButtonStyle.Secondary,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        is LinuxModuleState.Installed -> {
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            Text(
                                text = "已安装到 Linux 环境，可供附件工具与模型调用；卸载只删除本组件目录，不影响环境与记忆数据。",
                                style = RioluType.caption,
                                color = t.textTertiary,
                            )
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            RioluButton(
                                text = "卸载组件",
                                onClick = { onRemove(spec.id) },
                                style = RioluButtonStyle.Outline,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        is LinuxModuleState.Unavailable -> {
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            Text(
                                text = moduleState.reason,
                                style = RioluType.caption,
                                color = t.warningColor,
                            )
                        }

                        LinuxModuleState.NotInstalled -> {
                            Spacer(modifier = Modifier.height(RioluSpace.xs))
                            if (!envInstalled) {
                                Text(
                                    text = "需先安装并准备好 Linux 环境，再下载该组件。",
                                    style = RioluType.caption,
                                    color = t.warningColor,
                                )
                            } else {
                                RioluButton(
                                    text = "下载并安装",
                                    onClick = { onInstall(spec.id) },
                                    style = RioluButtonStyle.Secondary,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(RioluSpace.xs))
        }
    }
}

@Composable
private fun moduleStateColor(state: LinuxModuleState): Color {
    val t = LocalTokens.current
    return when (state) {
        is LinuxModuleState.Installed -> t.successColor
        is LinuxModuleState.Failed -> t.dangerColor
        is LinuxModuleState.Paused -> t.warningColor
        is LinuxModuleState.Unavailable -> t.warningColor
        is LinuxModuleState.Installing -> t.textPrimary
        LinuxModuleState.NotInstalled -> t.textSecondary
    }
}

private fun moduleStateLabel(state: LinuxModuleState): String = when (state) {
    is LinuxModuleState.Installing -> state.phase.label + " " + state.progress + "%"
    is LinuxModuleState.Paused -> "已暂停（" + state.progress + "%）"
    is LinuxModuleState.Installed -> "已安装"
    is LinuxModuleState.Failed -> "安装失败"
    is LinuxModuleState.Unavailable -> "产物待发布"
    LinuxModuleState.NotInstalled -> "未安装"
}

/** 组件安装中的细节：阶段、进度条、已下载体积、速度与换源提示 */
@Composable
private fun ModuleInstallingDetail(state: LinuxModuleState.Installing) {
    val t = LocalTokens.current
    val fraction = (state.progress / 100f).coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RioluShape.pill),
        color = t.textPrimary,
        trackColor = t.divider,
    )
    Spacer(modifier = Modifier.height(RioluSpace.xs))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = state.phase.label + " " + state.progress + "%",
            style = RioluType.captionLarge,
            color = t.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (state.total > 0L && state.phase != LinuxEnvPhase.Connecting) {
            Spacer(modifier = Modifier.width(RioluSpace.xs))
            Text(
                text = formatBytes(state.downloaded) + " / " + formatBytes(state.total),
                style = RioluType.captionLarge,
                color = t.textSecondary,
                maxLines = 1,
            )
        }
    }
    Spacer(modifier = Modifier.height(4.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = buildString {
                append(state.message)
                if (state.source.isNotEmpty() && state.phase == LinuxEnvPhase.Downloading) {
                    append("（")
                    append(state.source)
                    append("）")
                }
            },
            style = RioluType.caption,
            color = t.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (state.phase == LinuxEnvPhase.Downloading && state.speedBps > 0L) {
            Spacer(modifier = Modifier.width(RioluSpace.xs))
            Text(
                text = formatSpeed(state.speedBps),
                style = RioluType.caption,
                color = t.textTertiary,
                maxLines = 1,
            )
        }
    }
    if (state.attemptMax > 1 && state.attempt > 1) {
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "已切换到第 " + state.attempt + " 个下载源（共 " + state.attemptMax + " 个）",
            style = RioluType.caption,
            color = t.textTertiary,
        )
    }
}

@Composable
private fun ModulePausedDetail(state: LinuxModuleState.Paused) {
    val t = LocalTokens.current
    val fraction = (state.progress / 100f).coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RioluShape.pill),
        color = t.textSecondary,
        trackColor = t.divider,
    )
    Spacer(modifier = Modifier.height(RioluSpace.xs))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "已暂停",
            style = RioluType.captionLarge,
            color = t.textSecondary,
        )
        Text(
            text = if (state.total > 0L) {
                formatBytes(state.downloaded) + " / " + formatBytes(state.total)
            } else {
                formatBytes(state.downloaded)
            },
            style = RioluType.captionLarge,
            color = t.textSecondary,
        )
    }
}

/** 记忆库状态卡片：展示初始化状态、组件与数据保护说明 */
@Composable
private fun MemoryStatusCard(
    state: LinuxEnvState,
    provisioned: Boolean,
    upgradePending: Boolean,
) {
    val t = LocalTokens.current
    val (statusText, statusColor) = when {
        state is LinuxEnvState.Failed && state.message.contains("记忆库") -> "初始化失败" to t.dangerColor
        state is LinuxEnvState.Failed -> "等待重试" to t.dangerColor
        state is LinuxEnvState.Installing && state.phase == LinuxEnvPhase.Provisioning -> "正在初始化" to t.warningColor
        state is LinuxEnvState.Installing -> "等待环境解包" to t.textSecondary
        state is LinuxEnvState.Paused -> "等待继续安装" to t.textSecondary
        state is LinuxEnvState.Absent -> if (upgradePending) "等待升级环境" to t.warningColor else "尚未安装环境" to t.textSecondary
        provisioned -> "已就绪" to t.successColor
        else -> "待初始化" to t.warningColor
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "记忆库",
            style = RioluType.captionLarge,
            color = t.textSecondary,
            modifier = Modifier.padding(start = 4.dp, bottom = RioluSpace.xs),
        )
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = RioluSpace.md, vertical = RioluSpace.xs)) {
                EnvInfoRow(label = "状态", value = statusText, valueColor = statusColor)
                RioluDivider()
                EnvInfoRow(label = "运行位置", value = "内置在 Linux 环境中，本机运行")
                RioluDivider()
                EnvInfoRow(label = "记忆分级", value = "对话 / 工作区 / 全局，全局写入需确认")
                RioluDivider()
                EnvInfoRow(label = "数据保护", value = "升级环境时自动备份并校验 PGDATA")
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Text(
                    text = "记忆数据保存在容器的 /var/lib/riolu/pgdata。环境升级只替换系统文件，" +
                        "旧数据会先备份到新目录并逐文件核对，迁移失败自动回滚。",
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }
        }
    }
}

/** 两行式信息行：值较长时自动换行，不挤压左侧标签 */
@Composable
private fun EnvInfoRow(
    label: String,
    value: String,
    valueColor: Color = LocalTokens.current.textPrimary,
) {
    val t = LocalTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = RioluSpace.sm),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = RioluType.body,
            color = t.textSecondary,
            maxLines = 1,
            modifier = Modifier.width(92.dp),
        )
        Spacer(modifier = Modifier.width(RioluSpace.sm))
        Text(
            text = value,
            style = RioluType.body,
            color = valueColor,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ActionHint(text: String) {
    val t = LocalTokens.current
    Spacer(modifier = Modifier.height(RioluSpace.xs))
    Text(
        text = text,
        style = RioluType.caption,
        color = t.textTertiary,
    )
}

/** 安装中的细节：阶段、进度条、已下载体积与速度 */
@Composable
private fun InstallingDetail(state: LinuxEnvState.Installing) {
    val t = LocalTokens.current
    val fraction = (state.progress / 100f).coerceIn(0f, 1f)
    val barModifier = Modifier
        .fillMaxWidth()
        .height(6.dp)
        .clip(RioluShape.pill)
    if (state.phase == LinuxEnvPhase.Provisioning) {
        LinearProgressIndicator(
            modifier = barModifier,
            color = t.textPrimary,
            trackColor = t.divider,
        )
    } else {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = barModifier,
            color = t.textPrimary,
            trackColor = t.divider,
        )
    }
    Spacer(modifier = Modifier.height(RioluSpace.xs))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = state.phase.label + " " + state.progress + "%",
            style = RioluType.captionLarge,
            color = t.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (state.total > 0L && state.phase != LinuxEnvPhase.Connecting && state.phase != LinuxEnvPhase.Provisioning) {
            Spacer(modifier = Modifier.width(RioluSpace.xs))
            Text(
                text = formatBytes(state.downloaded) + " / " + formatBytes(state.total),
                style = RioluType.captionLarge,
                color = t.textSecondary,
                maxLines = 1,
            )
        }
    }
    Spacer(modifier = Modifier.height(4.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = buildString {
                append(state.message)
                if (state.source.isNotEmpty() && state.phase == LinuxEnvPhase.Downloading) {
                    append("（")
                    append(state.source)
                    append("）")
                }
            },
            style = RioluType.caption,
            color = t.textSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (state.phase == LinuxEnvPhase.Downloading && state.speedBps > 0L) {
            Spacer(modifier = Modifier.width(RioluSpace.xs))
            Text(
                text = formatSpeed(state.speedBps),
                style = RioluType.caption,
                color = t.textTertiary,
                maxLines = 1,
            )
        }
    }
    if (state.attemptMax > 1 && state.attempt > 1) {
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "已切换到第 " + state.attempt + " 个下载源（共 " + state.attemptMax + " 个）",
            style = RioluType.caption,
            color = t.textTertiary,
        )
    }
    Spacer(modifier = Modifier.height(RioluSpace.xs))
}

/** 已暂停：保留已下载部分，提示从断点继续 */
@Composable
private fun PausedDetail(state: LinuxEnvState.Paused) {
    val t = LocalTokens.current
    val fraction = (state.progress / 100f).coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RioluShape.pill),
        color = t.textSecondary,
        trackColor = t.divider,
    )
    Spacer(modifier = Modifier.height(RioluSpace.xs))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "已暂停",
            style = RioluType.captionLarge,
            color = t.textSecondary,
        )
        Text(
            text = if (state.total > 0L) {
                formatBytes(state.downloaded) + " / " + formatBytes(state.total)
            } else {
                formatBytes(state.downloaded)
            },
            style = RioluType.captionLarge,
            color = t.textSecondary,
        )
    }
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = "已下载的内容会留在本机，继续安装时从断点接着下。",
        style = RioluType.caption,
        color = t.textTertiary,
    )
    Spacer(modifier = Modifier.height(RioluSpace.xs))
}

/** 失败原因：弱色底与边框，长文本限定高度并可滚动、可选中复制 */
@Composable
private fun FailedDetail(message: String) {
    val t = LocalTokens.current
    val detail = message.ifBlank { "安装失败，请重试或查看运行日志" }
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RioluShape.image)
            .background(t.status.dangerFill)
            .border(1.dp, t.status.danger.copy(alpha = 0.35f), RioluShape.image)
            .padding(RioluSpace.sm),
    ) {
        Text(
            text = "错误详情",
            style = RioluType.captionLarge,
            color = t.dangerColor,
        )
        Spacer(modifier = Modifier.height(4.dp))
        SelectionContainer {
            Text(
                text = detail,
                style = RioluType.caption,
                color = t.dangerColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(scroll),
            )
        }
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Text(
            text = "内容可上下滑动并长按复制；完整日志可在「运行日志」中搜索 LinuxEnv。",
            style = RioluType.caption,
            color = t.textTertiary,
        )
    }
    Spacer(modifier = Modifier.height(RioluSpace.xs))
}

/** 把环境状态折成一句中文 */
private fun envStateLabel(state: LinuxEnvState, upgradePending: Boolean): String = when (state) {
    is LinuxEnvState.Absent -> if (upgradePending) "可升级" else "未安装"
    is LinuxEnvState.Paused -> (if (upgradePending) "升级已暂停（" else "已暂停（") + state.progress + "%）"
    is LinuxEnvState.Installing -> state.phase.label + " " + state.progress + "%"
    is LinuxEnvState.Ready -> "已就绪"
    is LinuxEnvState.Failed -> if (upgradePending) "升级失败" else "安装失败"
}

private val LinuxEnvHelp = HelpContent(
    title = "Linux 环境",
    sections = listOf(
        HelpSection(
            heading = "这是什么",
            body = "应用在手机里跑一套真正的 Linux 用户态：模型可以在这里执行命令、" +
                "读写文件，终端页也能直接操作它。环境本体是 Alpine 系统包，已内置 " +
                "PostgreSQL 19、pgvector 与 curl；校验通过后在手机本地初始化记忆库，不再联网安装数据库组件。",
        ),
        HelpSection(
            heading = "安装与升级",
            body = "环境包下载时自动选择能连上的镜像并显示体积与速度；中途取消或断网会保留已下载的部分，" +
                "下次继续时从断点接着下；校验不通过会自动换源重下，解包先写到暂存目录，成功后才替换旧环境。" +
                "升级前会把旧环境的 PGDATA 与记忆数据备份到新目录并逐文件校验，迁移失败自动回滚，不破坏已有记忆。",
        ),
        HelpSection(
            heading = "可选组件",
            body = "OCR 文字识别等组件不随环境包强制安装，在页面里按需选择下载安装；每个组件有独立目录、版本与校验值，" +
                "状态实时显示下载进度、暂停、失败原因与已安装状态，可单独卸载；卸载或升级环境都不会影响记忆库数据。",
        ),
        HelpSection(
            heading = "记忆库与隔离",
            body = "记忆按对话、工作区、全局三级隔离，全局写入需要确认；记忆数据保存在容器的 /var/lib/riolu/pgdata。" +
                "命令跑在独立的私有进程中，通过 proot 限制在 Linux 环境与工作目录内，并叠加系统调用过滤；" +
                "模型发起的命令只会在该进程里执行，服务不可用时直接拒绝；终端页在设备不支持时可退回兼容模式，顶栏会如实标出当前模式。",
        ),
    ),
)