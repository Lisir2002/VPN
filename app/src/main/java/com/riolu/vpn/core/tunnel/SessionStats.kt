package com.riolu.vpn.core.tunnel

/**
 * 会话期速率/流量/起点快照。
 *
 * 由 [TunnelStateHolder] 持有，`vpn` 层写、`data`/`ui` 层读。
 */
data class SessionStats(
    /** 瞬时上行 B/s */
    val speedUp: Long = 0L,
    /** 瞬时下行 B/s */
    val speedDown: Long = 0L,
    /** 本次连接累计字节数 */
    val totalBytes: Long = 0L,
    /** 连接计时起点，0 表示当前无连接 */
    val startedAt: Long = 0L,
)
