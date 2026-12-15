package com.riolu.vpn.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.riolu.vpn.data.Repository
import com.riolu.vpn.ui.vm.AuthViewModel
import com.riolu.vpn.ui.components.RioluButton
import com.riolu.vpn.ui.components.RioluCheckbox
import com.riolu.vpn.ui.components.RioluErrorBanner
import com.riolu.vpn.ui.components.RioluTextField
import com.riolu.vpn.ui.theme.LocalTokens
import com.riolu.vpn.ui.theme.RioluSpace
import com.riolu.vpn.ui.theme.RioluType

/** 登录页：账号密码 + 记住登录，错误态用 primary 描边说明原因 */
@Composable
fun LoginScreen(repo: Repository) {
    // 末批：busy 聚合为单一 AuthUiState，交互与视觉零变化
    val vm: AuthViewModel = viewModel(factory = AuthViewModel.factory(repo))
    val state by vm.uiState.collectAsState()
    val busy = state.busy

    var email by rememberSaveable { mutableStateOf(vm.savedEmail().orEmpty()) }
    var password by rememberSaveable { mutableStateOf("") }
    var rememberMe by rememberSaveable { mutableStateOf(true) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val t = LocalTokens.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(t.bgBase)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RioluSpace.md, vertical = RioluSpace.xl),
    ) {
        Text(text = "精灵VPN", style = RioluType.display, color = t.textPrimary)
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        Text(
            text = "登入账户后自动读取订阅里的节点",
            style = RioluType.captionLarge,
            color = t.textSecondary,
        )

        Spacer(modifier = Modifier.height(RioluSpace.xl))

        RioluTextField(
            value = email,
            onValueChange = { email = it },
            placeholder = "邮箱",
            keyboardType = KeyboardType.Email,
        )
        Spacer(modifier = Modifier.height(RioluSpace.sm))
        RioluTextField(
            value = password,
            onValueChange = { password = it },
            placeholder = "密码",
            keyboardType = KeyboardType.Password,
            visualTransformation = PasswordVisualTransformation(),
        )
        Spacer(modifier = Modifier.height(RioluSpace.xs))
        RioluCheckbox(
            checked = rememberMe,
            onCheckedChange = { rememberMe = it },
            label = "记住账号，下次自动登录",
        )

        error?.let { message ->
            Spacer(modifier = Modifier.height(RioluSpace.sm))
            RioluErrorBanner(text = message)
        }

        Spacer(modifier = Modifier.height(RioluSpace.lg))

        RioluButton(
            text = if (busy) "正在连接站点" else "登录",
            onClick = {
                vm.login(email.trim(), password, rememberMe) { message -> error = message }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy && email.isNotBlank() && password.isNotEmpty(),
        )

        Spacer(modifier = Modifier.height(RioluSpace.sm))
        Text(
            text = "首次登录需要等待几秒，用于通过站点的人机校验",
            style = RioluType.caption,
            color = t.textTertiary,
        )
    }
}
