package com.riolu.vpn.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.riolu.vpn.core.agent.CodeEvidencePack
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 停滞/长任务挂起决策弹窗。
 *
 * 继续会跳过已完成阶段继续运行；中止结束本次脚本；交模型改写则把证据包交回 Agent 循环。
 * 弹窗 3 分钟未操作时，宿主侧会自动按「交模型改写」接管。
 */
@Composable
internal fun SuspendTaskDialog(
    evidence: CodeEvidencePack,
    onContinue: () -> Unit,
    onAbort: () -> Unit,
    onRewrite: () -> Unit,
) {
    val t = LocalTokens.current
    Dialog(
        onDismissRequest = onRewrite,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            RioluCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
                Column(modifier = Modifier.padding(RioluSpace.md)) {
                    Text(text = "脚本运行时间较长", style = RioluType.headline, color = t.textPrimary)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = evidence.message.ifBlank { "需要决定继续、中止，还是交回模型改写脚本。" },
                        style = RioluType.caption,
                        color = t.textSecondary,
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.sm))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        EvidenceLine("原因", evidence.reason)
                        EvidenceLine("已耗时", (evidence.elapsedMs / 1000).coerceAtLeast(1).toString() + " 秒")
                        EvidenceLine("距上次进展", (evidence.lastProgressMs / 1000).coerceAtLeast(0).toString() + " 秒")
                        if (evidence.repeatedCalls > 0) {
                            EvidenceLine("重复调用", evidence.repeatedCalls.toString() + " 次")
                        }
                        if (evidence.actions.isNotEmpty()) {
                            Text("最近动作", style = RioluType.caption, color = t.textSecondary)
                            evidence.actions.take(8).forEach { action ->
                                Text(
                                    text = "· " + action.tool + " · " + action.argsSummary +
                                        (if (action.resultIsError) "（失败）" else "（成功）"),
                                    style = RioluType.caption,
                                    color = t.textPrimary,
                                )
                            }
                        }
                        if (evidence.outputTail.isNotBlank()) {
                            Text("输出尾部", style = RioluType.caption, color = t.textSecondary)
                            Text(
                                text = evidence.outputTail.take(800),
                                style = RioluType.caption,
                                color = t.textSecondary,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(RioluSpace.sm))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(RioluSpace.xs),
                    ) {
                        RioluButton(
                            text = "中止",
                            onClick = onAbort,
                            modifier = Modifier.weight(1f),
                            style = RioluButtonStyle.Outline,
                        )
                        RioluButton(
                            text = "交模型改写",
                            onClick = onRewrite,
                            modifier = Modifier.weight(1f),
                            style = RioluButtonStyle.Secondary,
                        )
                        RioluButton(
                            text = "继续",
                            onClick = onContinue,
                            modifier = Modifier.weight(1f),
                            style = RioluButtonStyle.Primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EvidenceLine(label: String, value: String) {
    val t = LocalTokens.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = label, style = RioluType.caption, color = t.textSecondary)
        Text(text = value, style = RioluType.caption, color = t.textPrimary)
    }
}
