package com.riolu.vpn.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.riolu.vpn.core.model.VpnStatus
import com.riolu.vpn.core.tunnel.TunnelStateHolder
import com.riolu.vpn.data.Repository
import com.riolu.vpn.vpn.AppRoutingMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 分应用代理页聚合状态：隧道状态 + 已保存的路由模式与名单。
 *
 * 沿用 HomeViewModel / NodesViewModel / ProfileViewModel 的状态流转约定：
 * VM 只经 [Repository] facade 取数；隧道状态是 app 级单例 StateFlow，
 * 与首页直接取 TunnelStateHolder.status 同理，直接参与合成。
 * 名单编辑态（当前勾选、搜索、分类、应用列表）仍是页面局部状态，
 * 只在点保存时经 VM 落盘，避免每勾一次就重建隧道。
 */
data class RoutingUiState(
    val status: VpnStatus = VpnStatus.Disconnected,
    val mode: AppRoutingMode = AppRoutingMode.Global,
    val savedAllow: Set<String> = emptySet(),
    val savedDeny: Set<String> = emptySet(),
)

/**
 * 分应用代理页 ViewModel：把 4 处 collectAsState 聚合为单一 [RoutingUiState]。
 *
 * 保存与提示条经 VM 转发 repo；涉及 Context 的隧道重连（context.reconnectVpn）
 * 沿用既有约定留在 UI 层，且仍夹在保存与提示之间，调用顺序不变。
 */
class RoutingViewModel(
    private val repo: Repository,
) : ViewModel() {

    val uiState: StateFlow<RoutingUiState> = combine(
        TunnelStateHolder.status,
        repo.routingMode,
        repo.routingAllowed,
        repo.routingDenied,
    ) { status, mode, allowed, denied ->
        RoutingUiState(status, mode, allowed, denied)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RoutingUiState(),
    )

    fun saveRouting(mode: AppRoutingMode, allowed: Set<String>, denied: Set<String>) =
        repo.saveRouting(mode, allowed, denied)

    fun postNotice(text: String) = repo.postNotice(text)

    companion object {
        /** 工厂注入 AppContainer.repository，不引入 DI 框架 */
        fun factory(repo: Repository): ViewModelProvider.Factory = viewModelFactory {
            initializer { RoutingViewModel(repo) }
        }
    }
}

/**
 * 登录页聚合状态：仅 busy 一态，单独成类以免与路由状态耦合。
 * 与 RoutingViewModel 同文件，按「最小文件数」约定收拢最后一批小屏 VM。
 */
data class AuthUiState(
    val busy: Boolean = false,
)

/**
 * 登录页 ViewModel：把 repo.busy 映射为单一 [AuthUiState]，登录经 VM 转发。
 *
 * 账号密码、记住登录与错误提示仍是页面局部 rememberSaveable 状态；
 * 登录结果回调在 viewModelScope 主线程执行，与原 rememberCoroutineScope 等价。
 */
class AuthViewModel(
    private val repo: Repository,
) : ViewModel() {

    val uiState: StateFlow<AuthUiState> = repo.busy
        .map { busy -> AuthUiState(busy) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = AuthUiState(),
        )

    fun savedEmail(): String? = repo.savedEmail()

    fun login(
        email: String,
        password: String,
        remember: Boolean,
        onResult: (String?) -> Unit,
    ) {
        viewModelScope.launch { onResult(repo.login(email, password, remember)) }
    }

    companion object {
        /** 工厂注入 AppContainer.repository，不引入 DI 框架 */
        fun factory(repo: Repository): ViewModelProvider.Factory = viewModelFactory {
            initializer { AuthViewModel(repo) }
        }
    }
}
