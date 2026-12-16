package com.riolu.vpn.ui.screens.profile

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.mutableStateOf
import com.riolu.vpn.ui.vm.ProfileViewModel
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.riolu.vpn.BuildConfig
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluInfoRow
import com.riolu.vpn.ui.components.RioluTag
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.progressColor
import com.riolu.vpn.ui.theme.successColor
import com.riolu.vpn.vpn.AppRelease
import com.riolu.vpn.core.model.formatBytes
import com.riolu.vpn.core.model.formatSpeed

/**
 * 软件更新：当前版本、可用新版本、更新日志、下载与安装。
 *
 * 进来先按需检查一次，有新版就把版本号、发布时间、说明与下载放在最上面；
 * 没有新版只留一句结论，不铺开空白区块。
 */
@Composable
internal fun UpdateScreen(repo: Repository, onBack: () -> Unit) {
    val t = LocalTokens.current
    // T-Profile：9 处 collectAsState 聚合为单一 ProfileUiState，交互与视觉零变化
    val vm: ProfileViewModel = viewModel(factory = ProfileViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    val releases = state.appReleases
    val update = state.appUpdate
    val checking = state.appChecking
    val checkNote = state.appCheckNote
    val downloading = state.appDownloading
    val paused = state.appDownloadPaused
    val progress = state.appDownloadProgress
    val downloadError = state.appDownloadError
    val apkPath = state.appApkPath
    val context = LocalContext.current

    // 还没查过就先查一次；已有结果时不打扰
    LaunchedEffect(Unit) {
        if (releases.isEmpty() && !checking) vm.checkAppUpdate(quiet = true)
    }

    ProfileSubPage(title = ProfilePage.Update.title, onBack = onBack, help = UpdateHelp) {
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = RioluSpace.md, vertical = RioluSpace.xs)) {
                RioluInfoRow(label = "当前版本", value = BuildConfig.VERSION_NAME)
                RioluDivider()
                RioluInfoRow(label = "构建时间", value = BuildConfig.BUILD_STAMP)
                RioluDivider()
                RioluInfoRow(
                    label = "发布通道",
                    value = if (BuildConfig.VERSION_NAME.contains("-rc")) "测试版" else "正式版",
                )
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.sm))
        if (update != null) {
            NewVersionCard(
                release = update!!,
                downloading = downloading,
                paused = paused,
                progressText = progress?.let {
                    if (paused) {
                        "已暂停 · ${formatBytes(it.bytes)} / ${formatBytes(it.total)}"
                    } else {
                        "${formatBytes(it.bytes)} / ${formatBytes(it.total)} · ${formatSpeed(it.speedBps)}"
                    }
                },
                progressFraction = progress?.let { p ->
                    if (p.total > 0) (p.bytes.toFloat() / p.total).coerceIn(0f, 1f) else 0f
                },
                source = progress?.source,
                downloaded = apkPath != null,
                error = downloadError,
                onDownload = { vm.downloadAppUpdate() },
                onPause = { vm.pauseAppDownload() },
                onResume = { vm.resumeAppDownload() },
                onCancel = { vm.cancelAppDownload() },
                onInstall = {
                    val allowed = context.packageManager.canRequestPackageInstalls()
                    if (!allowed) {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:${context.packageName}"),
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                        vm.postNotice("请在系统设置里允许「安装未知应用」")
                    } else {
                        vm.installAppUpdate()
                    }
                },
            )
        } else {
            IdleCard(
                checking = checking,
                note = checkNote,
                hasResult = releases.isNotEmpty(),
                onCheck = { vm.checkAppUpdate() },
            )
        }

        Spacer(modifier = Modifier.height(RioluSpace.sm))
        RioluButton(
            text = if (checking) "正在检查…" else "检查更新",
            onClick = { vm.checkAppUpdate() },
            modifier = Modifier.fillMaxWidth(),
            style = RioluButtonStyle.Outline,
            enabled = !checking && !downloading,
        )

        if (releases.isNotEmpty()) {
            Spacer(modifier = Modifier.height(RioluSpace.lg))
            SectionTitle(text = "更新日志")
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            ReleaseLog(release = update ?: releases.first(), folded = false)

            val history = releases.filter { it.tag != (update ?: releases.first()).tag }
            if (history.isNotEmpty()) {
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                history.forEach { release ->
                    ReleaseLog(release = release, folded = true)
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                }
            }
        }

    }
}

