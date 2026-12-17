package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import com.riolu.vpn.data.AgentPromptStore
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluCard
import com.riolu.vpn.ui.components.SectionTitle
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.successColor
import kotlinx.coroutines.delay

/**
 * Agent 指令设置：编辑追加到系统提示词末尾的用户自定义指令。
 *
 * 指令只补充个人偏好与工作习惯，不覆盖内置安全边界；
 * 容器里的 /root/.riolu/AGENTS.md 也可以写工作区级规则，同样会注入动态上下文。
 */
@Composable
internal fun AgentPromptScreen(repo: Repository, onBack: () -> Unit) {
    val t = LocalTokens.current
    val stored by repo.agentCustomInstructions.collectAsState()
    var text by rememberSaveable { mutableStateOf(stored) }
    var saved by remember { mutableStateOf(false) }

    LaunchedEffect(saved) {
        if (saved) {
            delay(2000L)
            saved = false
        }
    }

    ProfileSubPage(title = "Agent 指令", onBack = onBack, help = AgentPromptHelp) {
        SectionTitle(text = "自定义指令")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Text(
            text = "这些内容会作为动态上下文附加在内置系统提示词后面，适用于回答语言、代码风格、常用约定等个人偏好。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
        Spacer(modifier = Modifier.height(RioluSpace.sm))
        RioluCard(modifier = Modifier.fillMaxWidth()) {
            BasicTextField(
                value = text,
                onValueChange = {
                    text = it.take(AgentPromptStore.MAX_CHARS)
                    saved = false
                },
                textStyle = RioluType.body.copy(color = t.textPrimary),
                cursorBrush = SolidColor(t.textPrimary),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp)
                    .padding(RioluSpace.sm),
                decorationBox = { inner ->
                    Box(modifier = Modifier.fillMaxWidth()) {
                        if (text.isEmpty()) {
                            Text(
                                text = "例如：回答尽量简洁；代码注释用中文；默认使用深色配色。",
                                style = RioluType.body,
                                color = t.textTertiary,
                            )
                        }
                        inner()
                    }
                },
            )
        }
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text.length.toString() + " / " + AgentPromptStore.MAX_CHARS,
                style = RioluType.caption,
                color = t.textTertiary,
                modifier = Modifier.weight(1f),
            )
            RioluButton(
                text = "保存指令",
                onClick = {
                    repo.setAgentCustomInstructions(text)
                    saved = true
                },
            )
        }
        if (saved) {
            Spacer(modifier = Modifier.height(RioluSpace.xs))
            Text(
                text = "已保存，下一条消息开始生效",
                style = RioluType.caption,
                color = t.successColor,
            )
        }

        Spacer(modifier = Modifier.height(RioluSpace.lg))
        SectionTitle(text = "工作区规则")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Text(
            text = "在容器里创建 /root/.riolu/AGENTS.md 可以写当前工作区的项目约定，例如目录结构、构建命令、不要修改的文件。内容会在每次对话开始时读取并放在动态上下文中；单次最多读取 3000 字。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
        Spacer(modifier = Modifier.height(RioluSpace.md))
        SectionTitle(text = "内置提示词结构")
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Text(
            text = "固定基底按身份定位、目标与完成标准、编排与工具策略、上下文与记忆规则、安全护栏、升级兜底、回复契约组织；动态上下文包含用户自定义指令、工作区规则、当前任务清单、相关长期记忆、扩展模块和运行信息。后续新增技能、子代理或外部工具时，会通过扩展区块或独立贡献者接入。",
            style = RioluType.footnote,
            color = t.textTertiary,
        )
    }
}

private val AgentPromptHelp = HelpContent(
    title = "Agent 指令",
    sections = listOf(
        HelpSection(
            heading = "自定义指令",
            body = "填写你希望模型长期遵守的偏好，例如回答风格、语言、常用技术栈或工作习惯。保存后会附加在内置规则后面，不能覆盖安全边界。",
        ),
        HelpSection(
            heading = "工作区规则",
            body = "容器里的 /root/.riolu/AGENTS.md 用于记录具体项目的约定，和用户自定义指令分开放，便于在不同项目间切换。",
        ),
        HelpSection(
            heading = "提示词结构",
            body = "内置提示词分为固定基底和动态上下文，稳定内容在前、易变内容在后，便于模型服务复用前缀缓存；任务清单、相关记忆和运行信息每轮按实际状态生成。",
        ),
    ),
)