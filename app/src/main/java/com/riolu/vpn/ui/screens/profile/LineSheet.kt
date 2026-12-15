package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.riolu.vpn.data.Repository
import com.riolu.vpn.net.LineProbe
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpIconButton
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluDivider
import com.riolu.vpn.ui.components.RioluTag
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.successColor

/**
 * 线路弹层：打开时逐条探测，列出每条通道的延迟与是否可用，
 * 当前使用的单独标记，点其它行即可切换。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LineSheet(repo: Repository, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState()
    // T-Profile：4 处 collectAsState 聚合为单一 ProfileUiState，交互与视觉零变化
    val vm: ProfileViewModel = viewModel(factory = ProfileViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    val probes = state.lineProbes
    val lineName = state.lineName
    val busy = state.busy
    val t = LocalTokens.current
    var probing by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        probing = true
        vm.refreshLineProbes(onDone = { probing = false })
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = t.bgRaised,
        shape = RioluShape.sheet,
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = RioluSpace.xs),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(40.dp)
                        .height(4.dp)
                        .clip(RioluShape.pill)
                        .background(t.border),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RioluSpace.md)
                .padding(bottom = RioluSpace.lg),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "线路",
                    style = RioluType.headline,
                    color = t.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (probing) "正在探测…" else "当前 · $lineName",
                    style = RioluType.captionLarge,
                    color = t.textSecondary,
                )
                HelpIconButton(content = LineHelp)
            }

            Spacer(modifier = Modifier.height(RioluSpace.xs))
            RioluCard(modifier = Modifier.fillMaxWidth()) {
                Column {
                    probes.forEachIndexed { index, probe ->
                        LineRow(
                            probe = probe,
                            switching = busy,
                            onClick = {
                                if (!probe.active) {
                                    vm.switchLine(probe.base)
                                }
                            },
                        )
                        if (index != probes.lastIndex) RioluDivider()
                    }
                    if (probes.isEmpty()) {
                        Text(
                            text = "正在探测线路…",
                            style = RioluType.body,
                            color = t.textSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(RioluSpace.md),
                        )
                    }
                }
            }

        }
    }
}

private val LineHelp = HelpContent(
    title = "线路",
    sections = listOf(
        HelpSection(
            heading = "自动切换",
            body = "门户有多条独立通道，应用会自动挑能连通的线路；全部故障时才需要手动干预。",
        ),
        HelpSection(
            heading = "手动切换",
            body = "切换线路等于换一个站点入口，本机需要重新过访问校验并重建登录，切换时请保持网络通畅。",
        ),
    ),
)

@Composable
private fun LineRow(probe: LineProbe, switching: Boolean, onClick: () -> Unit) {
    val t = LocalTokens.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = !probe.active && !switching,
                onClick = onClick,
            )
            .padding(horizontal = RioluSpace.md, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (probe.reachable) t.successColor else t.textTertiary),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = probe.name, style = RioluType.body, color = t.textPrimary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = probe.base.removePrefix("https://"),
                style = RioluType.caption,
                color = t.textTertiary,
            )
        }
        if (probe.active) {
            RioluTag(text = "使用中")
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = when {
                switching && probe.active -> "切换中"
                probe.latencyMs != null -> "${probe.latencyMs} ms"
                else -> "不可达"
            },
            style = RioluType.captionLarge,
            color = if (probe.reachable) t.textSecondary else t.textTertiary,
        )
    }
}
