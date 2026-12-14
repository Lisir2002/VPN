package com.riolu.vpn.ui

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.riolu.vpn.vpn.RioluVpnService
import java.util.Locale

/** 以前台服务方式拉起隧道服务，服务进来第一件事就是挂常驻通知 */
private fun Context.startVpnService(intent: Intent) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
    else startService(intent)
}

/** 启动隧道。node 为空时沿用内核当前选中的节点 */
fun Context.startVpn(node: String?) {
    val intent = Intent(this, RioluVpnService::class.java)
        .setAction(RioluVpnService.ACTION_CONNECT)
        .putExtra(RioluVpnService.EXTRA_NODE, node)
    startVpnService(intent)
}

/**
 * 已连接时切换节点：只让内核改代理组的选中项，隧道不重建，
 * 用户当前的下载、网页不会被断开。
 */
fun Context.switchVpnNode(node: String) {
    val intent = Intent(this, RioluVpnService::class.java)
        .setAction(RioluVpnService.ACTION_SWITCH)
        .putExtra(RioluVpnService.EXTRA_NODE, node)
    startVpnService(intent)
}

/** 名单变更后重建隧道：断开再用同一节点接上 */
fun Context.reconnectVpn(node: String?) {
    val intent = Intent(this, RioluVpnService::class.java)
        .setAction(RioluVpnService.ACTION_RECONNECT)
        .putExtra(RioluVpnService.EXTRA_NODE, node)
    startVpnService(intent)
}

fun Context.stopVpn() {
    val intent = Intent(this, RioluVpnService::class.java)
        .setAction(RioluVpnService.ACTION_DISCONNECT)
    startVpnService(intent)
}

/**
 * 返回一个发起连接的函数：首次连接需要系统授权，授权通过后自动接上。
 */
@Composable
fun rememberVpnConnector(): (String?) -> Unit {
    val context = LocalContext.current
    val pendingNode = remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            context.startVpn(pendingNode.value)
        }
    }
    return { node: String? ->
        pendingNode.value = node
        val authorization = VpnService.prepare(context)
        if (authorization == null) {
            context.startVpn(node)
        } else {
            launcher.launch(authorization)
        }
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble() / 1024
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return String.format(Locale.US, "%.2f %s", value, units[index])
}

fun formatSpeed(bytesPerSecond: Long): String = formatBytes(bytesPerSecond) + "/s"

/** 订阅地址只显示首尾，中间脱敏 */
fun maskSubscriptionUrl(url: String): String {
    val tokenIndex = url.indexOf("token=")
    if (tokenIndex < 0) return url
    val head = url.substring(0, tokenIndex + "token=".length)
    val token = url.substring(tokenIndex + "token=".length)
    if (token.length <= 8) return head + "••••"
    return head + token.take(4) + "••••••••" + token.takeLast(4)
}
