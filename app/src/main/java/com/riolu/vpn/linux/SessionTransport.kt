package com.riolu.vpn.linux

/**
 * 会话的传输通道。
 *
 * 命令既可以跑在隔离进程里（正常路径），也可以退回宿主进程执行（兜底路径）；
 * 两种方式对上层是同一套接口。
 */
interface SessionTransport {
    /** 往会话的标准输入写数据 */
    fun write(id: String, data: ByteArray)

    /** 改终端尺寸 */
    fun resize(id: String, cols: Int, rows: Int)

    /** 关掉会话 */
    fun close(id: String)
}
