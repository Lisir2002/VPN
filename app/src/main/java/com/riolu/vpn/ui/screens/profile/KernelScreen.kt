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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.riolu.vpn.BuildConfig
import com.riolu.vpn.data.Repository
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
import com.riolu.vpn.ui.theme.infoColor
import com.riolu.vpn.vpn.KernelProgress
import com.riolu.vpn.vpn.KernelStage
import com.riolu.vpn.vpn.KernelStatus
import kotlinx.coroutines.launch
import com.riolu.vpn.core.model.formatBytes
import com.riolu.vpn.core.model.formatSpeed

/**
 * 内核组件：部署状态、版本、更新与下载都在这一页，不再和账号信息混排。
 */
@Composable
internal fun KernelScreen(
    repo: Repository,
    onBack: () -> Unit,
) {
    val kernelStatus by repo.kernelStatus.collectAsState()
    val kernelProgress by repo.kernelProgress.collectAsState()
    val kernelStage by repo.kernelStage.collectAsState()
    val kernelDownloading by repo.kernelDownloading.collectAsState()
    val kernelError by repo.kernelError.collectAsState()
    val kernelInstalledTag by repo.kernelInstalledTag.collectAsState()
    val kernelChecking by repo.kernelChecking.collectAsState()
    val kernelUpdate by repo.kernelUpdate.collectAsState()
    val kernelUpdateNote by repo.kernelUpdateNote.collectAsState()
    val kernelNeedsRestart by repo.kernelNeedsRestart.collectAsState()
    val scope = rememberCoroutineScope()
    val t = LocalTokens.current

    LaunchedEffect(Unit) {
        repo.refreshKernelStatus()
    }

    ProfileSubPage(title = ProfilePage.Kernel.title, onBack = onBack) {
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = RioluSpace.md, vertical = RioluSpace.xs)) {
                RioluInfoRow(label = "部署状态", value = kernelStatusText(kernelStatus))
                RioluDivider()
                RioluInfoRow(
                    label = "当前版本",
                    value = kernelInstalledTag ?: if (kernelStatus == KernelStatus.Missing) "未安装" else "内置版本",
                )
                RioluDivider()
                RioluInfoRow(label = "应用版本", value = BuildConfig.VERSION_NAME)
                RioluDivider()
                RioluInfoRow(label = "构建时间", value = BuildConfig.BUILD_STAMP)
                kernelError?.let { message ->
                    RioluDivider()
                    RioluInfoRow(label = "安装问题", value = message, valueColor = t.dangerColor)
                }
                kernelUpdate?.let { pkg ->
                    RioluDivider()
                    RioluInfoRow(label = "发现新版本", value = pkg.tag, valueColor = t.infoColor)
                }
                kernelUpdateNote?.let { message ->
                    RioluDivider()
                    RioluInfoRow(label = "更新情况", value = message)
                }
            }
        }

        Spacer(modifier = Modifier.height(RioluSpace.sm))
        if (kernelNeedsRestart) {
            RioluButton(
                text = "立即重启以启用新内核",
                onClick = { repo.restartApp() },
                modifier = Modifier.fillMaxWidth(),
                style = RioluButtonStyle.Primary,
            )
            Spacer(modifier = Modifier.height(RioluSpace.xs))
        } else if (kernelUpdate != null) {
            RioluButton(
                text = "更新内核",
                onClick = { scope.launch { repo.updateKernel() } },
                modifier = Modifier.fillMaxWidth(),
                style = RioluButtonStyle.Primary,
            )
            Spacer(modifier = Modifier.height(RioluSpace.xs))
        } else {
            KernelActionButton(
                status = kernelStatus,
                onDownload = { scope.launch { repo.downloadKernel() } },
            )
            Spacer(modifier = Modifier.height(RioluSpace.xs))
        }
        RioluButton(
            text = if (kernelChecking) "正在检查…" else "检查更新",
            onClick = { scope.launch { repo.checkKernelUpdate() } },
            modifier = Modifier.fillMaxWidth(),
            style = RioluButtonStyle.Outline,
            enabled = !kernelChecking && !kernelDownloading,
        )

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        SectionTitle(text = "说明")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Text(
            text = "内核首次使用时从发布页下载，约 32 MB；下载会自动挑选能连通的线路，完成后校验完整性再解压。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
    }

    if (kernelDownloading) {
        DownloadDialog(
            stage = kernelStage,
            progress = kernelProgress,
            onCancel = { repo.cancelKernelDownload() },
        )
    }
}

