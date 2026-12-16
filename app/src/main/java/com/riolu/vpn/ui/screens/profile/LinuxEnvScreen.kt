package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.riolu.vpn.data.Repository
import com.riolu.vpn.linux.LinuxEnvState
import com.riolu.vpn.ui.components.HelpContent
import com.riolu.vpn.ui.components.HelpSection
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluButtonStyle
import com.riolu.vpn.ui.components.RioluNavRow
import com.riolu.vpn.ui.theme.RioluSpace
import kotlinx.coroutines.launch

/**
 * Linux 环境页。
 *
 * 环境本体不在包里，需要时从官方镜像下载并校验；
 * 装好后终端页和模型的命令执行都用它。
 */
@Composable
internal fun LinuxEnvScreen(
    repo: Repository,
    onBack: () -> Unit,
    onOpenTerminal: () -> Unit,
) {
    val state by repo.linuxEnv.state.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    ProfileSubPage(
        title = "Linux 环境",
        onBack = onBack,
        help = HelpContent(
            title = "这是什么",
            sections = listOf(
                HelpSection(
                    body = "应用可以在手机里跑一套真正的 Linux 用户态：模型可以在这里执行命令、" +
                        "读写文件，终端页也能直接操作它。环境本体从 Alpine 官方镜像下载，" +
                        "校验通过后解包使用，命令跑在独立进程身份的隔离服务里。",
                ),
            ),
        ),
    ) {
        RioluNavRow(
            title = "环境状态",
            value = when (val current = state) {
                is LinuxEnvState.Absent -> "未安装"
                is LinuxEnvState.Installing -> current.message
                is LinuxEnvState.Ready -> "已就绪"
                is LinuxEnvState.Failed -> "出错"
            },
        )
        if (message.isNotEmpty()) {
            Spacer(modifier = Modifier.height(RioluSpace.sm))
            RioluNavRow(title = "进度", value = message)
        }
        Spacer(modifier = Modifier.height(RioluSpace.md))
        RioluButton(
            text = if (busy) "正在安装…" else "下载并安装",
            onClick = {
                if (busy) return@RioluButton
                busy = true
                scope.launch {
                    repo.linuxEnv.ensureReady { percent, text ->
                        message = text + "（" + percent + "%）"
                    }
                    busy = false
                }
            },
            style = RioluButtonStyle.Primary,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(RioluSpace.md))
        RioluButton(
            text = "打开终端",
            onClick = onOpenTerminal,
            style = RioluButtonStyle.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
