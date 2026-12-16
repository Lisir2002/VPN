package com.riolu.vpn.linux

/**
 * 主进程与隔离服务之间的调用约定。
 *
 * 走 Binder 而不是自己发明一套管道：
 * 隔离进程照样能绑定与被绑定，回调也是现成的双向通道。
 */
internal object LinuxEnvBinder {

    /** 主进程 -> 服务 */
    const val CODE_OPEN = 1
    const val CODE_WRITE = 2
    const val CODE_RESIZE = 3
    const val CODE_CLOSE = 4
    const val CODE_PROBE = 5

    /** 服务 -> 主进程 */
    const val CODE_EVENT = 10

    /** 事件种类 */
    const val EVENT_OUTPUT = 1
    const val EVENT_EXIT = 2
    const val EVENT_FAILURE = 3
}
