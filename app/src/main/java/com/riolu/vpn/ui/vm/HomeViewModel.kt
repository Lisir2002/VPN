package com.riolu.vpn.ui.vm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.riolu.vpn.core.model.FlowRecord
import com.riolu.vpn.core.model.NodeInfo
import com.riolu.vpn.core.model.Speed
import com.riolu.vpn.core.model.TestProgress
import com.riolu.vpn.core.model.UserSummary
import com.riolu.vpn.core.model.VpnStatus
import com.riolu.vpn.core.tunnel.TunnelStateHolder
import com.riolu.vpn.data.Repository
import com.riolu.vpn.vpn.AppRoutingMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 首页聚合状态：把 Repository 的多路 StateFlow 合成单一不可变快照。
 *
 * 试点约定：VM 只经 [Repository] facade 取数，不直接触 PortalClient/CoreApi；
 * 后续屏幕推广沿用同一模式。
 */
data class HomeUiState(
    val user: UserSummary? = null,
    val nodes: List<NodeInfo> = emptyList(),
    val status: VpnStatus = VpnStatus.Disconnected,
    val selected: String? = null,
    val delays: Map<String, Int> = emptyMap(),
    val timeouts: Map<String, Boolean> = emptyMap(),
    val measuringNames: Set<String> = emptySet(),
    val favorites: Set<String> = emptySet(),
    val speed: Speed = Speed(),
    val testing: Boolean = false,
    val testProgress: TestProgress? = null,
    val flowRecords: List<FlowRecord> = emptyList(),
    val planRefreshing: Boolean = false,
    val planUpdatedAt: Long = 0L,
    val routingMode: AppRoutingMode = AppRoutingMode.Global,
    val routingAllowed: Set<String> = emptySet(),
    val routingDenied: Set<String> = emptySet(),
    val subscribedAt: Long = 0L,
    val busy: Boolean = false,
    val lastError: String? = null,
)

/** 分片中间态：combine 一次最多 5 路，首页 21 路流分 4 片再合成 */
private data class Chunk1(
    val user: UserSummary?,
    val nodes: List<NodeInfo>,
    val status: VpnStatus,
    val selected: String?,
    val delays: Map<String, Int>,
)

private data class Chunk2(
    val timeouts: Map<String, Boolean>,
    val measuringNames: Set<String>,
    val favorites: Set<String>,
    val speed: Speed,
    val testing: Boolean,
)

private data class Chunk3(
    val testProgress: TestProgress?,
    val flowRecords: List<FlowRecord>,
    val planRefreshing: Boolean,
    val planUpdatedAt: Long,
    val routingMode: AppRoutingMode,
)

private data class Chunk4(
    val routingAllowed: Set<String>,
    val routingDenied: Set<String>,
    val subscribedAt: Long,
    val busy: Boolean,
    val lastError: String?,
)

/**
 * 首页 ViewModel 试点：聚合 21 处 collectAsState 为单一 [HomeUiState]。
 *
 * 状态源仍是 app 级 [Repository]，VM 本身在 Activity 重建时保留，
 * 合成流随订阅共享，旋转/深色切换不丢状态、不重复触发测速。
 */
class HomeViewModel(
    private val repo: Repository,
) : ViewModel() {

    val uiState: StateFlow<HomeUiState> = combine(
        combine(
            repo.user,
            repo.nodes,
            TunnelStateHolder.status,
            repo.selected,
            repo.delays,
        ) { user, nodes, status, selected, delays ->
            Chunk1(user, nodes, status, selected, delays)
        },
        combine(
            repo.timeouts,
            repo.measuringNames,
            repo.favorites,
            repo.speed,
            repo.testing,
        ) { timeouts, measuring, favorites, speed, testing ->
            Chunk2(timeouts, measuring, favorites, speed, testing)
        },
        combine(
            repo.testProgress,
            repo.flowRecords,
            repo.planRefreshing,
            repo.planUpdatedAt,
            repo.routingMode,
        ) { progress, records, refreshing, updatedAt, routingMode ->
            Chunk3(progress, records, refreshing, updatedAt, routingMode)
        },
        combine(
            repo.routingAllowed,
            repo.routingDenied,
            repo.subscribedAt,
            repo.busy,
            repo.lastError,
        ) { allowed, denied, subscribedAt, busy, lastError ->
            Chunk4(allowed, denied, subscribedAt, busy, lastError)
        },
    ) { c1, c2, c3, c4 ->
        HomeUiState(
            user = c1.user,
            nodes = c1.nodes,
            status = c1.status,
            selected = c1.selected,
            delays = c1.delays,
            timeouts = c2.timeouts,
            measuringNames = c2.measuringNames,
            favorites = c2.favorites,
            speed = c2.speed,
            testing = c2.testing,
            testProgress = c3.testProgress,
            flowRecords = c3.flowRecords,
            planRefreshing = c3.planRefreshing,
            planUpdatedAt = c3.planUpdatedAt,
            routingMode = c3.routingMode,
            routingAllowed = c4.routingAllowed,
            routingDenied = c4.routingDenied,
            subscribedAt = c4.subscribedAt,
            busy = c4.busy,
            lastError = c4.lastError,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState(),
    )

    fun refreshAll() {
        viewModelScope.launch { repo.refreshAll() }
    }

    fun measureAll() {
        viewModelScope.launch { repo.measureAll() }
    }

    fun measure(name: String) {
        viewModelScope.launch { repo.measure(name) }
    }

    fun syncAccountAndSubscription() {
        viewModelScope.launch { repo.syncAccountAndSubscription() }
    }

    /**
     * 未选节点时的连接入口：先测速选优，再交回 UI 发起连接。
     * 没有可用节点时走共享 notice 提示。
     */
    fun pickBestAndConnect(onPicked: (String) -> Unit) {
        viewModelScope.launch {
            val best = repo.pickBestNode()
            if (best == null) {
                repo.postNotice("没有可用节点，请先刷新节点列表")
            } else {
                repo.markSelected(best)
                onPicked(best)
            }
        }
    }

    fun markSelected(name: String) = repo.markSelected(name)

    fun toggleFavorite(name: String) = repo.toggleFavorite(name)

    fun saveRouting(mode: AppRoutingMode, allowed: Set<String>, denied: Set<String>) =
        repo.saveRouting(mode, allowed, denied)

    fun postNotice(text: String) = repo.postNotice(text)

    companion object {
        /** 工厂注入 AppContainer.repository，不引入 DI 框架 */
        fun factory(repo: Repository): ViewModelProvider.Factory = viewModelFactory {
            initializer { HomeViewModel(repo) }
        }
    }
}
