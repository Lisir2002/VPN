package com.riolu.vpn.core.tunnel

import com.riolu.vpn.core.model.VpnStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 进程级隧道状态持有者。
 *
 * `vpn` 层写、`data`/`ui` 层读，是 `RioluVpnService` 与 `Repository` 之间唯一的状态通道。
 * 之所以是 `object` 而非注入类：`RioluVpnService` 由系统实例化、与 `Application` 生命周期解耦，
 * 现有代码已用 companion `MutableStateFlow` 事实上做了进程单例——Holder 只是把它搬进中立包
 * 并扩展出会话统计，语义与现状完全一致，零行为风险。
 */
object TunnelStateHolder {

    private val _status = MutableStateFlow<VpnStatus>(VpnStatus.Disconnected)
    val status: StateFlow<VpnStatus> = _status.asStateFlow()

    fun setStatus(value: VpnStatus) {
        _status.value = value
    }

    private val _session = MutableStateFlow(SessionStats())
    val session: StateFlow<SessionStats> = _session.asStateFlow()

    /** 连接建立时调用，记录起点并清零累计 */
    fun beginSession() {
        _session.value = SessionStats(startedAt = System.currentTimeMillis())
    }

    /** 断开时调用，清零全部会话数据 */
    fun endSession() {
        _session.value = SessionStats()
    }

    /** 流量回调累积：更新瞬时速率并累加总量 */
    fun accumulate(up: Long, down: Long) {
        _session.update {
            it.copy(speedUp = up, speedDown = down, totalBytes = it.totalBytes + up + down)
        }
    }
}