/** 有新版：版本号、发布时间、大小、说明与下载进度 */
@Composable
private fun NewVersionCard(
    release: AppRelease,
    downloading: Boolean,
    paused: Boolean,
    progressText: String?,
    progressFraction: Float?,
    source: String?,
    downloaded: Boolean,
    error: String?,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onInstall: () -> Unit,
) {
    val t = LocalTokens.current
    RioluCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
        Column(modifier = Modifier.padding(RioluSpace.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RioluTag(text = if (release.prerelease) "测试版" else "正式版")
                Spacer(modifier = Modifier.width(RioluSpace.xs))
                Text(
                    text = "发现新版本",
                    style = RioluType.captionLarge,
                    color = t.successColor,
                    modifier = Modifier.weight(1f),
                )
                Text(text = release.dateText, style = RioluType.caption, color = t.textTertiary)
            }
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            Text(
                text = release.version,
                style = RioluType.display,
                color = t.textPrimary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = buildString {
                    append(release.name)
                    if (release.apkSize > 0) append(" · ${formatBytes(release.apkSize)}")
                },
                style = RioluType.captionLarge,
                color = t.textSecondary,
            )

            if (release.notes.isNotEmpty()) {
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    release.notes.take(3).forEach { line ->
                        Text(text = line, style = RioluType.captionLarge, color = t.textSecondary)
                    }
                }
            }

            Spacer(modifier = Modifier.height(RioluSpace.md))
            when {
                downloading -> {
                    LinearProgressIndicator(
                        progress = { progressFraction ?: 0f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                        color = t.textPrimary,
                        trackColor = t.divider,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = progressText ?: if (paused) "已暂停" else "正在连接下载线路",
                            style = RioluType.caption,
                            color = t.textSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = source.orEmpty(),
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                    }
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    RioluButton(
                        text = if (paused) "继续下载" else "暂停下载",
                        onClick = if (paused) onResume else onPause,
                        modifier = Modifier.fillMaxWidth(),
                        style = RioluButtonStyle.Primary,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    RioluButton(
                        text = "取消下载",
                        onClick = onCancel,
                        modifier = Modifier.fillMaxWidth(),
                        style = RioluButtonStyle.Outline,
                    )
                }
                downloaded -> {
                    Text(
                        text = "安装包已下载并校验通过",
                        style = RioluType.captionLarge,
                        color = t.successColor,
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    RioluButton(
                        text = "安装",
                        onClick = onInstall,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                else -> {
                    if (error != null) {
                        Text(
                            text = error,
                            style = RioluType.captionLarge,
                            color = t.dangerColor,
                        )
                        Spacer(modifier = Modifier.height(RioluSpace.xs))
                    }
                    RioluButton(
                        text = if (error != null) "重新下载" else "下载更新",
                        onClick = onDownload,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** 没有新版或还没查：一句结论，不占大块版面 */
@Composable
private fun IdleCard(
    checking: Boolean,
    note: String?,
    hasResult: Boolean,
    onCheck: () -> Unit,
) {
    val t = LocalTokens.current
    RioluCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = !checking,
                    onClick = onCheck,
                )
                .padding(RioluSpace.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (checking) RioluIcons.refresh else RioluIcons.check,
                contentDescription = null,
                tint = if (checking) t.progressColor else t.successColor,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(RioluSpace.xs))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        checking -> "正在检查新版本"
                        note != null -> note
                        hasResult -> "已是最新版本"
                        else -> "还没检查过"
                    },
                    style = RioluType.body,
                    color = t.textPrimary,
                )
                Text(
                    text = if (checking) "连接发布页…" else "点这里立即检查一次",
                    style = RioluType.caption,
                    color = t.textTertiary,
                )
            }
        }
    }
}

/** 一个版本的更新日志；历史版本默认折叠，点一下展开 */
@Composable
private fun ReleaseLog(release: AppRelease, folded: Boolean) {
    val t = LocalTokens.current
    var expanded by remember(release.tag) { mutableStateOf(!folded) }
    val lines = release.notes

    RioluCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = folded,
                    onClick = { expanded = !expanded },
                )
                .padding(horizontal = RioluSpace.md, vertical = RioluSpace.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = release.version,
                    style = RioluType.bodyStrong,
                    color = t.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                if (release.prerelease) {
                    RioluTag(text = "测试版")
                    Spacer(modifier = Modifier.width(RioluSpace.xs))
                }
                Text(text = release.dateText, style = RioluType.caption, color = t.textTertiary)
                if (folded) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = if (expanded) RioluIcons.chevronDown else RioluIcons.chevronRight,
                        contentDescription = null,
                        tint = t.textTertiary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(6.dp))
                if (lines.isEmpty()) {
                    Text(
                        text = "这个版本没有写说明",
                        style = RioluType.caption,
                        color = t.textTertiary,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        lines.forEach { line ->
                            Text(text = line, style = RioluType.captionLarge, color = t.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

private val UpdateHelp = HelpContent(
    title = "软件更新",
    sections = listOf(
        HelpSection(
            heading = "下载",
            body = "更新包从仓库发布页下载，会自动挑最快的线路并分块并行取回，断线后换线路接着下；下好没装的话下次进来还能直接安装，装完会自动清理安装包；下载中可以先暂停，准备好了再接着下。",
        ),
        HelpSection(
            heading = "覆盖安装",
            body = "安装包与当前版本使用同一签名，可以直接覆盖安装，账号、节点收藏与主题设置都会保留。",
        ),
        HelpSection(
            heading = "签名不一致",
            body = "系统提示「签名不一致」时，说明手机上装的是别的来源的包，需要先卸载再装。",
        ),
    ),
)
