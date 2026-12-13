package com.riolu.vpn

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import com.riolu.vpn.ui.AppRoot
import com.riolu.vpn.ui.theme.RioluTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = (application as RioluApp).container.repository
        setContent {
            RioluTheme {
                LaunchedEffect(Unit) { repository.bootstrap() }
                AppRoot(repo = repository)
            }
        }
    }
}
