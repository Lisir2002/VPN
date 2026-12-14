package com.riolu.vpn

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import com.riolu.vpn.ui.AppRoot
import com.riolu.vpn.ui.theme.RioluTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 内容铺到状态栏与导航栏之下，由各页顶栏、底栏自己让出空间，
        // 这样顶栏位置只有一个决定处，不会有的页多让一层、有的页压到状态栏
        enableEdgeToEdge()
        val repository = (application as RioluApp).container.repository
        setContent {
            RioluTheme {
                LaunchedEffect(Unit) { repository.bootstrap() }
                AppRoot(repo = repository)
            }
        }
    }
}
