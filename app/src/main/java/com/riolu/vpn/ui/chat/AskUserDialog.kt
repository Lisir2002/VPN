package com.riolu.vpn.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.riolu.vpn.core.agent.AskOption
import com.riolu.vpn.core.agent.AskQuestion
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.RioluTextField
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluShape
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/**
 * 模型向用户提问的弹窗。
 *
 * 一次最多展示 4 个问题；单选点一个选项即可，多选可点多个，所有问题都可以填写自定义回答。
 * 自定义回答非空时优先使用自定义内容，否则使用已选选项。全部问题都有答案后才能提交。
 */
@Composable
internal fun AskUserDialog(
    questions: List<AskQuestion>,
    onSubmit: (Map<Int, String>) -> Unit,
    onCancel: () -> Unit,
) {
    val t = LocalTokens.current
    val selected = remember(questions) { mutableStateMapOf<Int, Set<String>>() }
    val custom = remember(questions) { mutableStateMapOf<Int, String>() }
    val canSubmit = questions.indices.all { index ->
        custom[index]?.trim().orEmpty().isNotEmpty() || selected[index].orEmpty().isNotEmpty()
    }

    fun submit() {
        if (!canSubmit) return
        val answers = mutableMapOf<Int, String>()
        questions.forEachIndexed { index, _ ->
            val text = custom[index]?.trim().orEmpty()
            answers[index] = if (text.isNotEmpty()) {
                text
            } else {
                selected[index].orEmpty().joinToString("、")
            }
        }
        onSubmit(answers)
    }

    Dialog(
        onDismissRequest = onCancel,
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
                    Text(text = "需要你的选择", style = RioluType.headline, color = t.textPrimary)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "回答后我会继续处理；取消则不提供答案。",
                        style = RioluType.caption,
                        color = t.textSecondary,
                    )
                    Spacer(modifier = Modifier.height(RioluSpace.sm))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        questions.forEachIndexed { index, question ->
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = question.header,
                                        style = RioluType.caption,
                                        color = t.textSecondary,
                                    )
                                    if (question.multiSelect) {
                                        Text(
                                            text = "可多选",
                                            style = RioluType.caption,
                                            color = t.textTertiary,
                                        )
                                    }
                                }
                                Text(
                                    text = question.question,
                                    style = RioluType.body,
                                    color = t.textPrimary,
                                )
                                question.options.forEach { option ->
                                    val chosen = selected[index]?.contains(option.label) == true
                                    OptionRow(
                                        option = option,
                                        chosen = chosen,
                                        multiSelect = question.multiSelect,
                                        onClick = {
                                            val current = selected[index].orEmpty()
                                            selected[index] = if (question.multiSelect) {
                                                if (chosen) current - option.label else current + option.label
                                            } else {
                                                if (chosen) emptySet() else setOf(option.label)
                                            }
                                        },
                                    )
                                }
                                RioluTextField(
                                    value = custom[index].orEmpty(),
                                    onValueChange = { custom[index] = it.take(400) },
                                    placeholder = if (question.options.isEmpty()) {
                                        "请输入你的回答"
                                    } else {
                                        "其他回答（可选，填写后替代上面的选项）"
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(RioluSpace.sm))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(RioluSpace.xs),
                    ) {
                        RioluButton(
                            text = "取消",
                            onClick = onCancel,
                            modifier = Modifier.weight(1f),
                            style = RioluButtonStyle.Outline,
                        )
                        RioluButton(
                            text = "提交回答",
                            onClick = { submit() },
                            modifier = Modifier.weight(1f),
                            style = RioluButtonStyle.Primary,
                            enabled = canSubmit,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionRow(
    option: AskOption,
    chosen: Boolean,
    multiSelect: Boolean,
    onClick: () -> Unit,
) {
    val t = LocalTokens.current
    val shape = RioluShape.image
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (chosen) t.bgFill else t.bgSurface)
            .border(
                width = if (chosen) 1.5.dp else 1.dp,
                color = if (chosen) t.textPrimary else t.border,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(if (multiSelect) shape else RioluShape.pill)
                    .background(if (chosen) t.textPrimary else Color.Transparent)
                    .border(
                        width = 1.5.dp,
                        color = if (chosen) t.textPrimary else t.borderStrong,
                        shape = if (multiSelect) shape else RioluShape.pill,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (chosen) {
                    Icon(
                        imageVector = RioluIcons.check,
                        contentDescription = null,
                        tint = t.textInverse,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = option.label, style = RioluType.body, color = t.textPrimary)
            if (option.description.isNotBlank()) {
                Text(
                    text = option.description,
                    style = RioluType.caption,
                    color = t.textSecondary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}