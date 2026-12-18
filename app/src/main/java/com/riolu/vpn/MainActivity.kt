package com.riolu.vpn

import android.content.Intent
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.lifecycleScope
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.ui.AppRoot
import com.riolu.vpn.ui.theme.RioluTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 内容铺到状态栏与导航栏之下，由各页顶栏、底栏自己让出空间，
        // 这样顶栏位置只有一个决定处，不会有的页多让一层、有的压到状态栏
        enableEdgeToEdge()
        val repository = (application as RioluApp).container.repository
        handleIncomingShare(intent, repository)
        setContent {
            RioluTheme {
                LaunchedEffect(Unit) { repository.bootstrap() }
                AppRoot(repo = repository)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShare(intent, (application as RioluApp).container.repository)
    }

    /** 接收系统分享进来的文件，复制进当前会话私有收件箱；不直接落工作区 */
    private fun handleIncomingShare(intent: Intent?, repository: com.riolu.vpn.data.Repository) {
        val uri = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
            else -> null
        } ?: return
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) { queryDisplayName(uri) }
            val record = repository.attachInboundAttachment(uri, name)
            if (record == null) {
                RioluLogger.w("MainActivity", "附件接收失败：无法打开分享文件 $uri")
            } else {
                RioluLogger.i(
                    "MainActivity",
                    "附件已进入会话 ${record.conversationId} 收件箱：${record.originalName}（${record.mainType}）",
                )
            }
        }
    }

    private fun queryDisplayName(uri: android.net.Uri): String {
        return runCatching {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        }.getOrNull() ?: "分享文件"
    }
}