@Composable
private fun KernelActionButton(status: KernelStatus, onDownload: () -> Unit) {
    when (status) {
        KernelStatus.Ready -> RioluButton(
            text = "重新下载内核",
            onClick = onDownload,
            modifier = Modifier.fillMaxWidth(),
            style = RioluButtonStyle.Outline,
        )
        KernelStatus.Corrupt -> RioluButton(
            text = "重新下载内核",
            onClick = onDownload,
            modifier = Modifier.fillMaxWidth(),
            style = RioluButtonStyle.Primary,
        )
        KernelStatus.Missing -> RioluButton(
            text = "下载内核",
            onClick = onDownload,
            modifier = Modifier.fillMaxWidth(),
            style = RioluButtonStyle.Primary,
        )
    }
}

internal fun kernelStatusText(status: KernelStatus): String = when (status) {
    KernelStatus.Ready -> "已部署，可使用"
    KernelStatus.Missing -> "未安装"
    KernelStatus.Corrupt -> "校验失败"
}

/**
 * 内核下载弹窗：按连接、传输、安装三个阶段展示。
 * 解压校验阶段不可取消，避免留下半个内核文件。
 */
@Composable
private fun DownloadDialog(
    stage: KernelStage,
    progress: KernelProgress?,
    onCancel: () -> Unit,
) {
    val downloading = stage == KernelStage.Downloading
    val installing = stage == KernelStage.Installing
    val t = LocalTokens.current
    val fraction = if (progress != null && progress.total > 0) {
        (progress.bytes.toFloat() / progress.total).coerceIn(0f, 1f)
    } else {
        0f
    }

    Dialog(onDismissRequest = {}) {
        RioluCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
            Column(
                modifier = Modifier.padding(RioluSpace.md),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(text = "下载内核组件", style = RioluType.headline, color = t.textPrimary)
                Spacer(modifier = Modifier.height(RioluSpace.xs))
                Text(text = stage.label, style = RioluType.body, color = t.textSecondary)
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                if (downloading) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                        color = t.textPrimary,
                        trackColor = t.bgFill,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = t.textPrimary,
                        trackColor = t.bgFill,
                    )
                }
                Spacer(modifier = Modifier.height(RioluSpace.sm))
                if (downloading && progress != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${formatBytes(progress.bytes)} / ${formatBytes(progress.total)}",
                            style = RioluType.captionLarge,
                            color = t.textPrimary,
                        )
                        Text(
                            text = formatSpeed(progress.speedBps),
                            style = RioluType.captionLarge,
                            color = t.textSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.height(RioluSpace.xs))
                    if (progress.source.isNotEmpty()) {
                        Text(
                            text = "线路：${progress.source}",
                            style = RioluType.caption,
                            color = t.textTertiary,
                        )
                    }
                }
                Text(
                    text = when {
                        installing -> "正在校验完整性，请稍候"
                        downloading -> "下载完成后会自动解压并校验"
                        else -> "内核约 32 MB，首次使用需要下载一次"
                    },
                    style = RioluType.caption,
                    color = t.textSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(RioluSpace.md))
                RioluButton(
                    text = if (installing) "正在安装" else "取消下载",
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                    style = RioluButtonStyle.Outline,
                    enabled = !installing,
                )
            }
        }
    }
}
