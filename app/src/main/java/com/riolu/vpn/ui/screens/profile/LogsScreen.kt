package com.riolu.vpn.ui.screens.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.system.AppPermissions
import com.riolu.vpn.ui.components.LocalBarReserve
import com.riolu.vpn.ui.components.RioluIconButton
import com.riolu.vpn.ui.icons.RioluIcons
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType
import com.riolu.vpn.ui.theme.dangerColor
import com.riolu.vpn.ui.theme.warningColor

/**
 * 运行日志：整页里一屏可滚的行列表，级别着色，右上角可刷新与复制。
 */
@Composable
internal fun LogsScreen(onBack: () -> Unit) {
    val t = LocalTokens.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var snapshot by remember { mutableStateOf(RioluLogger.tailLines(LOG_PAGE_LIMIT)) }
    val path = RioluLogger.currentStore()?.currentDir()?.absolutePath ?: "应用专属目录"
    val publicDir = !AppPermissions.needsAllFilesAccess()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RioluSpace.sm, vertical = RioluSpace.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RioluIconButton(
                icon = RioluIcons.back,
                contentDescription = "返回",
                onClick = onBack,
            )
            Text(
                text = ProfilePage.Logs.title,
                style = RioluType.title,
                color = t.textPrimary,
                modifier = Modifier.weight(1f).padding(start = RioluSpace.xs),
            )
            RioluIconButton(
                icon = RioluIcons.refresh,
                contentDescription = "刷新",
                onClick = { snapshot = RioluLogger.tailLines(LOG_PAGE_LIMIT) },
            )
            RioluIconButton(
                icon = RioluIcons.copy,
                contentDescription = "复制全部",
                onClick = { clipboard.setText(AnnotatedString(snapshot.joinToString("\n"))) },
            )
        }

        Column(modifier = Modifier.padding(horizontal = RioluSpace.sm)) {
            Text(
                text = if (publicDir) "存储已授权，日志可在文件管理器的 RioluVPN/logs 下找到" else "存储未授权，日志保存在应用专属目录",
                style = RioluType.caption,
                color = t.textSecondary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "$path · 最近 ${snapshot.size} 条",
                style = RioluType.caption,
                color = t.textTertiary,
            )
        }

        Spacer(modifier = Modifier.height(RioluSpace.xs))
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = RioluSpace.sm,
                end = RioluSpace.sm,
                bottom = LocalBarReserve.current + RioluSpace.lg,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (snapshot.isEmpty()) {
                item(key = "empty") {
                    Text(text = "暂无日志", style = RioluType.body, color = t.textSecondary)
                }
            } else {
                val lines = snapshot.reversed()
                itemsIndexed(lines, key = { index, _ -> index }) { _, line ->
                    Text(text = line, style = RioluType.caption, color = levelColor(line))
                }
            }
        }
    }
}

private const val LOG_PAGE_LIMIT = 800

/** 从落盘行里解析级别着色；异常栈等续行按次要信息处理 */
@Composable
private fun levelColor(line: String): androidx.compose.ui.graphics.Color {
    val t = LocalTokens.current
    val level = LINE_LEVEL.find(line)?.groupValues?.get(1)
    return when (level) {
        "FATAL", "ERROR" -> t.dangerColor
        "WARN" -> t.warningColor
        "INFO" -> t.textPrimary
        else -> t.textTertiary
    }
}

private val LINE_LEVEL = Regex("""^\S+\s+(DEBUG|INFO|WARN|ERROR|FATAL)\s""")
