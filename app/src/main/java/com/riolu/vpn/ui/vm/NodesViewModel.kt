package com.riolu.vpn.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.core.model.Speed
import com.riolu.vpn.core.model.VpnStatus
import com.riolu.vpn.core.tunnel.TunnelStateHolder
import com.riolu.vpn.data.Repository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Nodes 组聚合状态：节点列表页、详情页与订阅弹层共用的不可变快照。
 *
 * 沿用 HomeViewModel 的状态流转约定：VM 只经 [Repository] facade 取数，
 * 不直接触 PortalClient/CoreApi；隧道状态与首页同源，直接取 [TunnelStateHolder]。
 */
data class NodesUiState(
    val nodes: List<NodeInfo> = emptyList(),
    val delays: Map<String, Int> = emptyMap(),
    val timeouts: Map<String, Boolean> = emptyMap(),
    val measuringNames: Set<String> = emptySet(),
    val favorites: Set<String> = emptySet(),
    val selected: String? = null,
    val testing: Boolean = false,
    val lastError: String? = null,
    val status: VpnStatus = VpnStatus.Disconnected,
    val speed: Speed = Speed(),
    val subscriptionUrl: String? = null,
    val subscribedAt: Long = 0L,
    val busy: Boolean = false,
)

/** 分片中间态：combine 一次最多 5 路，13 路分 3 片再合成 */
private data class NodesChunk1(
    val nodes: List<NodeInfo>,
    val delays: Map<String, Int>,
    val timeouts: Map<String, Boolean>,
    val measuringNames: Set<String>,
    val favorites: Set<String>,
)

private data class NodesChunk2(
    val selected: String?,
    val testing: Boolean,
    val lastError: String?,
    val status: VpnStatus,
    val speed: Speed,
)

private data class NodesChunk3(
    val subscriptionUrl: String?,
    val subscribedAt: Long,
    val busy: Boolean,
)

/**
 * Nodes 组 ViewModel：把三屏的 collectAsState 聚合为单一 [NodesUiState]。
 *
 * 状态源仍是 app 级 [Repository]，VM 在 Activity 重建时保留；
 * 三屏共用同一 ViewModelStoreOwner，切页与进详情不丢状态、不重复触发测速。
 * 连接/切换涉及 Context 与系统授权，沿用 HomeViewModel 模式留在 UI 层，
 * VM 承担其 repo 侧动作（markSelected / postNotice）。
 */
class NodesViewModel(
    private val repo: Repository,
) : ViewModel() {

    val uiState: StateFlow<NodesUiState> = combine(
        combine(
            repo.nodes,
            repo.delays,
            repo.timeouts,
            repo.measuringNames,
            repo.favorites,
        ) { nodes, delays, timeouts, measuring, favorites ->
            NodesChunk1(nodes, delays, timeouts, measuring, favorites)
        },
        combine(
            repo.selected,
            repo.testing,
            repo.lastError,
            TunnelStateHolder.status,
            repo.speed,
        ) { selected, testing, lastError, status, speed ->
            NodesChunk2(selected, testing, lastError, status, speed)
        },
        combine(
            repo.subscriptionUrl,
            repo.subscribedAt,
            repo.busy,
        ) { url, subscribedAt, busy ->
            NodesChunk3(url, subscribedAt, busy)
        },
    ) { c1, c2, c3 ->
        NodesUiState(
            nodes = c1.nodes,
            delays = c1.delays,
            timeouts = c1.timeouts,
            measuringNames = c1.measuringNames,
            favorites = c1.favorites,
            selected = c2.selected,
            testing = c2.testing,
            lastError = c2.lastError,
            status = c2.status,
            speed = c2.speed,
            subscriptionUrl = c3.subscriptionUrl,
            subscribedAt = c3.subscribedAt,
            busy = c3.busy,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NodesUiState(),
    )

    fun measureAll() {
        viewModelScope.launch { repo.measureAll() }
    }

    fun measure(name: String) {
        viewModelScope.launch { repo.measure(name) }
    }

    fun markSelected(name: String) = repo.markSelected(name)

    fun selectNode(name: String) {
        viewModelScope.launch { repo.selectNode(name) }
    }

    fun toggleFavorite(name: String) = repo.toggleFavorite(name)

    fun postNotice(text: String) = repo.postNotice(text)

    fun updateSubscription() {
        viewModelScope.launch { repo.updateSubscription() }
    }

    companion object {
        /** 工厂注入 AppContainer.repository，不引入 DI 框架 */
        fun factory(repo: Repository): ViewModelProvider.Factory = viewModelFactory {
            initializer { NodesViewModel(repo) }
        }
    }
}
