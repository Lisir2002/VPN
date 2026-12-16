package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riolu.vpn.data.Repository
import com.riolu.vpn.linux.LinuxEnvPhase
import com.riolu.vpn.linux.LinuxEnvState
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluInfoRow
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.successColor

/**
 * Linux 环境页。
 *
 * 环境本体不在包里，需要时从 Alpine 镜像下载并校验；
 * 下载显示阶段、百分比、已下载体积与速度，支持取消与断点续传；
 * 装好后终端页和模型的命令执行都用它。
 */
@Composable
internal fun LinuxEnvScreen(
    repo: Repository,
    onBack: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    val state by repo.linuxEnv.state.collectAsState()
    val t = LocalTokens.current
    val version = remember { repo.linuxEnv.rootfsVersion() }
    val size = remember { repo.linuxEnv.rootfsSizeBytes() }

    LaunchedEffect(Unit) {
        repo.linuxEnv.refreshState()
    }

    ProfileSubPage(
        title = "Linux 环境",
        onBack = onBack,
        help = LinuxEnvHelp,
    ) {
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = RioluSpace.md, vertical = RioluSpace.xs)) {
                RioluInfoRow(
                    label = "当前状态",
                    value = envStateLabel(state),
                    valueColor = when (state) {
                        is LinuxEnvState.Ready -> t.successColor
                        is LinuxEnvState.Failed -> t.dangerColor
                        else -> t.textPrimary
                    },
                )
                RioluDivider()
                RioluInfoRow(label = "系统版本", value = "Alpine " + version)
                RioluDivider()
                RioluInfoRow(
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
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Text(
                    text = "已下载的部分会保留，下次点「继续安装」接着下。",
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }

            is LinuxEnvState.Paused -> {
                RioluButton(
                    text = "继续安装",
                    onClick = { repo.linuxEnv.install() },
                    style = RioluButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Text(
                    text = "从断点接着下载，校验通过后自动解包。",
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }

            is LinuxEnvState.Failed -> {
                RioluButton(
                    text = "重试",
                    onClick = { repo.linuxEnv.install() },
                    style = RioluButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Text(
                    text = "已下载的部分会保留，失败时自动换下一个下载源。",
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }

            is LinuxEnvState.Ready -> {
                RioluButton(
                    text = "打开终端",
                    onClick = onOpenTerminal,
                    style = RioluButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Text(
                    text = "环境已就绪：终端页可直接使用，模型也能在这里执行命令。",
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }

            is LinuxEnvState.Absent -> {
                RioluButton(
                    text = "下载并安装",
                    onClick = { repo.linuxEnv.install() },
                    style = RioluButtonStyle.Primary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Text(
                    text = if (size > 0L) {
                        "首次安装需要下载约 " + formatBytes(size) + " 的系统包，自动选择可用镜像；下载中断会保留进度。"
                    } else {
                        "首次安装需要下载系统包，自动选择可用镜像；下载中断会保留进度。"
                    },
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }
        }
    }
}

/** 安装中的细节：阶段、进度条、已下载体积与速度 */
@Composable
private fun InstallingDetail(state: LinuxEnvState.Installing) {
    val t = LocalTokens.current
    val fraction = (state.progress / 100f).coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = { fraction },
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp),
        color = t.textPrimary,
        trackColor = t.divider,
    )
    Spacer(modifier = Modifier.height(RioluSpace.xs))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = state.phase.label + " " + state.progress + "%",
            style = RioluType.captionLarge,
            color = t.textPrimary,
        )
        if (state.total > 0L && state.phase != LinuxEnvPhase.Connecting) {
            Text(
                text = formatBytes(state.downloaded) + " / " + formatBytes(state.total),
                style = RioluType.captionLarge,
                color = t.textSecondary,
            )
        }
    }
    Spacer(modifier = Modifier.height(4.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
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
            modifier = Modifier.weight(1f),
        )
        if (state.phase == LinuxEnvPhase.Downloading && state.speedBps > 0L) {
            Text(
                text = formatSpeed(state.speedBps),
                style = RioluType.caption,
                color = t.textTertiary,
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
            .height(4.dp),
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

/** 失败原因 */
@Composable
private fun FailedDetail(message: String) {
    val t = LocalTokens.current
    Text(
        text = message,
        style = RioluType.captionLarge,
        color = t.dangerColor,
    )
    Spacer(modifier = Modifier.height(RioluSpace.xs))
}

/** 把环境状态折成一句中文 */
private fun envStateLabel(state: LinuxEnvState): String = when (state) {
    is LinuxEnvState.Absent -> "未安装"
    is LinuxEnvState.Paused -> "已暂停（" + state.progress + "%）"
    is LinuxEnvState.Installing -> state.phase.label + " " + state.progress + "%"
    is LinuxEnvState.Ready -> "已就绪"
    is LinuxEnvState.Failed -> "安装失败"
}

private val LinuxEnvHelp = HelpContent(
    title = "Linux 环境",
    sections = listOf(
        HelpSection(
            heading = "这是什么",
            body = "应用可以在手机里跑一套真正的 Linux 用户态：模型可以在这里执行命令、" +
                "读写文件，终端页也能直接操作它。环境本体是 Alpine 的系统包，从官方镜像下载，" +
                "校验通过后解包使用。",
        ),
        HelpSection(
            heading = "安装与恢复",
            body = "系统包约 3.6 MB，下载时自动选择能连上的镜像并显示体积与速度；" +
                "中途取消或断网会保留已下载的部分，下次继续安装时从断点接着下；" +
                "校验不通过会自动换源重下，解包先写到暂存目录，成功后才替换旧环境。",
        ),
        HelpSection(
            heading = "隔离与权限",
            body = "命令跑在独立的私有进程中，通过 proot 限制在 Linux 环境与工作目录内，并叠加系统调用过滤；" +
                "模型发起的命令只会在该进程里执行，服务不可用时直接拒绝；终端页在设备不支持时可退回兼容模式，顶栏会如实标出当前模式。",
        ),
    ),
)
